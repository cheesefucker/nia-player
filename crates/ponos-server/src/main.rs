use std::net::SocketAddr;

use ponos_core::config::Settings;
use ponos_core::sources::slskd;

#[tokio::main]
async fn main() -> anyhow::Result<()> {
    env_logger::Builder::from_env(env_logger::Env::default().default_filter_or("info,librqbit=warn,librqbit_dht=warn")).init();
    let mut settings = Settings::from_env();
    let slskd_binary = std::env::var("PONOS_SLSKD_BIN").ok().filter(|binary| !binary.is_empty());
    let slskd_port = std::env::var("PONOS_SLSKD_PORT").ok().and_then(|port| port.parse().ok()).unwrap_or(slskd::DEFAULT_PORT);
    if slskd_binary.is_some() {
        let managed = slskd::prepare(&settings.data_dir, &settings.downloads_dir, slskd_port)?;
        settings.slskd_url = managed.url;
        settings.slskd_api_key = managed.api_key;
    }
    let data_dir = settings.data_dir.clone();
    ponos_core::config::init(settings);
    ponos_server::start_core()?;
    if let Some(binary) = slskd_binary {
        slskd::spawn(binary, data_dir, slskd_port);
    }
    let host = std::env::var("PONOS_HOST").unwrap_or_else(|_| "0.0.0.0".to_string());
    let port = std::env::var("PONOS_PORT").ok().and_then(|port| port.parse().ok()).unwrap_or(8765u16);
    let address: SocketAddr = format!("{host}:{port}").parse()?;
    let result = ponos_server::serve(address).await;
    slskd::stop();
    result
}
