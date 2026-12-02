//! Optional Project X engine injection after the client is spawned.
//!
//! Mirrors `launch/run-projectx.sh`'s `inject_engine()`: once `rs2client` is up
//! and initialized, load the engine bootstrap into it so the engine (funchook
//! hooks, ImGui overlay, in-process MCP, TcpIn sniffer) runs in-process.
//!
//! The mechanism is platform-specific: GDB-`dlopen` of `libprojectxbootstrap.so`
//! on Linux, `CreateRemoteThread(LoadLibraryW)` of `projectxbootstrap.dll` via
//! `projectx_engine_injector.exe` on Windows. macOS has no implementation.
//!
//! Everything here is best-effort: a failure to locate the library, attach, or
//! obtain privileges logs a warning and returns — it never blocks or kills the
//! client launch.

use crate::scheduler::ScriptPlan;

#[cfg(all(unix, not(target_os = "macos")))]
use linux as platform;
#[cfg(windows)]
use windows as platform;

/// Refuses injection when the engine's offset tables do not cover the client build.
///
/// The tables are raw addresses, so an engine built for a different revision does not
/// degrade gracefully — hooks land mid-instruction and struct reads return garbage,
/// which surfaces as a client crash with no obvious cause. Checking first turns that
/// into a message the user can act on.
#[cfg(any(all(unix, not(target_os = "macos")), windows))]
pub(crate) mod revision {
    use std::path::Path;

    fn find(hay: &[u8], needle: &[u8]) -> Option<usize> {
        hay.windows(needle.len()).position(|w| w == needle)
    }

    fn digits_at(data: &[u8], from: usize) -> (String, usize) {
        let mut i = from;
        while i < data.len() && data[i].is_ascii_digit() {
            i += 1;
        }
        (String::from_utf8_lossy(&data[from..i]).into_owned(), i)
    }

    /// The Vulkan Windows client is tagged with this platform name; the OpenGL build of
    /// the same revision only carries `NXT-Windows-64`.
    const VULKAN_TAG: &[u8] = b"NXT-Windows-64-Vulkan";
    const VULKAN_TABLE_SUFFIX: &str = "-vulkan";

    /// Jagex ships each build once per renderer, and the two binaries share a build id
    /// while their offsets differ, so a revision is the pair.
    #[derive(Debug, Clone, PartialEq, Eq, PartialOrd, Ord)]
    pub struct Revision {
        pub build: String,
        pub renderer: &'static str,
    }

    impl std::fmt::Display for Revision {
        fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
            write!(f, "{} ({})", self.build, self.renderer)
        }
    }

    /// Build id the client binary reports (e.g. `949-4`), read from the same
    /// `RS2Engine-<major>-NXT-<minor>` marker the offset updater keys off, together with
    /// the renderer its platform tag names.
    pub fn detect_client_revision(exe: &Path) -> Option<Revision> {
        revision_of_binary(&std::fs::read(exe).ok()?)
    }

    fn revision_of_binary(data: &[u8]) -> Option<Revision> {
        let at = find(data, b"RS2Engine-")?;
        let (major, next) = digits_at(data, at + b"RS2Engine-".len());
        if major.is_empty() || !data[next..].starts_with(b"-NXT-") {
            return None;
        }
        let (minor, _) = digits_at(data, next + b"-NXT-".len());
        if minor.is_empty() {
            return None;
        }
        let renderer = if find(data, VULKAN_TAG).is_some() { "vulkan" } else { "opengl" };
        Some(Revision { build: format!("{}-{}", major, minor), renderer })
    }

    /// `linux-x86_64-949-4` -> `949-4` (opengl), `windows-x86_64-950-1-vulkan` -> `950-1`
    /// (vulkan): the build is the trailing two dash groups once the renderer suffix is off.
    fn revision_from_table_name(stem: &str) -> Option<Revision> {
        let (stem, renderer) = match stem.strip_suffix(VULKAN_TABLE_SUFFIX) {
            Some(rest) => (rest, "vulkan"),
            None => (stem, "opengl"),
        };
        let mut parts = stem.rsplitn(3, '-');
        let minor = parts.next()?;
        let major = parts.next()?;
        if major.is_empty() || minor.is_empty()
            || !major.bytes().all(|b| b.is_ascii_digit()) || !minor.bytes().all(|b| b.is_ascii_digit())
        {
            return None;
        }
        Some(Revision { build: format!("{}-{}", major, minor), renderer })
    }

    /// Revisions the engine jar carries offset tables for. Entry names sit in the zip's
    /// local headers uncompressed, so they can be read without a zip dependency.
    pub fn engine_supported_revisions(jar: &Path) -> Vec<Revision> {
        let Ok(data) = std::fs::read(jar) else {
            return Vec::new();
        };
        let mut out: Vec<Revision> = Vec::new();
        let mut i = 0usize;
        while let Some(rel) = find(&data[i..], b"offsets/") {
            let start = i + rel + b"offsets/".len();
            let window = &data[start..data.len().min(start + 128)];
            if let Some(end) = find(window, b".json") {
                if let Ok(stem) = std::str::from_utf8(&window[..end]) {
                    if let Some(revision) = revision_from_table_name(stem) {
                        out.push(revision);
                    }
                }
            }
            i = start;
        }
        out.sort();
        out.dedup();
        out
    }

    /// Whether the installed engine carries any offset table for `renderer`.
    ///
    /// Checked before a launch, where the build is not known yet — the client has not
    /// been downloaded — so this asks only whether the renderer is covered at all.
    /// A table for the wrong build still gets caught by [`guard`] at injection time.
    ///
    /// An engine that cannot be read is reported as covering the renderer: the same
    /// reasoning as [`guard`]'s, in that missing evidence is not evidence of a
    /// mismatch, and letting it through leaves the clear message from `guard` to be
    /// the one the user sees.
    pub fn engine_has_renderer(engine_home: &Path, renderer: &str) -> bool {
        let Some(jar) = crate::engine::installed_engine_jar(engine_home) else {
            return true;
        };
        let supported = engine_supported_revisions(&jar);
        supported.is_empty() || supported.iter().any(|r| r.renderer == renderer)
    }

    /// `Ok(())` when the engine covers this client, or when either side cannot be
    /// determined — an unreadable binary or a jar without tables is not evidence of a
    /// mismatch, and blocking on it would make injection fail for the wrong reason.
    pub fn guard(client_exe: &Path, engine_home: &Path) -> anyhow::Result<()> {
        let Some(client_revision) = detect_client_revision(client_exe) else {
            log::warn!(
                "Could not read a build marker from {}; skipping the engine revision check.",
                client_exe.display()
            );
            return Ok(());
        };
        let Some(jar) = crate::engine::installed_engine_jar(engine_home) else {
            log::warn!(
                "No engine jar found in {}; skipping the engine revision check.",
                engine_home.display()
            );
            return Ok(());
        };
        let supported = engine_supported_revisions(&jar);
        if supported.is_empty() {
            log::warn!(
                "{} carries no offset tables; skipping the engine revision check.",
                jar.display()
            );
            return Ok(());
        }
        if supported.contains(&client_revision) {
            log::info!(
                "Engine revision check passed: client build {} is covered.",
                client_revision
            );
            return Ok(());
        }
        anyhow::bail!(
            "The Project X plugin engine is out of date and injection was refused.\n\n\
             This client is build {}, but the engine only has offset tables for {}.\n\n\
             Injecting it would hook wrong addresses and crash the client. Re-run the offset \
             updater for build {}, then rebuild the engine with\n  \
             ./gradlew :client-plugin-engine:shadowJar",
            client_revision,
            supported.iter().map(|r| r.to_string()).collect::<Vec<_>>().join(", "),
            client_revision
        )
    }

    #[cfg(test)]
    mod tests {
        use super::*;

        #[test]
        fn a_vulkan_table_name_is_the_same_build_with_the_vulkan_renderer() {
            assert_eq!(
                revision_from_table_name("windows-x86_64-950-1-vulkan"),
                Some(Revision { build: "950-1".into(), renderer: "vulkan" })
            );
            assert_eq!(
                revision_from_table_name("windows-x86_64-950-1"),
                Some(Revision { build: "950-1".into(), renderer: "opengl" })
            );
            assert_eq!(revision_from_table_name("index"), None);
        }

        #[test]
        fn the_platform_tag_tells_the_two_builds_of_a_revision_apart() {
            let opengl = b"...RS2Engine-950-NXT-1\0...NXT-Windows-64\0...".to_vec();
            let vulkan = b"...RS2Engine-950-NXT-1\0...NXT-Windows-64-Vulkan\0...".to_vec();
            assert_eq!(revision_of_binary(&opengl).unwrap().renderer, "opengl");
            assert_eq!(revision_of_binary(&vulkan).unwrap().renderer, "vulkan");
            assert_eq!(revision_of_binary(&vulkan).unwrap().build, "950-1");
        }
    }
}

