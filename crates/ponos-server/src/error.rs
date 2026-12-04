use axum::Json;
use axum::http::StatusCode;
use axum::response::{IntoResponse, Response};
use serde_json::{Value, json};

use ponos_core::BadRequest;
use ponos_core::sources::engine::TorrentError;
use ponos_core::sources::soulseek::SoulseekError;

#[derive(Debug)]
pub struct ApiError {
    pub status: StatusCode,
    pub detail: String,
}

impl ApiError {
    pub fn new(status: u16, detail: impl Into<String>) -> ApiError {
        ApiError { status: StatusCode::from_u16(status).unwrap_or(StatusCode::INTERNAL_SERVER_ERROR), detail: detail.into() }
    }

    pub fn not_found(detail: impl Into<String>) -> ApiError {
        ApiError::new(404, detail)
    }

    pub fn bad_request(detail: impl Into<String>) -> ApiError {
        ApiError::new(400, detail)
    }

    pub fn internal(detail: impl Into<String>) -> ApiError {
        ApiError::new(500, detail)
    }
}

impl IntoResponse for ApiError {
    fn into_response(self) -> Response {
        (self.status, Json(json!({"detail": self.detail}))).into_response()
    }
}

impl From<anyhow::Error> for ApiError {
    fn from(error: anyhow::Error) -> ApiError {
        if let Some(bad) = error.downcast_ref::<BadRequest>() {
            return ApiError::bad_request(bad.0.clone());
        }
        if let Some(torrent) = error.downcast_ref::<TorrentError>() {
            return ApiError::new(503, torrent.0.clone());
        }
        if let Some(soulseek) = error.downcast_ref::<SoulseekError>() {
            return ApiError::new(503, soulseek.0.clone());
        }
        ApiError::internal(format!("{error:#}"))
    }
}

impl From<rusqlite::Error> for ApiError {
    fn from(error: rusqlite::Error) -> ApiError {
        ApiError::internal(error.to_string())
    }
}

impl From<std::io::Error> for ApiError {
    fn from(error: std::io::Error) -> ApiError {
        ApiError::internal(error.to_string())
    }
}

impl From<TorrentError> for ApiError {
    fn from(error: TorrentError) -> ApiError {
        ApiError::new(503, error.0)
    }
}

impl From<SoulseekError> for ApiError {
    fn from(error: SoulseekError) -> ApiError {
        ApiError::new(503, error.0)
    }
}

pub type ApiResult = Result<Json<Value>, ApiError>;

pub async fn blocking<T, F>(work: F) -> Result<T, ApiError>
where
    F: FnOnce() -> Result<T, ApiError> + Send + 'static,
    T: Send + 'static,
{
    tokio::task::spawn_blocking(work).await.map_err(|error| ApiError::internal(error.to_string()))?
}

pub async fn json<F>(work: F) -> ApiResult
where
    F: FnOnce() -> Result<Value, ApiError> + Send + 'static,
{
    blocking(work).await.map(Json)
}
