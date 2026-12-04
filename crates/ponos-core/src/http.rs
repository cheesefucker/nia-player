use std::sync::LazyLock;
use std::time::Duration;

use reqwest::blocking::Client;

pub const USER_AGENT: &str = "ponos-music/0.1 ( self-hosted personal music library )";

pub static CLIENT: LazyLock<Client> = LazyLock::new(|| {
    Client::builder()
        .user_agent(USER_AGENT)
        .timeout(Duration::from_secs(30))
        .build()
        .expect("http client")
});

pub fn client() -> &'static Client {
    &CLIENT
}