/// Kick off Project X engine injection for a freshly-spawned client.
///
/// `launcher_pid` is the pid the launcher spawned (`rs3linux` / `rs3windows.exe`).
/// The real game process is its `rs2client` descendant, so the injector resolves
/// the actual target by enumerating processes for the newest non-injected
/// `rs2client`, preferring one descended from `launcher_pid`.
///
/// The wait + inject runs on a detached background thread so the launcher UI is
/// never blocked for the init delay.
/// A `plan` is handed to the engine once it is in, so the client starts its scripts unattended.
pub fn maybe_inject_projectx(launcher_pid: u32, plan: Option<ScriptPlan>) {
    #[cfg(any(all(unix, not(target_os = "macos")), windows))]
    {
        std::thread::Builder::new()
            .name("projectx-inject".to_string())
            .spawn(move || platform::inject(launcher_pid, plan))
            .map(|_| ())
            .unwrap_or_else(|e| {
                log::warn!("Failed to spawn Project X injection thread: {}", e);
            });
    }

    #[cfg(not(any(all(unix, not(target_os = "macos")), windows)))]
    {
        let _ = (launcher_pid, plan);
        log::warn!(
            "Auto-inject Project X is enabled but not supported on this platform; skipping injection."
        );
    }
}

/// Inject the Project X engine into a SPECIFIC, already-running `rs2client` pid.
/// Unlike [`maybe_inject_projectx`], this does not scan for the newest descendant
/// — the caller picks the exact target (e.g. the Clients panel injecting one
/// row). Runs synchronously and may block on a pkexec/sudo prompt on Linux, so
/// callers must invoke it off the UI thread.
#[cfg(all(unix, not(target_os = "macos")))]
pub fn inject_into_pid(pid: u32) -> anyhow::Result<()> {
    platform::inject_pid(pid)
}

#[cfg(windows)]
pub fn inject_into_pid(pid: u32) -> anyhow::Result<()> {
    let injected = !platform::is_already_injected(pid);
    platform::inject_pid(pid)?;
    if injected {
        platform::follow_relaunches_in_background(pid);
    }
    Ok(())
}

#[cfg(not(any(all(unix, not(target_os = "macos")), windows)))]
pub fn inject_into_pid(pid: u32) -> anyhow::Result<()> {
    let _ = pid;
    anyhow::bail!("Project X engine injection is not supported on this platform")
}

#[cfg(all(unix, not(target_os = "macos")))]
pub(crate) mod linux {
    use crate::scheduler::{deliver_in_background, ScriptPlan};
    use std::path::{Path, PathBuf};
    use std::process::{Command, Stdio};
    use std::time::Duration;

    pub(crate) const ENGINE_SO_NAME: &str = crate::engine::BOOTSTRAP_NAME;
    /// `dlopen` flags used by `client-plugin-engine/inject` / run-projectx.sh:
    /// `RTLD_NOW | RTLD_GLOBAL | RTLD_NODELETE` == 0x2 | 0x100 | 0x1000 == 4362.
    const DLOPEN_FLAGS: i32 = 4362;
    const DEFAULT_INJECT_DELAY_SECS: u64 = 8;
    const DISCOVERY_POLL_INTERVAL: Duration = Duration::from_millis(250);
    const DISCOVERY_TIMEOUT: Duration = Duration::from_secs(300);

    /// Resolved injection inputs: the absolute `.so` path, the JDK home, and the
    /// `PROJECTX_HOME_DIR` (the directory containing the `.so`). Shared by both the
    /// auto-inject (newest-descendant) path and the per-pid path so the env
    /// resolution lives in one place.
    struct InjectEnv {
        engine_so: PathBuf,
        java_home: String,
        home_dir: PathBuf,
    }

    /// Locate the `.so`, canonicalize it (pkexec/sudo reset cwd, so the path handed
    /// to gdb must be absolute), and read JAVA_HOME. Returns an error string the
    /// caller can log or surface.
    fn resolve_inject_env() -> anyhow::Result<InjectEnv> {
        use anyhow::anyhow;

        let engine_so = locate_engine_so().ok_or_else(|| {
            anyhow!(
                "{} not found. Build it with `./gradlew :client-plugin-engine:buildNativeBootstrap`.",
                ENGINE_SO_NAME
            )
        })?;
        let engine_so = std::fs::canonicalize(&engine_so).unwrap_or(engine_so);

        let java_home = crate::java::resolve_home()
            .ok_or_else(|| {
                anyhow!(
                    "no Java 25 or newer could be found (any JDK from 25 up works). Searched {}. \
                     Install one, or set JAVA_HOME to its folder.",
                    crate::java::searched_locations()
                )
            })?
            .to_string_lossy()
            .into_owned();

        // PROJECTX_HOME_DIR = the directory containing the .so (matches run-projectx.sh).
        let home_dir = engine_so
            .parent()
            .map(|p| p.to_path_buf())
            .unwrap_or_else(|| PathBuf::from("."));

        Ok(InjectEnv {
            engine_so,
            java_home,
            home_dir,
        })
    }

