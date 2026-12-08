use std::net::UdpSocket;
use std::time::{Duration, Instant};

use serde::Deserialize;

use ponos_server::DISCOVERY_PORT;

const MAGIC: &[u8] = b"PONOS-DISCOVER";
const COLLECT: Duration = Duration::from_millis(2500);
const READ_SLICE: Duration = Duration::from_millis(250);

#[derive(Debug, Clone)]
pub struct FoundServer {
    pub name: String,
    pub url: String,
}

#[derive(Deserialize)]
struct Answer {
    #[serde(default)]
    id: String,
    name: String,
    port: u16,
}

pub fn scan() -> anyhow::Result<Vec<FoundServer>> {
    let socket = UdpSocket::bind("0.0.0.0:0")?;
    socket.set_broadcast(true)?;
    socket.set_read_timeout(Some(READ_SLICE))?;
    socket.send_to(MAGIC, format!("255.255.255.255:{DISCOVERY_PORT}"))?;
    let own = hostname::get().map(|name| name.to_string_lossy().to_lowercase()).unwrap_or_default();
    let own_id = ponos_core::config::device_id();
    let deadline = Instant::now() + COLLECT;
    let mut found: Vec<FoundServer> = Vec::new();
    let mut seen: Vec<String> = Vec::new();
    let mut buffer = [0u8; 256];
    while Instant::now() < deadline {
        match socket.recv_from(&mut buffer) {
            Ok((size, peer)) => {
                let answer: Answer = serde_json::from_slice(&buffer[..size])?;
                let host = peer.ip().to_string();
                if host.starts_with("127.") || host == "0.0.0.0" {
                    continue;
                }
                let same_device = if answer.id.is_empty() {
                    !own.is_empty() && answer.name.to_lowercase() == own
                } else {
                    answer.id == own_id
                };
                if same_device {
                    continue;
                }
                let url = format!("http://{host}:{}", answer.port);
                if seen.contains(&url) {
                    continue;
                }
                seen.push(url.clone());
                found.push(FoundServer {
                    name: answer.name,
                    url,
                });
            }
            Err(error) if error.kind() == std::io::ErrorKind::WouldBlock => {}
            Err(error) => return Err(error.into()),
        }
    }
    found.sort_by(|a, b| a.name.to_lowercase().cmp(&b.name.to_lowercase()).then_with(|| a.url.cmp(&b.url)));
    Ok(found)
}