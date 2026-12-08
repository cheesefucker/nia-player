use std::net::UdpSocket;

use serde_json::json;

pub const DISCOVERY_PORT: u16 = 8766;

pub const MAGIC: &[u8] = b"PONOS-DISCOVER";

static OWN_PORT: std::sync::atomic::AtomicU16 = std::sync::atomic::AtomicU16::new(8765);

pub fn own_port() -> u16 {
    OWN_PORT.load(std::sync::atomic::Ordering::SeqCst)
}

pub fn spawn_responder(http_port: u16) {
    OWN_PORT.store(http_port, std::sync::atomic::Ordering::SeqCst);
    let name = hostname::get().map(|name| name.to_string_lossy().into_owned()).unwrap_or_default();
    let id = ponos_core::config::device_id();
    std::thread::Builder::new()
        .name("discovery".into())
        .spawn(move || {
            let socket = match UdpSocket::bind(("0.0.0.0", DISCOVERY_PORT)) {
                Ok(socket) => socket,
                Err(error) => {
                    log::warn!("discovery: {error}");
                    return;
                }
            };
            log::info!("discovery: listening on udp {DISCOVERY_PORT} as {name} ({id})");
            let answer = json!({"id": id, "name": name, "port": http_port}).to_string();
            let mut buffer = [0u8; 64];
            loop {
                match socket.recv_from(&mut buffer) {
                    Ok((size, peer)) if &buffer[..size] == MAGIC => {
                        if let Err(error) = socket.send_to(answer.as_bytes(), peer) {
                            log::warn!("discovery: {error}");
                        }
                    }
                    Ok(_) => {}
                    Err(error) => {
                        log::warn!("discovery: {error}");
                        return;
                    }
                }
            }
        })
        .expect("discovery thread");
}