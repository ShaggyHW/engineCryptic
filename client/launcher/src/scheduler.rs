//! Script plans: which scripts a client runs, for how long each, and in what order. Each character has its own, kept
//! in the launcher's config; the engine in each client runs its plan itself (`PLAN` on the control socket), so a plan
//! carries on if the launcher is closed.

use std::thread;
use std::time::{Duration, Instant};

use base64::Engine as _;
use serde::{Deserialize, Serialize};
use serde_json::{Map, Value};

/// One script in a plan, run for a random while between `min_minutes` and `max_minutes`, with `settings` (the script's
/// setting keys to values) on top of the ones the player saved for it. With a `preset`, that bank preset is loaded at
/// the nearest bank first; with a `daily_limit_minutes`, it runs no longer than that in a day.
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct PlanStep {
    pub script: String,
    pub min_minutes: u32,
    pub max_minutes: u32,
    #[serde(default, skip_serializing_if = "Map::is_empty")]
    pub settings: Map<String, Value>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub preset: Option<u32>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub daily_limit_minutes: Option<u32>,
}

/// A script that breaks into the plan every `every_min_minutes` to `every_max_minutes`; the script it interrupts carries
/// on for the rest of its time afterwards. With `run_first` it also runs as the plan starts.
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct TimedTask {
    #[serde(flatten)]
    pub step: PlanStep,
    pub every_min_minutes: u32,
    pub every_max_minutes: u32,
    #[serde(default)]
    pub run_first: bool,
}

/// Log out for `min_minutes` to `max_minutes` after every `every_min_minutes` to `every_max_minutes` of play.
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct Breaks {
    pub every_min_minutes: u32,
    pub every_max_minutes: u32,
    pub min_minutes: u32,
    pub max_minutes: u32,
}

/// Play only between `start` and `end` ("HH:MM", the PC's local time); an end before the start runs past midnight.
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct PlayHours {
    pub start: String,
    pub end: String,
}

fn default_true() -> bool {
    true
}

fn default_failure_limit() -> u32 {
    3
}

/// After `limit` failures of a script in a row (0 for never), leave it out for the day, or with `stop` end the plan and
/// log out. `notify` sends each failure through the player's notification settings.
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct FailurePolicy {
    #[serde(default = "default_true")]
    pub notify: bool,
    #[serde(default = "default_failure_limit")]
    pub limit: u32,
    #[serde(default)]
    pub stop: bool,
}

impl Default for FailurePolicy {
    fn default() -> Self {
        FailurePolicy { notify: true, limit: default_failure_limit(), stop: false }
    }
}

fn default_pause_min() -> u32 {
    15
}

fn default_pause_max() -> u32 {
    90
}

/// Scripts run in turn, with a short random pause between them; a plan that repeats starts over after its last. Timed
/// scripts break in on their own schedule, breaks log the account out now and then, and play hours keep it to part of
/// the day.
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct ScriptPlan {
    pub name: String,
    #[serde(default)]
    pub steps: Vec<PlanStep>,
    #[serde(default)]
    pub repeat: bool,
    #[serde(default = "default_pause_min")]
    pub pause_min_seconds: u32,
    #[serde(default = "default_pause_max")]
    pub pause_max_seconds: u32,
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    pub timed: Vec<TimedTask>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub breaks: Option<Breaks>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub play_hours: Option<PlayHours>,
    #[serde(default)]
    pub on_failure: FailurePolicy,
}

/// Where a client's plan has got to, from `PLAN STATUS`.
#[derive(Debug, Clone, Serialize)]
pub struct PlanState {
    pub name: String,
    pub detail: String,
    pub problem: Option<String>,
}

/// How long a freshly injected engine may take to load before the plan is given up on.
const ENGINE_WAIT: Duration = Duration::from_secs(300);
const POLL: Duration = Duration::from_secs(3);