    pub fn inject(launcher_pid: u32, plan: Option<ScriptPlan>) {
        let env = match resolve_inject_env() {
            Ok(e) => e,
            Err(e) => {
                log::warn!("Auto-inject enabled but {}. Skipping injection.", e);
                return;
            }
        };

        // `rs3linux` downloads/verifies before it execs the game, so how long
        // rs2client takes to appear varies by minutes on a cold install. Poll for
        // it rather than assuming it exists after a fixed wait, then give the
        // process the settle time the engine needs to find initialized state.
        let target_pid = match wait_for_target_pid(launcher_pid, true) {
            Some(p) => p,
            None => {
                log::warn!(
                    "Auto-inject: no live, non-injected rs2client process appeared within {}s; skipping.",
                    DISCOVERY_TIMEOUT.as_secs()
                );
                return;
            }
        };

        let settle = inject_delay();
        log::info!(
            "Auto-inject: rs2client pid {} found; letting it initialize for {}s",
            target_pid,
            settle.as_secs()
        );
        std::thread::sleep(settle);

        if is_already_injected(target_pid) {
            log::info!(
                "Auto-inject: {} already mapped in pid {}; skipping.",
                ENGINE_SO_NAME, target_pid
            );
            if let Some(plan) = plan {
                deliver_in_background(target_pid, plan);
            }
            return;
        }

        if let Ok(exe) = std::fs::read_link(format!("/proc/{}/exe", target_pid)) {
            if let Err(e) = super::revision::guard(&exe, &env.home_dir) {
                log::error!("Auto-inject: {}", e);
                return;
            }
        }

        log::info!(
            "Auto-inject: injecting {} into rs2client pid {} (PROJECTX_HOME_DIR={})",
            env.engine_so.display(),
            target_pid,
            env.home_dir.display()
        );

        match run_gdb_inject(target_pid, &env.engine_so, &env.java_home, &env.home_dir) {
            Ok(()) => {
                log::info!("Auto-inject: bootstrap loaded into pid {}", target_pid);
                crate::game::control::report_engine_start(target_pid);
                if let Some(plan) = plan {
                    deliver_in_background(target_pid, plan);
                }
            }
            Err(e) => log::warn!("Auto-inject: injection failed (continuing): {}", e),
        }
    }

    /// First-inject into a SPECIFIC pid. Unlike [`inject`], this does not wait or
    /// scan for a descendant — the caller already chose the exact target. Returns
    /// an error so the UI can report failure (the auto path only logs).
    pub fn inject_pid(pid: u32) -> anyhow::Result<()> {
        use anyhow::{anyhow, bail};

        if !proc_is_rs2client(pid) {
            bail!("pid {} is not a live rs2client process", pid);
        }
        if is_already_injected(pid) {
            // Already mapped — the engine is in-process; the caller should drive
            // reinject/uninject via the control socket, not GDB.
            return Ok(());
        }

        let env = resolve_inject_env().map_err(|e| anyhow!("{}", e))?;

        if let Ok(exe) = std::fs::read_link(format!("/proc/{}/exe", pid)) {
            super::revision::guard(&exe, &env.home_dir)?;
        }

        log::info!(
            "Inject: injecting {} into rs2client pid {} (PROJECTX_HOME_DIR={})",
            env.engine_so.display(),
            pid,
            env.home_dir.display()
        );

        run_gdb_inject(pid, &env.engine_so, &env.java_home, &env.home_dir)
    }

    /// How long to let a freshly-appeared rs2client initialize before injecting.
    fn inject_delay() -> Duration {
        let secs = std::env::var("INJECT_DELAY")
            .ok()
            .and_then(|v| v.parse::<u64>().ok())
            .unwrap_or(DEFAULT_INJECT_DELAY_SECS);
        Duration::from_secs(secs)
    }

    /// Poll for an injectable rs2client until [`DISCOVERY_TIMEOUT`] elapses.
    fn wait_for_target_pid(launcher_pid: u32, require_uninjected: bool) -> Option<u32> {
        let deadline = std::time::Instant::now() + DISCOVERY_TIMEOUT;
        loop {
            if let Some(pid) = resolve_target_pid(launcher_pid, require_uninjected) {
                return Some(pid);
            }
            if std::time::Instant::now() >= deadline {
                return None;
            }
            std::thread::sleep(DISCOVERY_POLL_INTERVAL);
        }
    }

    /// Locate `libprojectxbootstrap.so`. The launcher may run from anywhere, so
    /// check several sensible slots in order:
    /// 1. `$PROJECTX_HOME_DIR/<so>` if the env var is set
    /// 2. relative to the current working dir: `client-plugin-engine/build/libs/<so>`
    /// 3. walk up from the launcher exe looking for `client-plugin-engine/build/libs/<so>`
    ///    (handles `client/launcher/target/<profile>/bolt-rs3` dev layouts and
    ///    deploys nested under the repo)
    fn locate_engine_so() -> Option<PathBuf> {
        crate::engine::find_bootstrap()
    }

    /// Find the rs2client pid to inject into. Scans `/proc` for the newest
    /// `rs2client` process that is not already injected, preferring one that is a
    /// descendant of `launcher_pid` (the rs3linux we spawned).
    /// `require_uninjected` excludes clients that already carry the engine bootstrap.
    /// Only the engine path wants that; it is a parameter so the flag is stated at the
    /// call site rather than baked in.
    fn resolve_target_pid(launcher_pid: u32, require_uninjected: bool) -> Option<u32> {
        let mut best: Option<(u32, u64)> = None; // (pid, start_time)
        let mut best_descendant: Option<(u32, u64)> = None;

        let entries = std::fs::read_dir("/proc").ok()?;
        for entry in entries.flatten() {
            let name = entry.file_name();
            let pid: u32 = match name.to_str().and_then(|s| s.parse().ok()) {
                Some(p) => p,
                None => continue,
            };

            if !proc_is_rs2client(pid) {
                continue;
            }
            if require_uninjected && is_already_injected(pid) {
                continue;
            }

            let start = proc_start_time(pid).unwrap_or(0);

            if is_descendant_of(pid, launcher_pid) {
                if best_descendant.map(|(_, s)| start >= s).unwrap_or(true) {
                    best_descendant = Some((pid, start));
                }
            }
            if best.map(|(_, s)| start >= s).unwrap_or(true) {
                best = Some((pid, start));
            }
        }

        best_descendant.or(best).map(|(pid, _)| pid)
    }

    pub(crate) fn proc_is_rs2client(pid: u32) -> bool {
        let cmdline = match std::fs::read(format!("/proc/{}/cmdline", pid)) {
            Ok(c) => c,
            Err(_) => return false,
        };
        // cmdline is NUL-separated; argv[0] is the executable path.
        cmdline
            .split(|&b| b == 0)
            .next()
            .map(|arg0| String::from_utf8_lossy(arg0).contains("rs2client"))
            .unwrap_or(false)
    }

    pub(crate) fn is_already_injected(pid: u32) -> bool {
        match std::fs::read_to_string(format!("/proc/{}/maps", pid)) {
            Ok(maps) => maps.contains(ENGINE_SO_NAME),
            Err(_) => false,
        }
    }

    /// Process start time in clock ticks since boot — field 22 of
    /// `/proc/<pid>/stat`. Parsed after the last `)` because the `comm` field is
    /// parenthesized and may itself contain spaces or parens.
    fn proc_start_time(pid: u32) -> Option<u64> {
        let stat = std::fs::read_to_string(format!("/proc/{}/stat", pid)).ok()?;
        let after_comm = &stat[stat.rfind(')')? + 1..];
        // Fields resume at `state` (field 3), so starttime (field 22) is the
        // 20th token of the remainder.
        after_comm.split_whitespace().nth(19)?.parse().ok()
    }

    /// Walk the `PPid` chain of `pid` up to a small depth, returning true if
    /// `ancestor` is reached. Cheap guard against picking an unrelated rs2client.
    fn is_descendant_of(pid: u32, ancestor: u32) -> bool {
        let mut current = pid;
        for _ in 0..8 {
            if current == ancestor {
                return true;
            }
            match proc_ppid(current) {
                Some(0) | None => return false,
                Some(ppid) => current = ppid,
            }
        }
        false
    }

    fn proc_ppid(pid: u32) -> Option<u32> {
        let status = std::fs::read_to_string(format!("/proc/{}/status", pid)).ok()?;
        for line in status.lines() {
            if let Some(rest) = line.strip_prefix("PPid:") {
                return rest.trim().parse().ok();
            }
        }
        None
    }

