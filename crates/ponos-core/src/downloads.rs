use std::sync::LazyLock;
use std::sync::atomic::{AtomicBool, Ordering};
use std::time::Duration;

use parking_lot::Mutex;
use rusqlite::types::Value as SqlValue;
use serde_json::{Map, Value};

use crate::db::{self, now};
use crate::scanner;

pub const ACTIVE_STATUSES: [&str; 3] = ["queued", "downloading", "importing"];
const POLL_INTERVAL: Duration = Duration::from_secs(3);

type Syncer = fn();

static SYNCERS: LazyLock<Mutex<Vec<Syncer>>> = LazyLock::new(|| Mutex::new(Vec::new()));
static SCAN_REQUESTED: AtomicBool = AtomicBool::new(false);
static STARTED: AtomicBool = AtomicBool::new(false);

pub fn register_syncer(syncer: Syncer) {
    SYNCERS.lock().push(syncer);
}

pub fn request_scan() {
    SCAN_REQUESTED.store(true, Ordering::SeqCst);
}

pub fn decode_row(mut row: Map<String, Value>) -> Map<String, Value> {
    let meta = row.get("meta").and_then(Value::as_str).and_then(|raw| serde_json::from_str(raw).ok()).unwrap_or(Value::Object(Map::new()));
    row.insert("meta".into(), meta);
    row
}

fn fetch(conn: &rusqlite::Connection, id: i64) -> anyhow::Result<Map<String, Value>> {
    db::query_one(conn, "SELECT * FROM downloads WHERE id = ?", [id])?.ok_or_else(|| anyhow::anyhow!("download not found"))
}

pub fn create(source: &str, reference: &str, title: &str, meta: Value) -> anyhow::Result<Map<String, Value>> {
    let conn = db::connect()?;
    let existing: Option<(i64, String)> = conn
        .query_row("SELECT id, status FROM downloads WHERE source = ? AND ref = ?", [source, reference], |row| Ok((row.get(0)?, row.get(1)?)))
        .ok();
    if let Some((id, status)) = existing {
        if status == "error" {
            conn.execute("UPDATE downloads SET status = 'queued', error = NULL, progress = 0 WHERE id = ?", [id])?;
        }
        return fetch(&conn, id);
    }
    conn.execute(
        "INSERT INTO downloads (source, ref, title, status, meta, created_at) VALUES (?, ?, ?, 'queued', ?, ?)",
        rusqlite::params![source, reference, title, meta.to_string(), now()],
    )?;
    fetch(&conn, conn.last_insert_rowid())
}

pub fn active(source: &str) -> Vec<Map<String, Value>> {
    let Ok(conn) = db::connect() else {
        return Vec::new();
    };
    db::query(&conn, "SELECT * FROM downloads WHERE source = ? AND status IN ('queued', 'downloading', 'importing')", [source])
        .map(|rows| rows.into_iter().map(decode_row).collect())
        .unwrap_or_default()
}

pub enum Field {
    Text(Option<String>),
    Real(Option<f64>),
    Int(Option<i64>),
}

pub fn update(id: i64, fields: &[(&str, Field)]) {
    let Ok(conn) = db::connect() else {
        return;
    };
    let assignments: Vec<String> = fields.iter().map(|(name, _)| format!("{name} = ?")).collect();
    let mut values: Vec<SqlValue> = fields
        .iter()
        .map(|(_, field)| match field {
            Field::Text(text) => text.clone().map(SqlValue::Text).unwrap_or(SqlValue::Null),
            Field::Real(number) => number.map(SqlValue::Real).unwrap_or(SqlValue::Null),
            Field::Int(number) => number.map(SqlValue::Integer).unwrap_or(SqlValue::Null),
        })
        .collect();
    values.push(SqlValue::Integer(id));
    let sql = format!("UPDATE downloads SET {} WHERE id = ?", assignments.join(", "));
    if let Err(error) = conn.execute(&sql, rusqlite::params_from_iter(values)) {
        log::warn!("download {id} update failed: {error}");
    }
}

pub fn text(value: &str) -> Field {
    Field::Text(Some(value.to_string()))
}

pub fn mark_error(id: i64, message: &str) {
    log::warn!("download {id} failed: {message}");
    update(id, &[("status", text("error")), ("error", text(message)), ("speed", Field::Int(Some(0))), ("eta", Field::Int(None))]);
}

pub fn mark_done(id: i64, library_dir: &str) {
    update(
        id,
        &[
            ("status", text("done")),
            ("progress", Field::Real(Some(1.0))),
            ("speed", Field::Int(Some(0))),
            ("eta", Field::Int(None)),
            ("library_dir", text(library_dir)),
            ("finished_at", Field::Real(Some(now()))),
        ],
    );
}

pub fn start() {
    if STARTED.swap(true, Ordering::SeqCst) {
        return;
    }
    let _ = std::thread::Builder::new().name("downloads-poller".into()).spawn(|| {
        loop {
            let syncers = SYNCERS.lock().clone();
            for syncer in syncers {
                if std::panic::catch_unwind(syncer).is_err() {
                    log::error!("download syncer panicked");
                }
            }
            if SCAN_REQUESTED.load(Ordering::SeqCst) && scanner::scan_in_background(false) {
                SCAN_REQUESTED.store(false, Ordering::SeqCst);
            }
            std::thread::sleep(POLL_INTERVAL);
        }
    });
}
