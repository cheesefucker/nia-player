mod aggregate;
mod discovery;
mod downloads;
mod error;
mod files;
mod library;
mod pairing;
mod peer_sync;
mod peers;
mod radio;
mod stream;
mod sync;

use std::net::SocketAddr;

use axum::Router;
use axum::extract::Request;
use axum::response::{IntoResponse, Response};
use axum::routing::get;
use serde_json::json;
use tower::ServiceExt;
use tower_http::services::{ServeDir, ServeFile};

use ponos_core::config::settings;

pub use discovery::{spawn_responder, DISCOVERY_PORT};
pub use error::ApiError;
pub use peers::spawn_background;

pub fn router() -> Router {
    let api = Router::new()
        .route("/api/health", get(health))
        .merge(library::routes())
        .merge(stream::routes())
        .merge(sync::routes())
        .merge(downloads::routes())
        .merge(radio::routes())
        .merge(peers::routes())
        .merge(peer_sync::routes())
        .merge(pairing::routes());
    let settings = settings();
    let api = if settings.serve_frontend && settings.frontend_dir.exists() { api.fallback(spa) } else { api };
    api.layer(axum::middleware::from_fn(pairing::guard))
}

async fn health() -> axum::Json<serde_json::Value> {
    axum::Json(json!({"ok": true, "music_dir": settings().music_dir.to_string_lossy()}))
}

async fn spa(request: Request) -> Response {
    let directory = settings().frontend_dir.clone();
    let index = directory.join("index.html");
    let service = ServeDir::new(&directory).fallback(ServeFile::new(index));
    service.oneshot(request).await.unwrap_or_else(|never| match never {}).into_response()
}

pub fn start_core() -> anyhow::Result<()> {
    ponos_core::start()
}

pub async fn serve(address: SocketAddr) -> anyhow::Result<()> {
    let listener = tokio::net::TcpListener::bind(address).await?;
    peers::spawn_background();
    log::info!("ponos server listening on http://{address}");
    axum::serve(listener, router().into_make_service_with_connect_info::<SocketAddr>()).await?;
    Ok(())
}