    /// Invoke GDB to `dlopen` the engine `.so` into the target.
    ///
    /// Attaching to an already-running, non-child process needs privileges
    /// (`ptrace_scope` is typically `1`). Escalation order, preferring the most
    /// user-friendly automatic prompt:
    ///   1. plain `gdb` when `ptrace_scope == 0` (no elevation needed);
    ///   2. `pkexec gdb` — PolicyKit pops a GRAPHICAL password dialog that works
    ///      in a GUI app with no TTY (the desktop polkit agent renders it);
    ///   3. `sudo -n gdb` — non-interactive fallback for NOPASSWD/headless setups.
    ///
    /// On total failure we report cleanly (never hang on a prompt, never kill the
    /// launch). pkexec/sudo reset cwd+env, but the `.so` is passed as an absolute
    /// path and the target's JAVA_HOME/PROJECTX_HOME_DIR are set via gdb `setenv`
    /// calls inside the target, so the reset is harmless.
    fn run_gdb_inject(
        pid: u32,
        engine_so: &Path,
        java_home: &str,
        home_dir: &Path,
    ) -> anyhow::Result<()> {
        use anyhow::bail;

        if find_on_path("gdb").is_none() {
            bail!(
                "gdb is not installed, and on Linux the engine is loaded into the client through it. \
                 Install it with your package manager (for example `sudo apt install gdb`, \
                 `sudo dnf install gdb` or `sudo pacman -S gdb`) and inject again."
            );
        }

        let so = gdb_quote(&engine_so.to_string_lossy());
        let home = gdb_quote(&home_dir.to_string_lossy());
        let java_home = gdb_quote(java_home);

        let gdb_args = |program: &str, extra: &[&str]| -> Vec<String> {
            let mut v: Vec<String> = extra.iter().map(|s| s.to_string()).collect();
            v.push(program.to_string());
            v.extend([
                "-p".to_string(),
                pid.to_string(),
                "-batch".to_string(),
                "-ex".to_string(),
                format!("call (int) setenv(\"JAVA_HOME\", \"{}\", 1)", java_home),
                "-ex".to_string(),
                format!("call (int) setenv(\"PROJECTX_HOME_DIR\", \"{}\", 1)", home),
                "-ex".to_string(),
                format!("call (void*) dlopen(\"{}\", {})", so, DLOPEN_FLAGS),
                "-ex".to_string(),
                "call (char*) dlerror()".to_string(),
                "-ex".to_string(),
                "detach".to_string(),
                "-ex".to_string(),
                "quit".to_string(),
            ]);
            v
        };

        // Plain gdb only when ptrace is unrestricted; then pkexec, whose PolicyKit agent shows a
        // graphical prompt in a GUI app with no terminal; then `sudo -n` for NOPASSWD setups, where
        // -n fails fast instead of hanging on a password prompt nobody can see.
        let mut ladder: Vec<(&str, &[&str])> = Vec::new();
        if ptrace_scope_allows_plain() {
            ladder.push(("gdb", &[]));
        }
        ladder.push(("pkexec gdb", &["pkexec"]));
        ladder.push(("sudo -n gdb", &["sudo", "-n"]));

        let mut refusals: Vec<String> = Vec::new();
        for (label, prefix) in ladder {
            let args = gdb_args("gdb", prefix);
            let run = match run_capturing(&args[0], &args[1..]) {
                Ok(run) => run,
                Err(e) => {
                    log::warn!("Inject: {} could not be run: {}", label, e);
                    refusals.push(format!("{} could not be run ({})", label, e));
                    continue;
                }
            };
            match gdb_outcome(&run.output) {
                GdbOutcome::Loaded => return Ok(()),
                GdbOutcome::LoadFailed(reason) => {
                    log::warn!("Inject: {} attached but the load failed. gdb said:\n{}", label, tail(&run.output));
                    bail!(
                        "the client was attached, but it could not load {}: {}",
                        engine_so.display(),
                        reason
                    );
                }
                GdbOutcome::NotAttached(reason) => {
                    let why = refusal(label, run.code, reason.as_deref());
                    log::warn!("Inject: {}. gdb said:\n{}", why, tail(&run.output));
                    refusals.push(why);
                }
            }
        }

        bail!(
            "could not attach to the client: {}. Install a PolicyKit agent for a graphical \
             password prompt, add a NOPASSWD sudoers rule for gdb, or set \
             /proc/sys/kernel/yama/ptrace_scope to 0.",
            refusals.join("; ")
        )
    }

    #[derive(Debug, PartialEq, Eq)]
    enum GdbOutcome {
        Loaded,
        /// gdb got into the process, so asking again with more privileges would fail the same way.
        LoadFailed(String),
        NotAttached(Option<String>),
    }

    /// What a `gdb -batch` run of [`run_gdb_inject`]'s commands achieved. Its exit status cannot
    /// say: the final `quit` succeeds whether or not the attach and the `dlopen` call before it did.
    fn gdb_outcome(output: &str) -> GdbOutcome {
        let values: Vec<&str> = output.lines().filter_map(history_value).collect();

        if let Some(at) = values.iter().position(|v| v.starts_with("(void *)")) {
            if values[at].trim_start_matches("(void *)").trim() != "0x0" {
                return GdbOutcome::Loaded;
            }
            let reason = values
                .get(at + 1)
                .and_then(|v| quoted(v))
                .unwrap_or("dlopen returned nothing and dlerror gave no reason");
            return GdbOutcome::LoadFailed(reason.to_string());
        }

        if !values.is_empty() {
            let reason = output
                .lines()
                .map(str::trim)
                .filter(|l| !l.is_empty() && !l.starts_with('$') && !l.starts_with('['))
                .last()
                .unwrap_or("gdb could not call dlopen in the client");
            return GdbOutcome::LoadFailed(reason.to_string());
        }

        let reason = output
            .lines()
            .map(str::trim)
            .find(|l| l.starts_with("ptrace:"))
            .or_else(|| output.lines().map(str::trim).find(|l| l.starts_with("Could not attach")))
            .or_else(|| output.lines().map(str::trim).filter(|l| !l.is_empty()).last());
        GdbOutcome::NotAttached(reason.map(str::to_string))
    }

    /// `$3 = (void *) 0x55d0` -> `(void *) 0x55d0`: a value gdb printed for a `call`.
    fn history_value(line: &str) -> Option<&str> {
        let (number, value) = line.trim().strip_prefix('$')?.split_once(" = ")?;
        number.bytes().all(|b| b.is_ascii_digit()).then_some(value)
    }

    fn quoted(value: &str) -> Option<&str> {
        let start = value.find('"')? + 1;
        let end = value.rfind('"')?;
        (end > start).then(|| &value[start..end])
    }

    /// Why one rung of the ladder did not get gdb into the client, in words a user can act on.
    fn refusal(label: &str, code: Option<i32>, gdb_said: Option<&str>) -> String {
        match (label, code) {
            ("pkexec gdb", Some(126)) => "the pkexec password prompt was dismissed".to_string(),
            ("pkexec gdb", Some(127)) => {
                "pkexec was refused (no PolicyKit agent is running, or the password was wrong)".to_string()
            }
            _ => match gdb_said {
                Some(said) => format!("{} failed: {}", label, said),
                None => format!("{} failed with no output", label),
            },
        }
    }

    const GDB_LOG_TAIL_LINES: usize = 15;

