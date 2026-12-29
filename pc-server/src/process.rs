//! Shared bounded subprocess execution helpers for TV Power PC Server.
//!
//! Centralizes memory-capped stdout/stderr streaming, timeout enforcement with child kill+reap,
//! non-blocking stdin writes with daemon grace windows, and `CREATE_NO_WINDOW` suppression on
//! Windows so callers across `sharing`, `updater`, `server`, and `platform/*` do not duplicate
//! error-prone subprocess plumbing.

use std::io::{self, Read, Write};
use std::process::{Command, Stdio};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::Arc;
use std::thread;
use std::time::{Duration, Instant};

#[cfg(windows)]
const CREATE_NO_WINDOW: u32 = 0x0800_0000;

/// Applies platform-appropriate background flags (`CREATE_NO_WINDOW` on Windows) so helper
/// commands never flash a console window over the user's desktop.
pub fn configure_background(cmd: &mut Command) {
    #[cfg(windows)]
    {
        use std::os::windows::process::CommandExt;
        cmd.creation_flags(CREATE_NO_WINDOW);
    }
    #[cfg(not(windows))]
    {
        let _ = cmd;
    }
}

/// Output captured by [`run_bounded_output`].
#[derive(Debug)]
#[allow(dead_code)]
pub struct BoundedOutput {
    pub success: bool,
    pub stdout: Vec<u8>,
    pub stderr: Vec<u8>,
    pub stdout_truncated: bool,
    pub timed_out: bool,
}

fn read_capped<R: Read>(
    mut reader: R,
    max_bytes: usize,
    exceeded_flag: Option<&AtomicBool>,
) -> (Vec<u8>, bool) {
    let mut buf = Vec::new();
    let mut exceeded = false;
    let mut tmp = [0u8; 8192];
    loop {
        match reader.read(&mut tmp) {
            Ok(0) => break,
            Ok(n) => {
                if buf.len().saturating_add(n) > max_bytes {
                    let take = max_bytes.saturating_sub(buf.len());
                    if take > 0 {
                        buf.extend_from_slice(&tmp[..take]);
                    }
                    exceeded = true;
                    if let Some(flag) = exceeded_flag {
                        flag.store(true, Ordering::Release);
                        break;
                    }
                    // For non-aborting pipes (stderr), keep draining and discarding until EOF
                    // so verbose children (e.g. `wget` progress bars) never block or die with SIGPIPE.
                    continue;
                }
                buf.extend_from_slice(&tmp[..n]);
            }
            Err(e) if e.kind() == io::ErrorKind::Interrupted => continue,
            Err(_) => break,
        }
    }
    (buf, exceeded)
}

/// Spawns `cmd`, captures at most `max_stdout` bytes from stdout (and up to `max_stderr` bytes
/// from stderr when `max_stderr > 0`), and kills + reaps the child if it exceeds `max_stdout` or
/// runs past `timeout`.
pub fn run_bounded_output(
    mut cmd: Command,
    max_stdout: usize,
    max_stderr: usize,
    timeout: Duration,
) -> io::Result<BoundedOutput> {
    configure_background(&mut cmd);
    cmd.stdin(Stdio::null())
        .stdout(Stdio::piped())
        .stderr(if max_stderr > 0 {
            Stdio::piped()
        } else {
            Stdio::null()
        });

    let mut child = cmd.spawn()?;
    let stdout = child.stdout.take();
    let stderr = child.stderr.take();

    let exceeded_flag = Arc::new(AtomicBool::new(false));
    let exceeded_clone = exceeded_flag.clone();
    let stdout_handle = thread::spawn(move || {
        if let Some(s) = stdout {
            read_capped(s, max_stdout, Some(&exceeded_clone))
        } else {
            (Vec::new(), false)
        }
    });

    let stderr_handle = stderr.map(|err_pipe| {
        thread::spawn(move || read_capped(err_pipe, max_stderr, None).0)
    });

    let deadline = Instant::now() + timeout;
    let mut success = false;
    let mut timed_out = false;
    loop {
        match child.try_wait() {
            Ok(Some(st)) => {
                success = st.success();
                break;
            }
            Ok(None) => {
                if exceeded_flag.load(Ordering::Acquire) {
                    let _ = child.kill();
                    let _ = child.wait();
                    break;
                }
                if Instant::now() >= deadline {
                    timed_out = true;
                    let _ = child.kill();
                    let _ = child.wait();
                    break;
                }
                thread::sleep(Duration::from_millis(15));
            }
            Err(_) => {
                let _ = child.kill();
                let _ = child.wait();
                break;
            }
        }
    }

    let (stdout_bytes, stdout_truncated) = stdout_handle
        .join()
        .unwrap_or_else(|_| (Vec::new(), exceeded_flag.load(Ordering::Acquire)));
    let stderr_bytes = stderr_handle
        .and_then(|h| h.join().ok())
        .unwrap_or_default();

    Ok(BoundedOutput {
        success: success && !stdout_truncated && !timed_out,
        stdout: stdout_bytes,
        stderr: stderr_bytes,
        stdout_truncated,
        timed_out,
    })
}

