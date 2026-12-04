use std::net::{Ipv6Addr, SocketAddr};
use std::path::PathBuf;
use std::str::FromStr;
use std::sync::{Arc, OnceLock};
use std::time::Duration;

use librqbit::api::TorrentIdOrHash;
use librqbit::dht::{DhtPersistenceConfig, Id20};
use librqbit::{
    AddTorrent, AddTorrentOptions, AddTorrentResponse, DhtSessionConfig, ListenerMode, ListenerOptions, ManagedTorrent, Session, SessionOptions,
    SessionPersistenceConfig, TorrentStatsState,
};

use crate::config::settings;

const DEFAULT_PORT: u16 = 6881;
const CALL_TIMEOUT: Duration = Duration::from_secs(60);

#[derive(Debug, thiserror::Error)]
#[error("{0}")]
pub struct TorrentError(pub String);

type Result<T> = std::result::Result<T, TorrentError>;

struct Engine {
    runtime: tokio::runtime::Runtime,
    session: Arc<Session>,
}

static ENGINE: OnceLock<std::result::Result<Engine, String>> = OnceLock::new();

pub struct TorrentInfo {
    pub info_hash: String,
    pub name: Option<String>,
    pub state: State,
    pub progress: f64,
    pub total_bytes: u64,
    pub download_speed: u64,
    pub content_path: Option<PathBuf>,
    pub error: Option<String>,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum State {
    Resolving,
    Checking,
    Downloading,
    Finished,
    Paused,
    Failed,
}

fn listen_port() -> u16 {
    std::env::var("PONOS_TORRENT_PORT").ok().and_then(|port| port.parse().ok()).unwrap_or(DEFAULT_PORT)
}

fn engine_dir() -> PathBuf {
    settings().data_dir.join("torrents")
}

fn build() -> std::result::Result<Engine, String> {
    let directory = engine_dir();
    std::fs::create_dir_all(&directory).map_err(|error| error.to_string())?;
    let output = settings().torrents_dir();
    std::fs::create_dir_all(&output).map_err(|error| error.to_string())?;
    let runtime =
        tokio::runtime::Builder::new_multi_thread().worker_threads(2).thread_name("torrents").enable_all().build().map_err(|error| error.to_string())?;
    let options = SessionOptions {
        dht: Some(DhtSessionConfig {
            persistence: Some(DhtPersistenceConfig { dump_interval: None, config_filename: Some(directory.join("dht.json")) }),
            ..Default::default()
        }),
        fastresume: true,
        persistence: Some(SessionPersistenceConfig::Json { folder: Some(directory.clone()) }),
        listen: Some(ListenerOptions {
            mode: ListenerMode::TcpOnly,
            listen_addr: SocketAddr::from((Ipv6Addr::UNSPECIFIED, listen_port())),
            ..Default::default()
        }),
        client_name_and_version: Some(format!("ponos {}", env!("CARGO_PKG_VERSION"))),
        ..Default::default()
    };
    let session = runtime.block_on(Session::new_with_opts(output, options)).map_err(|error| format!("{error:#}"))?;
    log::info!("torrent engine started, listening on port {}", listen_port());
    Ok(Engine { runtime, session })
}

fn engine() -> Result<&'static Engine> {
    ENGINE.get_or_init(build).as_ref().map_err(|error| TorrentError(format!("торрент-движок не запустился: {error}")))
}

pub fn start() {
    std::thread::Builder::new()
        .name("torrent-start".into())
        .spawn(|| match engine() {
            Ok(_) => crate::sources::torrents::seed_imports(),
            Err(error) => log::error!("{error}"),
        })
        .expect("torrent start thread");
}

fn run<T: Send + 'static>(work: impl Future<Output = anyhow::Result<T>> + Send + 'static) -> Result<T> {
    let engine = engine()?;
    let (sender, receiver) = std::sync::mpsc::channel();
    engine.runtime.spawn(async move {
        let _ = sender.send(work.await);
    });
    match receiver.recv_timeout(CALL_TIMEOUT) {
        Ok(result) => result.map_err(|error| TorrentError(format!("{error:#}"))),
        Err(_) => Err(TorrentError("торрент-движок не ответил".into())),
    }
}

fn add(torrent: AddTorrent<'static>) -> Result<String> {
    let session = engine()?.session.clone();
    run(async move {
        let options = AddTorrentOptions { overwrite: true, ..Default::default() };
        let response = session.add_torrent(torrent, Some(options)).await?;
        let handle = match response {
            AddTorrentResponse::Added(_, handle) | AddTorrentResponse::AlreadyManaged(_, handle) => handle,
            AddTorrentResponse::ListOnly(_) => anyhow::bail!("unexpected list-only response"),
        };
        Ok(handle.info_hash().as_string())
    })
}

pub fn add_magnet(magnet: &str) -> Result<String> {
    add(AddTorrent::from_url(magnet.to_string()))
}

pub fn add_file(data: &[u8]) -> Result<String> {
    add(AddTorrent::from_bytes(data.to_vec()))
}

fn id(info_hash: &str) -> Result<TorrentIdOrHash> {
    Id20::from_str(info_hash).map(TorrentIdOrHash::Hash).map_err(|_| TorrentError(format!("неверный хэш торрента: {info_hash}")))
}

pub fn delete(info_hash: &str, delete_files: bool) -> Result<()> {
    let target = id(info_hash)?;
    let session = engine()?.session.clone();
    if session.get(target).is_none() {
        return Ok(());
    }
    run(async move { session.delete(target, delete_files).await })
}

fn content_path(handle: &Arc<ManagedTorrent>) -> Option<PathBuf> {
    let folder = handle.output_folder().to_path_buf();
    handle.with_metadata(|metadata| if metadata.file_infos.len() == 1 { folder.join(&metadata.file_infos[0].relative_filename) } else { folder.clone() }).ok()
}

fn describe(handle: &Arc<ManagedTorrent>) -> TorrentInfo {
    let stats = handle.stats();
    let resolved = handle.with_metadata(|_| ()).is_ok();
    let state = match stats.state {
        TorrentStatsState::Error => State::Failed,
        TorrentStatsState::Paused => State::Paused,
        TorrentStatsState::Initializing { .. } => State::Checking,
        TorrentStatsState::Live if stats.finished => State::Finished,
        TorrentStatsState::Live if !resolved => State::Resolving,
        TorrentStatsState::Live => State::Downloading,
    };
    let progress = if stats.total_bytes > 0 { stats.progress_bytes as f64 / stats.total_bytes as f64 } else { 0.0 };
    TorrentInfo {
        info_hash: handle.info_hash().as_string(),
        name: handle.name(),
        state,
        progress: if stats.finished { 1.0 } else { progress },
        total_bytes: stats.total_bytes,
        download_speed: stats.live.as_ref().map(|live| live.download_speed.as_bytes()).unwrap_or(0),
        content_path: content_path(handle),
        error: stats.error.clone(),
    }
}

pub fn torrents() -> Result<Vec<TorrentInfo>> {
    let engine = engine()?;
    Ok(engine.session.with_torrents(|torrents| torrents.map(|(_, handle)| describe(handle)).collect()))
}

pub fn version() -> String {
    "встроенный движок (librqbit)".to_string()
}
