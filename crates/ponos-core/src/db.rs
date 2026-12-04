use std::time::Duration;

use rusqlite::types::ValueRef;
use rusqlite::{Connection, Row, Statement};
use serde_json::{Map, Value};

use crate::config::settings;

pub const SCHEMA_VERSION: i64 = 2;

const LIBRARY_TABLES: [&str; 5] = ["tracks", "albums", "artists", "album_artists", "track_artists"];

const SCHEMA: &str = "
CREATE TABLE IF NOT EXISTS artists (
    id INTEGER PRIMARY KEY,
    key TEXT NOT NULL UNIQUE,
    name TEXT NOT NULL,
    mbid TEXT,
    search TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS albums (
    id INTEGER PRIMARY KEY,
    key TEXT NOT NULL UNIQUE,
    title TEXT NOT NULL,
    artist_id INTEGER,
    artist_credit TEXT NOT NULL,
    year INTEGER,
    dir TEXT NOT NULL,
    has_cover INTEGER NOT NULL DEFAULT 0,
    added_at REAL NOT NULL,
    group_key TEXT NOT NULL,
    is_primary INTEGER NOT NULL DEFAULT 1,
    edition_count INTEGER NOT NULL DEFAULT 1,
    quality REAL NOT NULL DEFAULT 0,
    mb_release_id TEXT,
    mb_release_group_id TEXT,
    search TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS album_artists (
    album_id INTEGER NOT NULL,
    artist_id INTEGER NOT NULL,
    position INTEGER NOT NULL,
    PRIMARY KEY (album_id, artist_id)
);

CREATE TABLE IF NOT EXISTS track_artists (
    track_id INTEGER NOT NULL,
    artist_id INTEGER NOT NULL,
    PRIMARY KEY (track_id, artist_id)
);

CREATE TABLE IF NOT EXISTS tracks (
    id INTEGER PRIMARY KEY,
    path TEXT NOT NULL UNIQUE,
    file TEXT NOT NULL,
    start REAL,
    end REAL,
    mtime REAL NOT NULL,
    size INTEGER NOT NULL,
    title TEXT NOT NULL,
    artist TEXT NOT NULL,
    album_title TEXT NOT NULL,
    album_artist TEXT NOT NULL,
    album_dir TEXT NOT NULL,
    year INTEGER,
    album_id INTEGER,
    duplicate_of INTEGER,
    track_no INTEGER,
    disc_no INTEGER,
    duration REAL,
    format TEXT NOT NULL,
    bitrate INTEGER,
    sample_rate INTEGER,
    bit_depth INTEGER,
    added_at REAL NOT NULL,
    search TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS artist_info (
    mbid TEXT PRIMARY KEY,
    fetched_at REAL NOT NULL,
    data TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS mb_cache (
    album_key TEXT PRIMARY KEY,
    checked_at REAL NOT NULL,
    status TEXT NOT NULL,
    release_id TEXT,
    release_group_id TEXT,
    title TEXT,
    year INTEGER,
    credits TEXT
);

CREATE TABLE IF NOT EXISTS downloads (
    id INTEGER PRIMARY KEY,
    source TEXT NOT NULL,
    ref TEXT NOT NULL,
    title TEXT NOT NULL,
    status TEXT NOT NULL,
    progress REAL NOT NULL DEFAULT 0,
    size INTEGER,
    speed INTEGER,
    eta INTEGER,
    error TEXT,
    library_dir TEXT,
    meta TEXT,
    created_at REAL NOT NULL,
    finished_at REAL,
    UNIQUE (source, ref)
);

CREATE INDEX IF NOT EXISTS idx_tracks_album ON tracks(album_id);
CREATE INDEX IF NOT EXISTS idx_tracks_file ON tracks(file);
CREATE INDEX IF NOT EXISTS idx_tracks_duplicate ON tracks(duplicate_of);
CREATE INDEX IF NOT EXISTS idx_albums_group ON albums(group_key);
CREATE INDEX IF NOT EXISTS idx_album_artists_artist ON album_artists(artist_id);
CREATE INDEX IF NOT EXISTS idx_track_artists_artist ON track_artists(artist_id);
";

pub fn connect() -> rusqlite::Result<Connection> {
    let _ = std::fs::create_dir_all(&settings().data_dir);
    let conn = Connection::open(settings().db_path())?;
    conn.busy_timeout(Duration::from_secs(30))?;
    conn.pragma_update(None, "journal_mode", "WAL")?;
    Ok(conn)
}

pub fn init_db() -> anyhow::Result<()> {
    let conn = connect()?;
    let version: i64 = conn.query_row("PRAGMA user_version", [], |row| row.get(0))?;
    if version < SCHEMA_VERSION {
        for table in LIBRARY_TABLES {
            conn.execute(&format!("DROP TABLE IF EXISTS {table}"), [])?;
        }
        if let Ok(entries) = std::fs::read_dir(settings().covers_dir()) {
            for entry in entries.flatten() {
                if entry.path().extension().is_some_and(|ext| ext == "img") {
                    let _ = std::fs::remove_file(entry.path());
                }
            }
        }
    }
    conn.execute_batch(SCHEMA)?;
    conn.pragma_update(None, "user_version", SCHEMA_VERSION)?;
    Ok(())
}

pub fn normalize(parts: &[&str]) -> String {
    let joined = parts.iter().filter(|part| !part.is_empty()).copied().collect::<Vec<_>>().join(" ");
    caseless::default_case_fold_str(&joined).replace('ё', "е")
}

pub fn value_of(row: &Row, index: usize) -> Value {
    match row.get_ref(index) {
        Ok(ValueRef::Null) | Err(_) => Value::Null,
        Ok(ValueRef::Integer(number)) => Value::from(number),
        Ok(ValueRef::Real(number)) => serde_json::Number::from_f64(number).map(Value::Number).unwrap_or(Value::Null),
        Ok(ValueRef::Text(text)) => Value::String(String::from_utf8_lossy(text).into_owned()),
        Ok(ValueRef::Blob(blob)) => Value::String(String::from_utf8_lossy(blob).into_owned()),
    }
}

pub fn row_map(row: &Row) -> Map<String, Value> {
    let statement = row.as_ref();
    let mut map = Map::new();
    for index in 0..statement.column_count() {
        let name = statement.column_name(index).unwrap_or("").to_string();
        map.insert(name, value_of(row, index));
    }
    map
}

pub fn rows(statement: &mut Statement, params: impl rusqlite::Params) -> rusqlite::Result<Vec<Map<String, Value>>> {
    let mut result = Vec::new();
    let mut cursor = statement.query(params)?;
    while let Some(row) = cursor.next()? {
        result.push(row_map(row));
    }
    Ok(result)
}

pub fn query(conn: &Connection, sql: &str, params: impl rusqlite::Params) -> rusqlite::Result<Vec<Map<String, Value>>> {
    let mut statement = conn.prepare(sql)?;
    rows(&mut statement, params)
}

pub fn query_one(conn: &Connection, sql: &str, params: impl rusqlite::Params) -> rusqlite::Result<Option<Map<String, Value>>> {
    let mut statement = conn.prepare(sql)?;
    let mut cursor = statement.query(params)?;
    match cursor.next()? {
        Some(row) => Ok(Some(row_map(row))),
        None => Ok(None),
    }
}

pub fn now() -> f64 {
    std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).map(|elapsed| elapsed.as_secs_f64()).unwrap_or(0.0)
}