/// Convenience wrapper over [`run_bounded_output`] that discards stderr and returns
/// `(exited_ok, stdout_bytes, stdout_truncated)`.
#[allow(dead_code)]
pub fn run_bounded_stdout(
    cmd: Command,
    max_bytes: usize,
    timeout: Duration,
) -> io::Result<(bool, Vec<u8>, bool)> {
    let out = run_bounded_output(cmd, max_bytes, 0, timeout)?;
    Ok((out.success, out.stdout, out.stdout_truncated))
}

/// Runs `cmd` with null stdio and returns `true` iff it exits successfully within `timeout`
/// (killing and reaping the child on timeout).
#[allow(dead_code)]
pub fn run_bounded_status(mut cmd: Command, timeout: Duration) -> bool {
    configure_background(&mut cmd);
    let Ok(mut child) = cmd
        .stdin(Stdio::null())
        .stdout(Stdio::null())
        .stderr(Stdio::null())
        .spawn()
    else {
        return false;
    };
    let deadline = Instant::now() + timeout;
    loop {
        match child.try_wait() {
            Ok(Some(st)) => return st.success(),
            Ok(None) => {
                if Instant::now() >= deadline {
                    let _ = child.kill();
                    let _ = child.wait();
                    return false;
                }
                thread::sleep(Duration::from_millis(12));
            }
            Err(_) => {
                let _ = child.kill();
                let _ = child.wait();
                return false;
            }
        }
    }
}

