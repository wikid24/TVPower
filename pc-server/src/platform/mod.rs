//! OS abstraction facade for TV Power PC Server.
//!
//! Adding a new desktop OS (e.g. macOS) requires only implementing a sibling module under
//! `src/platform/<os>/` exposing `run_cli(&[String])` and wiring one `#[cfg]` arm here.

#[cfg(windows)]
mod windows;
#[cfg(windows)]
pub use windows::*;

#[cfg(target_os = "linux")]
mod linux;
#[cfg(target_os = "linux")]
pub use linux::*;

#[cfg(target_os = "macos")]
mod macos;
#[cfg(target_os = "macos")]
pub use macos::*;

#[cfg(not(any(windows, target_os = "linux", target_os = "macos")))]
pub fn run_cli(_args: &[String]) {
    eprintln!("TV Power PC Server currently supports Windows, Linux, and macOS.");
}

#[cfg(not(any(windows, target_os = "linux", target_os = "macos")))]
pub(crate) fn trim_working_set() {}