    fn tail(output: &str) -> String {
        let lines: Vec<&str> = output.lines().filter(|l| !l.trim().is_empty()).collect();
        lines[lines.len().saturating_sub(GDB_LOG_TAIL_LINES)..].join("\n")
    }

    fn find_on_path(program: &str) -> Option<PathBuf> {
        std::env::split_paths(&std::env::var_os("PATH")?)
            .map(|dir| dir.join(program))
            .find(|candidate| candidate.is_file())
    }

    /// Escape a value for embedding in a gdb string literal, so a path holding a
    /// quote or backslash can't corrupt the command.
    fn gdb_quote(value: &str) -> String {
        value.replace('\\', "\\\\").replace('"', "\\\"")
    }

    fn ptrace_scope_allows_plain() -> bool {
        std::fs::read_to_string("/proc/sys/kernel/yama/ptrace_scope")
            .map(|s| s.trim() == "0")
            .unwrap_or(false)
    }

    struct CapturedRun {
        code: Option<i32>,
        output: String,
    }

    /// Run a command to completion with stdout and stderr joined, since gdb splits its account of
    /// one attempt across both. stdin is `/dev/null` so `sudo -n` can never stall waiting for input.
    fn run_capturing(program: &str, args: &[String]) -> anyhow::Result<CapturedRun> {
        use anyhow::Context;
        let out = Command::new(program)
            .args(args)
            .stdin(Stdio::null())
            .output()
            .with_context(|| format!("Failed to spawn {}", program))?;
        let mut output = String::from_utf8_lossy(&out.stdout).into_owned();
        output.push('\n');
        output.push_str(&String::from_utf8_lossy(&out.stderr));
        Ok(CapturedRun { code: out.status.code(), output })
    }

    #[cfg(test)]
    mod tests {
        use super::*;

        #[test]
        fn a_non_null_dlopen_handle_is_a_load() {
            let out = "0x00007f3a in __GI___poll () from /lib/x86_64-linux-gnu/libc.so.6\n\
                       $1 = 0\n$2 = 0\n$3 = (void *) 0x5581f0c2a6b0\n$4 = 0x0\n\
                       [Inferior 1 (process 4242) detached]\n";
            assert_eq!(gdb_outcome(out), GdbOutcome::Loaded);
        }

        #[test]
        fn a_null_handle_carries_the_dlerror_text() {
            let out = "$1 = 0\n$2 = 0\n$3 = (void *) 0x0\n\
                       $4 = 0x7f12a0001230 \"libSDL2-2.0.so.0: cannot open shared object file: No such file or directory\"\n";
            assert_eq!(
                gdb_outcome(out),
                GdbOutcome::LoadFailed(
                    "libSDL2-2.0.so.0: cannot open shared object file: No such file or directory".into()
                )
            );
        }

        #[test]
        fn a_refused_ptrace_is_reported_as_not_attached() {
            let out = "Could not attach to process.  If your uid matches the uid of the target\n\
                       process, check the setting of /proc/sys/kernel/yama/ptrace_scope, or try\n\
                       again as the root user.\n\
                       ptrace: Operation not permitted.\n\
                       No symbol table is loaded.  Use the \"file\" command.\n\
                       You can't do that without a process to debug.\n";
            assert_eq!(
                gdb_outcome(out),
                GdbOutcome::NotAttached(Some("ptrace: Operation not permitted.".into()))
            );
        }

        #[test]
        fn an_attached_process_without_dlopen_is_a_load_failure() {
            let out = "$1 = 0\n$2 = 0\nNo symbol \"dlopen\" in current context.\n";
            assert_eq!(
                gdb_outcome(out),
                GdbOutcome::LoadFailed("No symbol \"dlopen\" in current context.".into())
            );
        }

        #[test]
        fn a_dismissed_pkexec_prompt_is_named() {
            assert_eq!(refusal("pkexec gdb", Some(126), None), "the pkexec password prompt was dismissed");
            assert_eq!(
                refusal("sudo -n gdb", Some(1), Some("sudo: a password is required")),
                "sudo -n gdb failed: sudo: a password is required"
            );
        }
    }
}

#[cfg(windows)]
pub(crate) mod windows {
    use crate::scheduler::{deliver_in_background, ScriptPlan};
    use std::ffi::OsString;
    use std::mem::size_of;
    use std::os::windows::ffi::OsStringExt;
    use std::os::windows::process::CommandExt;
    use std::path::{Path, PathBuf};
    use std::process::{Command, Stdio};
    use std::ptr;
    use std::time::Duration;

    use windows_sys::Win32::Foundation::{
        CloseHandle, FALSE, FILETIME, HANDLE, HMODULE, INVALID_HANDLE_VALUE, MAX_PATH,
    };
    use windows_sys::Win32::System::Diagnostics::ToolHelp::{
        CreateToolhelp32Snapshot, Process32FirstW, Process32NextW, PROCESSENTRY32W,
        TH32CS_SNAPPROCESS,
    };
    use windows_sys::Win32::System::ProcessStatus::{EnumProcessModules, GetModuleFileNameExW};
    use windows_sys::Win32::System::Threading::{
        GetExitCodeProcess, GetProcessTimes, OpenProcess, QueryFullProcessImageNameW,
        PROCESS_ACCESS_RIGHTS, PROCESS_NAME_WIN32, PROCESS_QUERY_INFORMATION,
        PROCESS_QUERY_LIMITED_INFORMATION, PROCESS_VM_READ,
    };

    use crate::game::process::{find_deploy_artifact, missing_artifact_message};

    pub(crate) const ENGINE_DLL_NAME: &str = crate::engine::BOOTSTRAP_NAME;
    const INJECTOR_EXE_NAME: &str = "projectx_engine_injector.exe";
    const TARGET_PROCESS_NAME: &str = "rs2client.exe";
    const DEFAULT_INJECT_DELAY_SECS: u64 = 8;
    const DISCOVERY_POLL_INTERVAL: Duration = Duration::from_millis(250);
    const DISCOVERY_TIMEOUT: Duration = Duration::from_secs(300);
    const MODULE_SCAN_CAPACITY: usize = 1024;
    const MAX_ANCESTOR_DEPTH: usize = 8;
    const RELAUNCH_POLL_INTERVAL: Duration = Duration::from_secs(1);
    const RELAUNCH_GRACE: Duration = Duration::from_secs(30);
    /// Keeps the console-subsystem injector from flashing a window over the game.
    const CREATE_NO_WINDOW: u32 = 0x0800_0000;

    /// Resolved injection inputs: the absolute bootstrap DLL and the injector that
    /// loads it. Unlike Linux there is no `PROJECTX_HOME_DIR` to plant — the
    /// bootstrap derives its home from its own loaded module path — and the JDK is
    /// handed over through [`JAVA_HOME_HINT`] rather than an environment variable.
    struct InjectEnv {
        engine_dll: PathBuf,
        injector: PathBuf,
    }

    /// File beside the bootstrap that names the JDK it should start its JVM from.
    ///
    /// Windows offers no counterpart to the gdb `setenv` the Linux injector uses, so a JDK cannot
    /// be planted in a client we attach to rather than spawn. The bootstrap reads this instead.
    const JAVA_HOME_HINT: &str = "java-home.txt";

