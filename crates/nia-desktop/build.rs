fn main() {
    println!("cargo:rerun-if-changed=assets/nia.ico");
    if std::env::var("CARGO_CFG_TARGET_OS").as_deref() != Ok("windows") {
        return;
    }
    let mut resource = winresource::WindowsResource::new();
    resource.set_icon("assets/nia.ico");
    resource.set("ProductName", "nia");
    resource.set("FileDescription", "nia");
    if let Err(error) = resource.compile() {
        println!("cargo:warning=windows resources were not embedded: {error}");
    }
}