/// Spawns a writer process (such as `pbcopy`, `wl-copy`, `xclip`, or `xsel`), streams `stdin_data`
/// on a helper thread so a hung pipe cannot stall the caller, closes stdin, and polls up to
/// `grace` to confirm the child did not fail immediately.
///
/// Returns `Ok(true)` if the child exited with status 0 or drained stdin cleanly and stayed alive
/// as a background clipboard owner (reaped asynchronously), or `Ok(false)` if it failed or stalled
/// without draining stdin.
#[allow(dead_code)]
pub fn run_with_stdin_grace(
    mut cmd: Command,
    stdin_data: &[u8],
    grace: Duration,
) -> io::Result<bool> {
    configure_background(&mut cmd);
    cmd.stdin(Stdio::piped())
        .stdout(Stdio::null())
        .stderr(Stdio::null());
    let mut child = cmd.spawn()?;
    let writer_done = Arc::new(AtomicBool::new(false));
    if let Some(mut stdin) = child.stdin.take() {
        let payload = stdin_data.to_vec();
        let done_flag = writer_done.clone();
        let _ = thread::Builder::new()
            .name("tvp-stdin-write".into())
            .spawn(move || {
                let _ = stdin.write_all(&payload);
                let _ = stdin.flush();
                drop(stdin);
                done_flag.store(true, Ordering::Release);
            });
    } else {
        writer_done.store(true, Ordering::Release);
    }

    let deadline = Instant::now() + grace;
    loop {
        match child.try_wait() {
            Ok(Some(st)) => return Ok(st.success()),
            Ok(None) => {
                if Instant::now() >= deadline {
                    if !writer_done.load(Ordering::Acquire) {
                        let _ = child.kill();
                        let _ = child.wait();
                        return Ok(false);
                    }
                    let _ = thread::spawn(move || {
                        let _ = child.wait();
                    });
                    return Ok(true);
                }
                thread::sleep(Duration::from_millis(15));
            }
            Err(_) => {
                let _ = child.kill();
                let _ = child.wait();
                return Ok(false);
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn shell_cmd(script_unix: &str, script_win: &str) -> Command {
        #[cfg(windows)]
        {
            let _ = script_unix;
            let mut cmd = Command::new("cmd");
            cmd.args(["/C", script_win]);
            cmd
        }
        #[cfg(not(windows))]
        {
            let _ = script_win;
            let mut cmd = Command::new("sh");
            cmd.args(["-c", script_unix]);
            cmd
        }
    }

    #[test]
    fn bounded_output_captures_stdout_and_stderr() {
        let cmd = shell_cmd(
            "printf 'hello-out'; printf 'hello-err' >&2",
            "echo hello-out& echo hello-err 1>&2",
        );
        let out = run_bounded_output(cmd, 1024, 1024, Duration::from_secs(3)).unwrap();
        assert!(out.success);
        assert!(!out.stdout_truncated);
        assert!(!out.timed_out);
        assert!(String::from_utf8_lossy(&out.stdout).contains("hello-out"));
        assert!(String::from_utf8_lossy(&out.stderr).contains("hello-err"));
    }

    #[test]
    fn bounded_output_truncates_and_kills_on_overflow() {
        let cmd = shell_cmd(
            "i=0; while [ $i -lt 200 ]; do printf '0123456789abcdef'; i=$((i+1)); done",
            "for /L %i in (1,1,200) do @echo 0123456789abcdef",
        );
        let out = run_bounded_output(cmd, 64, 0, Duration::from_secs(3)).unwrap();
        assert!(out.stdout_truncated);
        assert!(!out.success);
        assert_eq!(out.stdout.len(), 64);
    }

    #[test]
    fn bounded_output_kills_hung_process_on_timeout() {
        #[cfg(windows)]
        let mut cmd = {
            let mut c = Command::new("ping");
            c.args(["-n", "20", "127.0.0.1"]);
            c
        };
        #[cfg(not(windows))]
        let mut cmd = {
            let mut c = Command::new("sleep");
            c.arg("10");
            c
        };
        cmd.env("LC_ALL", "C");
        let start = Instant::now();
        let out = run_bounded_output(cmd, 1024, 0, Duration::from_millis(120)).unwrap();
        assert!(out.timed_out);
        assert!(!out.success);
        assert!(
            start.elapsed() < Duration::from_secs(3),
            "Timeout kill took too long: {:?}",
            start.elapsed()
        );
    }

    #[test]
    fn bounded_status_reflects_exit_code() {
        assert!(run_bounded_status(
            shell_cmd("exit 0", "exit /b 0"),
            Duration::from_secs(2)
        ));
        assert!(!run_bounded_status(
            shell_cmd("exit 7", "exit /b 7"),
            Duration::from_secs(2)
        ));
    }

    #[test]
    fn stdin_grace_writes_payload_and_succeeds() {
        #[cfg(windows)]
        let cmd = {
            let mut c = Command::new("find");
            c.args(["/c", "/v", ""]);
            c
        };
        #[cfg(not(windows))]
        let cmd = Command::new("cat");

        let ok = run_with_stdin_grace(cmd, b"clipboard-test-payload\n", Duration::from_secs(2))
            .unwrap();
        assert!(ok);
    }
}