    fn resolve_inject_env() -> anyhow::Result<InjectEnv> {
        use anyhow::anyhow;

        let engine_dll = locate_engine_dll().ok_or_else(|| {
            anyhow!(
                "{} not found. Build it with `./gradlew :client-plugin-engine:buildNativeBootstrap`.",
                ENGINE_DLL_NAME
            )
        })?;
        let engine_dll = std::fs::canonicalize(&engine_dll).unwrap_or(engine_dll);

        let injector = find_deploy_artifact(INJECTOR_EXE_NAME)
            .ok_or_else(|| anyhow!(missing_artifact_message(INJECTOR_EXE_NAME)))?;

        // Resolved here, where a miss is still reportable. Left to the bootstrap alone, a machine
        // with no usable JDK injects cleanly and then stalls: the DLL is mapped, so the Clients
        // panel calls the client "Injecting" until its grace window expires and then "Error", with
        // the actual reason only ever written to a log in the temp directory.
        let java_home = crate::java::resolve_home().ok_or_else(|| {
            anyhow!(
                "no JDK 25+ install could be found, and the engine needs one to start inside the \
                 client. Searched {}. Install a JDK 25 (or newer) or set JAVA_HOME to its home \
                 directory.",
                crate::java::searched_locations()
            )
        })?;
        write_java_home_hint(&engine_dll, &java_home);

        Ok(InjectEnv {
            engine_dll,
            injector,
        })
    }

    /// Record the resolved JDK next to the bootstrap, for it to read once loaded.
    ///
    /// The launcher's search is the better one — it covers sdkman, asdf, `~/.jdks` and a
    /// shell-exported `JAVA_HOME` that a desktop session never sees, and it version-checks every
    /// hit — so this is how that result reaches the client. Best-effort: the bootstrap still runs
    /// its own scan, so a read-only engine home costs discovery quality, not the injection.
    fn write_java_home_hint(engine_dll: &Path, java_home: &Path) {
        let Some(home) = engine_dll.parent() else {
            return;
        };
        let hint = home.join(JAVA_HOME_HINT);
        match std::fs::write(&hint, format!("{}\n", java_home.display())) {
            Ok(()) => log::debug!("Recorded JDK {} in {}", java_home.display(), hint.display()),
            Err(e) => log::warn!("Could not write {}: {}", hint.display(), e),
        }
    }

    pub fn inject(launcher_pid: u32, plan: Option<ScriptPlan>) {
        let env = match resolve_inject_env() {
            Ok(e) => e,
            Err(e) => {
                log::warn!("Auto-inject skipped: {}", e);
                return;
            }
        };

        // `rs3windows.exe` downloads/verifies before it starts the game, so how
        // long rs2client takes to appear varies by minutes on a cold install. Poll
        // for it rather than assuming it exists after a fixed wait, then give the
        // process the settle time the engine needs to find initialized state.
        let target_pid = match wait_for_target_pid(launcher_pid, true) {
            Some(p) => p,
            None => {
                log::warn!(
                    "Auto-inject: no live, non-injected rs2client process appeared within {}s; skipping.",
                    DISCOVERY_TIMEOUT.as_secs()
                );
                return;
            }
        };

        let settle = inject_delay();
        log::info!(
            "Auto-inject: rs2client pid {} found; letting it initialize for {}s",
            target_pid,
            settle.as_secs()
        );
        std::thread::sleep(settle);

        if is_already_injected(target_pid) {
            log::info!(
                "Auto-inject: {} already mapped in pid {}; skipping.",
                ENGINE_DLL_NAME, target_pid
            );
            if let Some(plan) = plan {
                deliver_in_background(target_pid, plan);
            }
            return;
        }

        if let (Some(exe), Some(home)) = (image_path(target_pid), env.engine_dll.parent()) {
            if let Err(e) = super::revision::guard(Path::new(&exe), home) {
                log::error!("Auto-inject: {}", e);
                return;
            }
        }

        log::info!(
            "Auto-inject: injecting {} into rs2client pid {}",
            env.engine_dll.display(),
            target_pid
        );

        match run_injector(&env, target_pid) {
            Ok(()) => {
                log::info!("Auto-inject: bootstrap loaded into pid {}", target_pid);
                crate::game::control::report_engine_start(target_pid);
                if let Some(plan) = plan {
                    deliver_in_background(target_pid, plan);
                }
                follow_relaunches(target_pid);
            }
            Err(e) => log::warn!("Auto-inject: injection failed (continuing): {}", e),
        }
    }

    pub(crate) fn follow_relaunches_in_background(pid: u32) {
        let spawned = std::thread::Builder::new()
            .name("projectx-follow".to_string())
            .spawn(move || follow_relaunches(pid));
        if let Err(e) = spawned {
            log::warn!("Could not start watching client {} for a restart: {}", pid, e);
        }
    }

    /// Switching renderer makes the client start a fresh copy of itself as its own child and exit, so the engine
    /// follows the client into each new process rather than staying with the one that has gone.
    fn follow_relaunches(mut pid: u32) {
        while let Some(child) = wait_for_relaunch(pid) {
            std::thread::sleep(inject_delay());
            pid = child;
            if !proc_is_rs2client(child) || is_already_injected(child) {
                continue;
            }
            log::info!("Auto-inject: the client restarted itself as pid {}; injecting it", child);
            match inject_pid(child) {
                Ok(()) => crate::game::control::report_engine_start(child),
                Err(e) => {
                    log::warn!("Auto-inject: could not inject the restarted client {}: {}", child, e);
                    return;
                }
            }
        }
    }

    /// The uninjected rs2client that `pid` started, once there is one. None when `pid` has been gone for
    /// [`RELAUNCH_GRACE`] without leaving one behind.
    fn wait_for_relaunch(pid: u32) -> Option<u32> {
        let started = creation_time(pid)?;
        let mut gone_since: Option<std::time::Instant> = None;
        loop {
            let processes = snapshot_processes();
            let child = processes.iter().find(|e| {
                e.parent == pid
                    && e.name.eq_ignore_ascii_case(TARGET_PROCESS_NAME)
                    && creation_time(e.pid).is_some_and(|created| created > started)
                    && !is_already_injected(e.pid)
            });
            if let Some(child) = child {
                return Some(child.pid);
            }
            if processes.iter().any(|e| e.pid == pid) {
                gone_since = None;
            } else if gone_since.get_or_insert_with(std::time::Instant::now).elapsed() >= RELAUNCH_GRACE {
                return None;
            }
            std::thread::sleep(RELAUNCH_POLL_INTERVAL);
        }
    }

    /// First-inject into a SPECIFIC pid. Unlike [`inject`], this does not wait or
    /// scan for a descendant — the caller already chose the exact target. Returns
    /// an error so the UI can report failure (the auto path only logs).
    pub fn inject_pid(pid: u32) -> anyhow::Result<()> {
        use anyhow::bail;

        if !proc_is_rs2client(pid) {
            bail!("pid {} is not a live rs2client process", pid);
        }
        if is_already_injected(pid) {
            // Already mapped — the engine is in-process; the caller should drive
            // reinject/uninject via the control socket, not a second LoadLibrary.
            return Ok(());
        }

        let env = resolve_inject_env()?;

        if let Some(exe) = image_path(pid) {
            // PROJECTX_HOME_DIR is the directory holding the DLL, same as on Linux.
            if let Some(home) = env.engine_dll.parent() {
                super::revision::guard(Path::new(&exe), home)?;
            }
        }

        log::info!(
            "Inject: injecting {} into rs2client pid {}",
            env.engine_dll.display(),
            pid
        );

        run_injector(&env, pid)
    }

    pub(crate) const PATCHER_DLL_NAME: &str = "projectx_patcher.dll";

