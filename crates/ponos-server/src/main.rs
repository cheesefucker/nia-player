use std::net::SocketAddr;

#[tokio::main]
async fn main() -> anyhow::Result<()> {
    env_logger::Builder::from_env(env_logger::Env::default().default_filter_or("info")).init();
    ponos_server::start_core()?;
    let host = std::env::var("PONOS_HOST").unwrap_or_else(|_| "0.0.0.0".to_string());
    let port = std::env::var("PONOS_PORT").ok().and_then(|port| port.parse().ok()).unwrap_or(8765u16);
    let address: SocketAddr = format!("{host}:{port}").parse()?;
    ponos_server::serve(address).await
}
