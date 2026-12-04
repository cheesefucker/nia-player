fn main() {
    println!("cargo:rerun-if-changed=assets/ponos.ico");
    if std::env::var("CARGO_CFG_TARGET_OS").as_deref() != Ok("windows") {
        return;
    }
    let mut resource = winresource::WindowsResource::new();
    resource.set_icon("assets/ponos.ico");
    resource.set("ProductName", "ponos");
    resource.set("FileDescription", "ponos music");
    if let Err(error) = resource.compile() {
        println!("cargo:warning=windows resources were not embedded: {error}");
    }
}