    /// Load `projectx_patcher.dll` into the `rs2client.exe` that `rs3windows.exe` spawned.
    ///
    /// The launcher injects the patcher into the *launcher* process, and Windows DLL
    /// injection does not follow child processes the way `LD_PRELOAD` does — so without
    /// this the game's own login/JS5 RSA moduli are never replaced and it keeps talking
    /// to Jagex's keys. The PROJECTX_* values the DLL reads are inherited down the spawn
    /// chain, so nothing has to be planted here.
    ///
    /// Runs on its own thread: discovery polls for as long as a cold client download
    /// takes. Unlike the engine there is no settle delay — the moduli are read at login,
    /// and patching a process that has only just started is both safe and necessary.
    pub fn patch_client(launcher_pid: u32) {
        std::thread::Builder::new()
            .name("projectx-patch".to_string())
            .spawn(move || {
                let Some(dll) = find_deploy_artifact(PATCHER_DLL_NAME) else {
                    log::warn!(
                        "{} The client will run with Jagex's RSA keys and cannot reach a custom \
                         server.",
                        missing_artifact_message(PATCHER_DLL_NAME)
                    );
                    return;
                };
                let Some(injector) = find_deploy_artifact(INJECTOR_EXE_NAME) else {
                    log::warn!(
                        "{} The client cannot be patched.",
                        missing_artifact_message(INJECTOR_EXE_NAME)
                    );
                    return;
                };

                let Some(pid) = wait_for_target_pid(launcher_pid, false) else {
                    log::warn!("No rs2client.exe appeared; skipping client patching.");
                    return;
                };
                if has_module_loaded(pid, PATCHER_DLL_NAME) {
                    log::info!("pid {} already has {} mapped.", pid, PATCHER_DLL_NAME);
                    return;
                }

                let env = InjectEnv {
                    engine_dll: std::fs::canonicalize(&dll).unwrap_or(dll),
                    injector,
                };
                match run_injector(&env, pid) {
                    Ok(()) => log::info!("Patched rs2client.exe (pid {}) with {}.", pid, PATCHER_DLL_NAME),
                    Err(e) => log::error!(
                        "Failed to patch rs2client.exe (pid {}): {}. The client will use Jagex's \
                         RSA keys and will not connect to a custom server.",
                        pid,
                        e
                    ),
                }
            })
            .map(|_| ())
            .unwrap_or_else(|e| log::warn!("Failed to spawn client-patch thread: {}", e));
    }

    /// Drive `projectx_engine_injector.exe`, which does the
    /// `VirtualAllocEx` + `WriteProcessMemory` + `CreateRemoteThread(LoadLibraryW)`
    /// dance against a process we already own. No elevation is involved, so unlike
    /// Linux there is no escalation ladder to walk.
    fn run_injector(env: &InjectEnv, pid: u32) -> anyhow::Result<()> {
        use anyhow::{bail, Context};

        let output = Command::new(&env.injector)
            .arg("--pid")
            .arg(pid.to_string())
            .arg("--dll")
            .arg(&env.engine_dll)
            .stdin(Stdio::null())
            .creation_flags(CREATE_NO_WINDOW)
            .output()
            .with_context(|| format!("Failed to spawn {}", env.injector.display()))?;

        if output.status.success() {
            return Ok(());
        }

        let detail = String::from_utf8_lossy(&output.stderr);
        let detail = detail.trim();
        if detail.is_empty() {
            bail!("{} exited with {}", INJECTOR_EXE_NAME, output.status);
        }
        bail!("{} exited with {}: {}", INJECTOR_EXE_NAME, output.status, detail)
    }

    /// How long to let a freshly-appeared rs2client initialize before injecting.
    fn inject_delay() -> Duration {
        let secs = std::env::var("INJECT_DELAY")
            .ok()
            .and_then(|v| v.parse::<u64>().ok())
            .unwrap_or(DEFAULT_INJECT_DELAY_SECS);
        Duration::from_secs(secs)
    }

    /// Poll for an injectable rs2client until [`DISCOVERY_TIMEOUT`] elapses.
    fn wait_for_target_pid(launcher_pid: u32, require_uninjected: bool) -> Option<u32> {
        let deadline = std::time::Instant::now() + DISCOVERY_TIMEOUT;
        loop {
            if let Some(pid) = resolve_target_pid(launcher_pid, require_uninjected) {
                return Some(pid);
            }
            if std::time::Instant::now() >= deadline {
                return None;
            }
            std::thread::sleep(DISCOVERY_POLL_INTERVAL);
        }
    }

    /// Locate `projectxbootstrap.dll`: `%PROJECTX_HOME_DIR%` first, then the
    /// canonical Windows deploy slots it ships in alongside the injector, then the
    /// Gradle output in a source tree (cwd-relative, then walking up from the
    /// launcher exe).
    fn locate_engine_dll() -> Option<PathBuf> {
        crate::engine::find_bootstrap().or_else(|| find_deploy_artifact(ENGINE_DLL_NAME))
    }

    /// Find the rs2client pid to inject into: the newest `rs2client.exe` that is
    /// not already injected, preferring one descended from `launcher_pid` (the
    /// rs3windows.exe we spawned).
    /// `require_uninjected` excludes clients that already carry the engine bootstrap. That
    /// is what the engine path wants, but the patcher must not inherit it: whether the engine
    /// happens to be loaded says nothing about whether the RSA keys have been replaced.
    fn resolve_target_pid(launcher_pid: u32, require_uninjected: bool) -> Option<u32> {
        let processes = snapshot_processes();
        let mut best: Option<(u32, u64)> = None;
        let mut best_descendant: Option<(u32, u64)> = None;

        for entry in processes
            .iter()
            .filter(|e| e.name.eq_ignore_ascii_case(TARGET_PROCESS_NAME))
        {
            if require_uninjected && is_already_injected(entry.pid) {
                continue;
            }

            let start = creation_time(entry.pid).unwrap_or(0);

            if is_descendant_of(&processes, entry.pid, launcher_pid) {
                if best_descendant.map(|(_, s)| start >= s).unwrap_or(true) {
                    best_descendant = Some((entry.pid, start));
                }
            }
            if best.map(|(_, s)| start >= s).unwrap_or(true) {
                best = Some((entry.pid, start));
            }
        }

        best_descendant.or(best).map(|(pid, _)| pid)
    }

    /// How a freshly spawned Jagex launcher got on while bringing up the client.
    #[derive(Debug, PartialEq, Eq)]
    pub(crate) enum LauncherStart {
        /// An `rs2client` descended from it is running.
        ClientStarted,
        /// It died on an exception before starting the client, with this NTSTATUS.
        Crashed(u32),
        /// It exited normally, or was still busy when the watch timed out.
        Unknown,
    }

