use std::path::Path;

use axum::body::Body;
use axum::http::{HeaderMap, HeaderValue, Request, header};
use axum::response::{IntoResponse, Response};
use tower::ServiceExt;
use tower_http::services::ServeFile;

use crate::error::ApiError;

pub async fn serve_file(path: &Path, request_headers: &HeaderMap, content_type: &str, extra: &[(header::HeaderName, String)]) -> Result<Response, ApiError> {
    let mut request = Request::builder().uri("/").body(Body::empty()).map_err(|error| ApiError::internal(error.to_string()))?;
    for name in [header::RANGE, header::IF_RANGE, header::IF_MODIFIED_SINCE, header::IF_NONE_MATCH] {
        if let Some(value) = request_headers.get(&name) {
            request.headers_mut().insert(name, value.clone());
        }
    }
    let response = ServeFile::new(path).oneshot(request).await.unwrap_or_else(|never| match never {});
    let mut response = response.into_response();
    if let Ok(value) = HeaderValue::from_str(content_type) {
        response.headers_mut().insert(header::CONTENT_TYPE, value);
    }
    for (name, value) in extra {
        if let Ok(value) = HeaderValue::from_str(value) {
            response.headers_mut().insert(name.clone(), value);
        }
    }
    Ok(response)
}

pub fn bytes_response(data: Vec<u8>, content_type: &str, cache: &str) -> Response {
    ([(header::CONTENT_TYPE, content_type.to_string()), (header::CACHE_CONTROL, cache.to_string())], data).into_response()
}

pub fn attachment(filename: &str) -> String {
    let ascii: String = filename.chars().map(|ch| if ch.is_ascii() && ch != '"' { ch } else { '_' }).collect();
    format!("attachment; filename=\"{ascii}\"; filename*=UTF-8''{}", urlencoding::encode(filename))
}
