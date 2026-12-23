fn main() {
    let target_os = std::env::var("CARGO_CFG_TARGET_OS").unwrap_or_default();
    let target_env = std::env::var("CARGO_CFG_TARGET_ENV").unwrap_or_default();
    if target_os == "windows" && target_env == "msvc" {
        // Delay-load GUI, Shell, COM, and WinHTTP DLLs so headless `--service` and
        // `--input-agent` processes never map ~20 MB of unused Windows libraries into RAM.
        println!("cargo:rustc-link-lib=delayimp");
        for dll in [
            "SHELL32.dll",
            "ole32.dll",
            "SHLWAPI.dll",
            "WINHTTP.dll",
            "GDI32.dll",
            "USER32.dll",
            "POWRPROF.dll",
            "USERENV.dll",
            "WTSAPI32.dll",
        ] {
            println!("cargo:rustc-link-arg=/DELAYLOAD:{dll}");
        }
        // Suppress LNK4199 when a test binary doesn't reference every delay-loaded DLL.
        println!("cargo:rustc-link-arg=/IGNORE:4199");
        // Compact 512 KB stack reserve / 16 KB initial commit (down from 1 MB default).
        println!("cargo:rustc-link-arg=/STACK:524288,16384");
    }
}