/// Hands `plan` to the engine in `pid`, waiting for it to finish loading first. Blocks; run it off the UI thread.
pub fn deliver(pid: u32, plan: &ScriptPlan) -> anyhow::Result<String> {
    let json = serde_json::to_string(plan)?;
    let command = format!("PLAN SET {}", base64::engine::general_purpose::STANDARD.encode(json));
    let deadline = Instant::now() + ENGINE_WAIT;
    loop {
        let active = crate::game::control::send_command(pid, "STATUS")
            .map(|reply| reply.starts_with("OK active"))
            .unwrap_or(false);
        if active {
            let reply = crate::game::control::send_command(pid, &command)?;
            if let Some(ok) = reply.strip_prefix("OK ") {
                return Ok(ok.to_string());
            }
            if !reply.contains("engine not loaded") {
                anyhow::bail!("{}", reply.trim_start_matches("ERR ").trim());
            }
        }
        if Instant::now() >= deadline {
            anyhow::bail!("the engine did not load within {} minutes", ENGINE_WAIT.as_secs() / 60);
        }
        thread::sleep(POLL);
    }
}

/// [`deliver`] on its own thread, for a client that is still coming up.
pub fn deliver_in_background(pid: u32, plan: ScriptPlan) {
    let spawned = thread::Builder::new().name("projectx-plan".to_string()).spawn(move || match deliver(pid, &plan) {
        Ok(reply) => log::info!("Script plan '{}' handed to client {}: {}", plan.name, pid, reply),
        Err(e) => log::warn!("Script plan '{}' could not be handed to client {}: {}", plan.name, pid, e),
    });
    if let Err(e) = spawned {
        log::warn!("Could not start the script plan thread: {}", e);
    }
}

/// A script's settings as the engine in `pid` describes them (`CONFIG`): its name there and a list of settings, each
/// with a key, name, kind, value and, for a choice, its choices.
pub fn script_settings(pid: u32, script: &str) -> anyhow::Result<(String, Value)> {
    let reply = crate::game::control::send_command(pid, &format!("CONFIG {}", script))?;
    let body = match reply.trim().strip_prefix("OK ") {
        Some(body) => body,
        None => anyhow::bail!("{}", reply.trim_start_matches("ERR ").trim()),
    };
    let (name, encoded) = body.split_once('|').ok_or_else(|| anyhow::anyhow!("the engine sent no settings"))?;
    let json = base64::engine::general_purpose::STANDARD.decode(encoded)?;
    Ok((name.to_string(), serde_json::from_slice(&json)?))
}

/// Ends the plan in `pid` and the script it is running.
pub fn stop(pid: u32) -> anyhow::Result<String> {
    let reply = crate::game::control::send_command(pid, "PLAN STOP")?;
    match reply.strip_prefix("OK ") {
        Some(ok) => Ok(ok.to_string()),
        None => anyhow::bail!("{}", reply),
    }
}

/// Logs the client in `pid` out to the lobby, or back into the game; refused while a plan runs, which does its own.
pub fn session(pid: u32, log_in: bool) -> anyhow::Result<String> {
    let command = if log_in { "SESSION LOGIN" } else { "SESSION LOGOUT" };
    let reply = crate::game::control::send_command(pid, command)?;
    let body = match reply.trim().strip_prefix("OK ") {
        Some(body) => body,
        None => anyhow::bail!("{}", reply.trim_start_matches("ERR ").trim()),
    };
    match body.strip_prefix("busy") {
        Some(why) if why.trim_start_matches(':').trim().is_empty() => anyhow::bail!("it is already logging in or out"),
        Some(why) => anyhow::bail!("{}", why.trim_start_matches(':').trim()),
        None => Ok(body.to_string()),
    }
}

/// Where a client is, from `SESSION STATUS`: `in game`, `lobby` or `loading`, who last logged in, and how the last
/// log in or out asked of it went.
#[derive(Debug, Clone, Serialize)]
pub struct SessionState {
    pub state: String,
    pub player: Option<String>,
    pub last: Option<String>,
}

/// Where the client in `pid` is, or None when its engine cannot say.
pub fn session_status(pid: u32) -> Option<SessionState> {
    let reply = crate::game::control::send_command(pid, "SESSION STATUS").ok()?;
    parse_session(&reply)
}

fn parse_session(reply: &str) -> Option<SessionState> {
    let body = reply.trim().strip_prefix("OK ")?;
    let mut parts = body.splitn(3, '|');
    let state = parts.next()?.to_string();
    let player = parts.next().map(str::to_string).filter(|p| !p.is_empty());
    let last = parts.next().map(str::to_string).filter(|l| !l.is_empty() && l != "none");
    Some(SessionState { state, player, last })
}

/// The plan `pid` is running, or None when it runs none or cannot say.
pub fn status(pid: u32) -> Option<PlanState> {
    let reply = crate::game::control::send_command(pid, "PLAN STATUS").ok()?;
    parse_status(&reply)
}