    /// Watches `launcher_pid` until it starts an `rs2client`, exits, or `timeout`
    /// passes.
    ///
    /// `rs3windows.exe` downloads the client itself before starting it, and that
    /// download sometimes dies with "Download: integer divide by zero" and an
    /// access violation (seen with launcher version 224 fetching the Vulkan build),
    /// while a second attempt succeeds. This tells the caller when that happened so
    /// it can try again.
    pub(crate) fn watch_launcher_start(launcher_pid: u32, timeout: Duration) -> LauncherStart {
        const STILL_ACTIVE: u32 = 259;
        const EXCEPTION_SEVERITY: u32 = 0xC000_0000;

        let Some(process) = open_process(launcher_pid, PROCESS_QUERY_LIMITED_INFORMATION) else {
            return LauncherStart::Unknown;
        };
        let deadline = std::time::Instant::now() + timeout;
        while std::time::Instant::now() < deadline {
            let processes = snapshot_processes();
            let started = processes.iter().any(|e| {
                e.name.eq_ignore_ascii_case(TARGET_PROCESS_NAME)
                    && is_descendant_of(&processes, e.pid, launcher_pid)
            });
            if started {
                return LauncherStart::ClientStarted;
            }

            let mut code: u32 = STILL_ACTIVE;
            let ok = unsafe { GetExitCodeProcess(process.raw(), &mut code) };
            if ok != FALSE && code != STILL_ACTIVE {
                return if code & EXCEPTION_SEVERITY == EXCEPTION_SEVERITY {
                    LauncherStart::Crashed(code)
                } else {
                    LauncherStart::Unknown
                };
            }
            std::thread::sleep(Duration::from_millis(500));
        }
        LauncherStart::Unknown
    }

    /// Every live `rs2client.exe` pid, for the Clients panel's discovery scan.
    pub(crate) fn rs2client_pids() -> Vec<u32> {
        let mut pids: Vec<u32> = snapshot_processes()
            .into_iter()
            .filter(|e| e.name.eq_ignore_ascii_case(TARGET_PROCESS_NAME))
            .map(|e| e.pid)
            .collect();
        pids.sort_unstable();
        pids
    }

    pub(crate) fn proc_is_rs2client(pid: u32) -> bool {
        match image_path(pid) {
            Some(path) => Path::new(&path)
                .file_name()
                .map(|name| name.eq_ignore_ascii_case(TARGET_PROCESS_NAME))
                .unwrap_or(false),
            None => false,
        }
    }

    pub(crate) fn is_already_injected(pid: u32) -> bool {
        has_module_loaded(pid, ENGINE_DLL_NAME)
    }

    /// Whether `pid` has a module with this file name mapped. Used both for the engine
    /// bootstrap and for the patcher DLL, which are loaded by the same mechanism.
    fn has_module_loaded(pid: u32, dll_name: &str) -> bool {
        let process = match open_process(pid, PROCESS_QUERY_INFORMATION | PROCESS_VM_READ) {
            Some(p) => p,
            None => return false,
        };

        let mut modules: [HMODULE; MODULE_SCAN_CAPACITY] = [ptr::null_mut(); MODULE_SCAN_CAPACITY];
        let mut needed: u32 = 0;
        let ok = unsafe {
            EnumProcessModules(
                process.raw(),
                modules.as_mut_ptr(),
                size_of::<[HMODULE; MODULE_SCAN_CAPACITY]>() as u32,
                &mut needed,
            )
        };
        if ok == FALSE {
            return false;
        }

        let count = (needed as usize / size_of::<HMODULE>()).min(modules.len());
        modules[..count].iter().any(|&module| {
            module_file_name(process.raw(), module)
                .map(|name| name.eq_ignore_ascii_case(dll_name))
                .unwrap_or(false)
        })
    }

    struct ProcessEntry {
        pid: u32,
        parent: u32,
        name: String,
    }

    fn snapshot_processes() -> Vec<ProcessEntry> {
        let snapshot = unsafe { CreateToolhelp32Snapshot(TH32CS_SNAPPROCESS, 0) };
        if snapshot == INVALID_HANDLE_VALUE {
            log::debug!(
                "process snapshot failed: {}",
                std::io::Error::last_os_error()
            );
            return Vec::new();
        }

        let mut entries = Vec::new();
        let mut entry: PROCESSENTRY32W = unsafe { std::mem::zeroed() };
        entry.dwSize = size_of::<PROCESSENTRY32W>() as u32;

        let mut ok = unsafe { Process32FirstW(snapshot, &mut entry) };
        while ok != FALSE {
            entries.push(ProcessEntry {
                pid: entry.th32ProcessID,
                parent: entry.th32ParentProcessID,
                name: wide_to_string(&entry.szExeFile),
            });
            ok = unsafe { Process32NextW(snapshot, &mut entry) };
        }
        unsafe { CloseHandle(snapshot) };

        entries
    }

    /// Walk the parent chain of `pid` up to a small depth, returning true if
    /// `ancestor` is reached. Cheap guard against picking an unrelated rs2client.
    fn is_descendant_of(processes: &[ProcessEntry], pid: u32, ancestor: u32) -> bool {
        let mut current = pid;
        for _ in 0..MAX_ANCESTOR_DEPTH {
            if current == ancestor {
                return true;
            }
            match processes
                .iter()
                .find(|e| e.pid == current)
                .map(|e| e.parent)
            {
                Some(0) | None => return false,
                Some(parent) => current = parent,
            }
        }
        false
    }

    /// Process creation time as a FILETIME tick count, the ordering key for
    /// "newest rs2client".
    fn creation_time(pid: u32) -> Option<u64> {
        let process = open_process(pid, PROCESS_QUERY_LIMITED_INFORMATION)?;

        let mut created: FILETIME = unsafe { std::mem::zeroed() };
        let mut exited: FILETIME = unsafe { std::mem::zeroed() };
        let mut kernel: FILETIME = unsafe { std::mem::zeroed() };
        let mut user: FILETIME = unsafe { std::mem::zeroed() };
        let ok = unsafe {
            GetProcessTimes(
                process.raw(),
                &mut created,
                &mut exited,
                &mut kernel,
                &mut user,
            )
        };
        if ok == FALSE {
            return None;
        }

        Some((created.dwHighDateTime as u64) << 32 | created.dwLowDateTime as u64)
    }

    fn image_path(pid: u32) -> Option<OsString> {
        let process = open_process(pid, PROCESS_QUERY_LIMITED_INFORMATION)?;

        let mut buf = [0u16; MAX_PATH as usize];
        let mut len = buf.len() as u32;
        let ok = unsafe {
            QueryFullProcessImageNameW(process.raw(), PROCESS_NAME_WIN32, buf.as_mut_ptr(), &mut len)
        };
        if ok == FALSE {
            return None;
        }

        Some(OsString::from_wide(&buf[..len as usize]))
    }

    fn module_file_name(process: HANDLE, module: HMODULE) -> Option<String> {
        let mut buf = [0u16; MAX_PATH as usize];
        let len =
            unsafe { GetModuleFileNameExW(process, module, buf.as_mut_ptr(), buf.len() as u32) };
        if len == 0 {
            return None;
        }

        PathBuf::from(OsString::from_wide(&buf[..len as usize]))
            .file_name()
            .map(|name| name.to_string_lossy().into_owned())
    }

    struct ProcessHandle(HANDLE);

    impl ProcessHandle {
        fn raw(&self) -> HANDLE {
            self.0
        }
    }

    impl Drop for ProcessHandle {
        fn drop(&mut self) {
            unsafe { CloseHandle(self.0) };
        }
    }

    /// A process we cannot open (permissions, or it just exited) is reported as
    /// absent; the caller degrades to "not injected" rather than failing.
    fn open_process(pid: u32, access: PROCESS_ACCESS_RIGHTS) -> Option<ProcessHandle> {
        let handle = unsafe { OpenProcess(access, FALSE, pid) };
        if handle.is_null() {
            None
        } else {
            Some(ProcessHandle(handle))
        }
    }

    fn wide_to_string(buf: &[u16]) -> String {
        let len = buf.iter().position(|&c| c == 0).unwrap_or(buf.len());
        String::from_utf16_lossy(&buf[..len])
    }
}