fn parse_status(reply: &str) -> Option<PlanState> {
    let body = reply.trim().strip_prefix("OK ")?;
    if body == "none" {
        return None;
    }
    let mut parts = body.splitn(3, '|');
    let name = parts.next()?.to_string();
    let detail = parts.next().unwrap_or("").to_string();
    let problem = parts.next().map(str::to_string).filter(|p| !p.is_empty());
    Some(PlanState { name, detail, problem })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn status_lines_from_the_engine_are_read() {
        assert!(parse_status("OK none").is_none());
        assert!(parse_status("ERR engine not loaded").is_none());
        let state = parse_status("OK Skills|Fishing (1/2), 12 min left|").unwrap();
        assert_eq!(state.name, "Skills");
        assert_eq!(state.detail, "Fishing (1/2), 12 min left");
        assert!(state.problem.is_none());
        let trouble = parse_status("OK Skills|Next: Mining in 40s|Agil would not start").unwrap();
        assert_eq!(trouble.problem.as_deref(), Some("Agil would not start"));
    }

    #[test]
    fn session_lines_from_the_engine_are_read() {
        assert!(parse_session("ERR unknown command").is_none());
        let fresh = parse_session("OK lobby||none").unwrap();
        assert_eq!(fresh.state, "lobby");
        assert!(fresh.player.is_none() && fresh.last.is_none());
        let playing = parse_session("OK in game|PixieLott|logged in").unwrap();
        assert_eq!(playing.player.as_deref(), Some("PixieLott"));
        assert_eq!(playing.last.as_deref(), Some("logged in"));
    }

    #[test]
    fn a_plan_written_by_the_launcher_has_the_shape_the_engine_reads() {
        let plan = ScriptPlan {
            name: "Skills".into(),
            steps: vec![PlanStep {
                script: "Fishing".into(),
                min_minutes: 30,
                max_minutes: 60,
                settings: Map::from_iter([("bank".to_string(), Value::Bool(true))]),
                preset: Some(4),
                daily_limit_minutes: None,
            }],
            repeat: true,
            pause_min_seconds: 15,
            pause_max_seconds: 90,
            timed: vec![TimedTask {
                step: PlanStep {
                    script: "Farming".into(),
                    min_minutes: 10,
                    max_minutes: 15,
                    settings: Map::new(),
                    preset: Some(2),
                    daily_limit_minutes: Some(120),
                },
                every_min_minutes: 240,
                every_max_minutes: 250,
                run_first: true,
            }],
            breaks: Some(Breaks { every_min_minutes: 60, every_max_minutes: 90, min_minutes: 5, max_minutes: 15 }),
            play_hours: Some(PlayHours { start: "09:00".into(), end: "23:30".into() }),
            on_failure: FailurePolicy { notify: true, limit: 2, stop: true },
        };
        let json: serde_json::Value = serde_json::from_str(&serde_json::to_string(&plan).unwrap()).unwrap();
        assert_eq!(json["steps"][0]["min_minutes"], 30);
        assert_eq!(json["pause_max_seconds"], 90);
        assert_eq!(json["repeat"], true);
        assert_eq!(json["steps"][0]["settings"]["bank"], true);
        assert_eq!(json["steps"][0]["preset"], 4);
        assert!(json["steps"][0].get("daily_limit_minutes").is_none());
        assert_eq!(json["timed"][0]["script"], "Farming");
        assert_eq!(json["timed"][0]["every_min_minutes"], 240);
        assert_eq!(json["timed"][0]["run_first"], true);
        assert_eq!(json["timed"][0]["daily_limit_minutes"], 120);
        assert_eq!(json["breaks"]["max_minutes"], 15);
        assert_eq!(json["play_hours"]["end"], "23:30");
        assert_eq!(json["on_failure"]["limit"], 2);
        assert_eq!(json["on_failure"]["stop"], true);
        let round: ScriptPlan = serde_json::from_value(json).unwrap();
        assert_eq!(round.timed[0].step.preset, Some(2));
        let old: ScriptPlan = serde_json::from_str(r#"{"name":"x","steps":[]}"#).unwrap();
        assert_eq!(old.pause_min_seconds, 15);
        assert!(old.timed.is_empty() && old.breaks.is_none() && old.play_hours.is_none());
        assert_eq!(old.on_failure.limit, 3);
        assert!(old.on_failure.notify);
    }
}
