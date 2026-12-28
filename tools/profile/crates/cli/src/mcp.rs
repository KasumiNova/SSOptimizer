use serde_json::{Value, json};
use sso_profile_core::model::{Recording, ThreadId, ThreadRole};
use sso_profile_core::query::{
    ErrorEnvelope, QUERY_SCHEMA_VERSION, WindowDto, execute_analyze_waits, execute_attribution,
    execute_call_tree, execute_compare, execute_find_slow_frames, execute_hotspots,
    execute_memory_stats, execute_render_stats, execute_stages, execute_summary,
    execute_system_stats, execute_timeline, execute_worker_stats, parse_sample_source,
    recording_capabilities,
};
use sso_profile_core::stats::{
    HotspotMetric, SymbolDisplayMode, SymbolResolver, TargetSymbolFilter, TimeWindow,
    threads_by_role,
};
use sso_profile_jfr::{DecodeBudget, DecodeError, decode_reader};
use sso_profile_starsector::{StarsectorResolver, TinyMapping, inspect_frame};
use std::collections::{BTreeMap, HashMap, HashSet};
use std::fs::File;
use std::io::{BufRead, BufReader, Write};
use std::path::PathBuf;

const MCP_PROTOCOL_VERSION: &str = "2025-11-25";

struct OpenSession {
    recording_id: String,
    alias: String,
    revision: String,
    recording: Recording,
    resolver: StarsectorResolver,
}

impl OpenSession {
    fn description(&self) -> Value {
        let mods = &self.recording.mod_index;
        json!({
            "schemaVersion": QUERY_SCHEMA_VERSION,
            "recordingId": self.recording_id,
            "alias": self.alias,
            "revision": self.revision,
            "state": "ready",
            "capabilities": recording_capabilities(&self.recording),
            "hasMapping": self.resolver.has_mapping(),
            "hasModIndex": !mods.names.is_empty(),
            "modSourceCount": mods.names.len(),
            "matchedClassCount": mods.matched_class_count()
        })
    }
}

pub struct McpServer {
    allowed_inputs: BTreeMap<String, PathBuf>,
    allowed_mappings: BTreeMap<String, PathBuf>,
    mod_indices: BTreeMap<String, PathBuf>,
    sessions: HashMap<String, OpenSession>,
    next_id: u64,
}

impl McpServer {
    pub fn new(
        allowed_inputs: BTreeMap<String, PathBuf>,
        allowed_mappings: BTreeMap<String, PathBuf>,
        mod_indices: BTreeMap<String, PathBuf>,
    ) -> Self {
        Self {
            allowed_inputs,
            allowed_mappings,
            mod_indices,
            sessions: HashMap::new(),
            next_id: 1,
        }
    }

    pub fn run_stdio(&mut self) -> std::io::Result<()> {
        let stdin = std::io::stdin();
        let stdout = std::io::stdout();
        let mut out = stdout.lock();

        for line_res in stdin.lock().lines() {
            let line = line_res?;
            let trimmed = line.trim();
            if trimmed.is_empty() {
                continue;
            }
            let req: Value = match serde_json::from_str(trimmed) {
                Ok(v) => v,
                Err(e) => {
                    let resp = jsonrpc_error(Value::Null, -32700, &format!("Parse error: {e}"));
                    writeln!(out, "{resp}")?;
                    out.flush()?;
                    continue;
                }
            };
            let id = req.get("id").cloned();
            let method = req.get("method").and_then(|v| v.as_str()).unwrap_or("");
            let params = req.get("params").cloned().unwrap_or(Value::Null);

            // JSON-RPC notifications have no id and must not receive a response.
            if id.is_none() {
                continue;
            }
            let req_id = id.unwrap();
            let resp = match method {
                "initialize" => jsonrpc_ok(
                    req_id,
                    json!({
                        "protocolVersion": MCP_PROTOCOL_VERSION,
                        "capabilities": {
                            "tools": { "listChanged": false }
                        },
                        "serverInfo": {
                            "name": "sso-profile",
                            "version": env!("CARGO_PKG_VERSION")
                        }
                    }),
                ),
                "ping" => jsonrpc_ok(req_id, json!({})),
                "tools/list" => jsonrpc_ok(req_id, json!({ "tools": tool_definitions() })),
                "tools/call" => {
                    let name = params.get("name").and_then(|v| v.as_str()).unwrap_or("");
                    let args = params
                        .get("arguments")
                        .cloned()
                        .unwrap_or_else(|| json!({}));
                    match self.dispatch_tool(name, &args) {
                        Ok((summary, structured)) => jsonrpc_ok(
                            req_id,
                            json!({
                                "content": [{ "type": "text", "text": summary }],
                                "structuredContent": structured,
                                "isError": false
                            }),
                        ),
                        Err(err) => jsonrpc_ok(
                            req_id,
                            json!({
                                "content": [{ "type": "text", "text": format!("[{}] {}", err.code, err.message) }],
                                "structuredContent": err,
                                "isError": true
                            }),
                        ),
                    }
                }
                _ => jsonrpc_error(req_id, -32601, &format!("Method not found: {method}")),
            };
            writeln!(out, "{resp}")?;
            out.flush()?;
        }
        Ok(())
    }

    pub fn dispatch_tool(&mut self, name: &str, args: &Value) -> Result<(String, Value), ErrorEnvelope> {
        match name {
            "get_context" => {
                let available_inputs: Vec<&String> = self.allowed_inputs.keys().collect();
                let available_mappings: Vec<&String> = self.allowed_mappings.keys().collect();
                let mut recs: Vec<Value> = self
                    .sessions
                    .values()
                    .map(OpenSession::description)
                    .collect();
                recs.sort_by(|a, b| a["recordingId"].as_str().cmp(&b["recordingId"].as_str()));
                let payload = json!({
                    "schemaVersion": QUERY_SCHEMA_VERSION,
                    "mode": "stdio",
                    "availableInputs": available_inputs,
                    "availableMappings": available_mappings,
                    "inputsWithModIndex": self.mod_indices.keys().collect::<Vec<_>>(),
                    "recordings": recs,
                    "canNavigate": false,
                    "selection": null
                });
                Ok((
                    format!(
                        "stdio context: {} configured inputs, {} open recordings",
                        self.allowed_inputs.len(),
                        self.sessions.len()
                    ),
                    payload,
                ))
            }
            "open_recording" => {
                if args.as_object().is_some_and(|fields| {
                    fields.keys().any(|k| !matches!(k.as_str(), "alias" | "mappingAlias"))
                }) {
                    return Err(ErrorEnvelope::new(
                        "INVALID_ARGUMENT",
                        "open_recording only accepts alias and mappingAlias",
                        false,
                    ));
                }
                let alias = args
                    .get("alias")
                    .and_then(|v| v.as_str())
                    .ok_or_else(|| ErrorEnvelope::new("INVALID_ARGUMENT", "missing 'alias'", false))?;
                let path = self.allowed_inputs.get(alias).ok_or_else(|| {
                    ErrorEnvelope::new(
                        "PERMISSION_DENIED",
                        format!("input alias '{alias}' is not configured"),
                        false,
                    )
                })?;
                let meta = std::fs::metadata(path).map_err(|_| {
                    ErrorEnvelope::new("CORRUPT_INPUT", format!("cannot access alias '{alias}'"), false)
                })?;
                if !meta.is_file() {
                    return Err(ErrorEnvelope::new(
                        "PERMISSION_DENIED",
                        format!("input alias '{alias}' is not a regular file"),
                        false,
                    ));
                }

                let mapping = if let Some(map_alias) = args.get("mappingAlias").and_then(|v| v.as_str()) {
                    let map_path = self.allowed_mappings.get(map_alias).ok_or_else(|| {
                        ErrorEnvelope::new(
                            "PERMISSION_DENIED",
                            format!("mapping alias '{map_alias}' is not configured"),
                            false,
                        )
                    })?;
                    let bytes = std::fs::read(map_path).map_err(|_| {
                        ErrorEnvelope::new("CORRUPT_INPUT", format!("failed to read mapping '{map_alias}'"), false)
                    })?;
                    Some(TinyMapping::from_bytes(&bytes).map_err(|e| {
                        ErrorEnvelope::new("CORRUPT_INPUT", format!("invalid mapping: {e}"), false)
                    })?)
                } else {
                    None
                };

                let file = File::open(path).map_err(|_| {
                    ErrorEnvelope::new("CORRUPT_INPUT", format!("failed to open alias '{alias}'"), false)
                })?;
                let mut reader = BufReader::new(file);
                let mut rec = decode_reader(&mut reader, alias, DecodeBudget::default())
                    .map_err(decode_err_to_envelope)?;
                if let Some(index) = self.mod_indices.get(alias) {
                    crate::load_mod_index(&mut rec, index).map_err(|error| {
                        ErrorEnvelope::new(
                            "CORRUPT_INPUT",
                            format!("invalid mod index for '{alias}': {error}"),
                            false,
                        )
                    })?;
                }
                let resolver = StarsectorResolver::for_recording(&rec, mapping);
                let recording_id = format!("r{}", self.next_id);
                self.next_id += 1;
                let session = OpenSession {
                    recording_id: recording_id.clone(),
                    alias: alias.to_owned(),
                    revision: "v1".into(),
                    recording: rec,
                    resolver,
                };
                let payload = session.description();
                self.sessions.insert(recording_id.clone(), session);
                Ok((format!("opened '{alias}' as {recording_id}"), payload))
            }
            "close_recording" => {
                let rid = req_str(args, "recordingId")?;
                if self.sessions.remove(rid).is_none() {
                    return Err(ErrorEnvelope::new(
                        "UNKNOWN_HANDLE",
                        format!("unknown recordingId '{rid}'"),
                        false,
                    ));
                }
                Ok((
                    format!("closed {rid}"),
                    json!({ "schemaVersion": QUERY_SCHEMA_VERSION, "closed": rid }),
                ))
            }
            "get_summary" => {
                let s = self.require_session(args)?;
                let win = parse_opt_window(args)?;
                let resp = execute_summary(&s.recording_id, &s.revision, &s.recording, win);
                Ok((
                    format!(
                        "summary for {}: {} chunks, {} samples",
                        s.alias,
                        resp.chunk_count,
                        s.recording.samples.len()
                    ),
                    serde_json::to_value(resp).unwrap(),
                ))
            }
            "get_hotspots" => {
                let s = self.require_session(args)?;
                let win = parse_opt_window(args)?;
                let event_kind = parse_sample_source(args, &s.recording)?;
                let metric = parse_metric(args)?;
                let mode = parse_display_mode(args)?;
                let tf = parse_thread_filter(&s.recording, args)?;
                let target = parse_target_filter(args)?;
                let (offset, limit) = parse_pagination(&s.revision, args)?;
                let resp = execute_hotspots(
                    &s.recording_id,
                    &s.revision,
                    &s.recording,
                    &s.resolver,
                    mode,
                    win,
                    tf.as_ref(),
                    event_kind,
                    metric,
                    target.as_ref(),
                    offset,
                    limit,
                );
                Ok((
                    format!(
                        "hotspots: {} rows returned (denominator={} {})",
                        resp.rows.len(),
                        resp.denominator,
                        resp.unit
                    ),
                    serde_json::to_value(resp).unwrap(),
                ))
            }
            "get_call_tree" | "get_callers" => {
                let s = self.require_session(args)?;
                let win = parse_opt_window(args)?;
                let event_kind = parse_sample_source(args, &s.recording)?;
                let mode = parse_display_mode(args)?;
                let tf = parse_thread_filter(&s.recording, args)?;
                let root_method = parse_opt_method_id(args)?;
                let depth = parse_opt_usize(args, "depth", 2)?;
                let limit = parse_opt_usize(args, "limit", 20)?;
                let resp = execute_call_tree(
                    &s.recording,
                    &s.resolver,
                    mode,
                    win,
                    tf.as_ref(),
                    event_kind,
                    root_method,
                    name == "get_callers",
                    depth,
                    limit,
                );
                Ok((
                    format!("{name}: {} roots, denom={}", resp.roots.len(), resp.denominator),
                    serde_json::to_value(resp).unwrap(),
                ))
            }
            "get_timeline" => {
                let s = self.require_session(args)?;
                let win = parse_opt_window(args)?;
                let tf = parse_thread_filter(&s.recording, args)?;
                let buckets = parse_opt_usize(args, "buckets", 60)?;
                let resp = execute_timeline(
                    &s.recording,
                    win,
                    buckets,
                    tf.as_ref(),
                    parse_sample_source(args, &s.recording)?,
                );
                Ok((
                    format!("timeline: {} buckets", resp.buckets.len()),
                    serde_json::to_value(resp).unwrap(),
                ))
            }
            "find_slow_frames" => {
                let s = self.require_session(args)?;
                let win = parse_opt_window(args)?;
                let budget_ms = parse_opt_f64(args, "budgetMs", 16.6667)?;
                let worst = match args.get("worstRatio") {
                    None | Some(Value::Null) => None,
                    Some(v) => Some(v.as_f64().filter(|x| x.is_finite()).ok_or_else(|| {
                        ErrorEnvelope::new("INVALID_ARGUMENT", "worstRatio must be a finite number", false)
                    })?),
                };
                let limit = parse_opt_usize(args, "limit", 20)?;
                let resp = execute_find_slow_frames(&s.recording, win, budget_ms, worst, limit);
                Ok((
                    format!("slow frames: {} returned ({:?})", resp.frames.len(), resp.coverage),
                    serde_json::to_value(resp).unwrap(),
                ))
            }
            "inspect_frame" => {
                let s = self.require_session(args)?;
                let frame_id: i64 = match args.get("frameId") {
                    Some(Value::Number(n)) => n.as_i64().ok_or_else(|| {
                        ErrorEnvelope::new("INVALID_ARGUMENT", "frameId must be an integer", false)
                    })?,
                    Some(Value::String(st)) => st.parse::<i64>().map_err(|_| {
                        ErrorEnvelope::new("INVALID_ARGUMENT", format!("invalid frameId '{st}'"), false)
                    })?,
                    _ => {
                        return Err(ErrorEnvelope::new("INVALID_ARGUMENT", "missing 'frameId'", false));
                    }
                };
                let context = parse_opt_usize(args, "context", 2)?;
                let resp = inspect_frame(&s.recording, frame_id, context);
                Ok((
                    format!("inspect_frame #{frame_id}: {:?}", resp.coverage),
                    serde_json::to_value(resp).unwrap(),
                ))
            }
            "analyze_waits" => {
                let s = self.require_session(args)?;
                let win = parse_opt_window(args)?;
                let tf = parse_thread_filter(&s.recording, args)?;
                let resp = execute_analyze_waits(&s.recording, win, tf.as_ref());
                Ok((
                    format!("waits: totalWaitNs={} ({:?})", resp.total_wait_ns, resp.coverage),
                    serde_json::to_value(resp).unwrap(),
                ))
            }
            "get_render_stats" => {
                let s = self.require_session(args)?;
                let win = parse_opt_window(args)?;
                let resp = execute_render_stats(&s.recording, win);
                Ok((
                    format!("render_stats: {} submissions, {} draws", resp.submissions, resp.draws),
                    serde_json::to_value(resp).unwrap(),
                ))
            }
            "get_worker_stats" => {
                let s = self.require_session(args)?;
                let win = parse_opt_window(args)?;
                let resp = execute_worker_stats(&s.recording, win);
                Ok((
                    format!("worker_stats: {} batches, {} tasks", resp.batch_count, resp.total_tasks),
                    serde_json::to_value(resp).unwrap(),
                ))
            }
            "get_stages" => {
                let s = self.require_session(args)?;
                let win = parse_opt_window(args)?;
                let resp = execute_stages(&s.recording, win);
                Ok((
                    format!(
                        "stages: {} stage spans, {} phase boundaries ({:?})",
                        resp.stages.len(),
                        resp.phases.len(),
                        resp.coverage
                    ),
                    serde_json::to_value(resp).unwrap(),
                ))
            }
            "get_memory_stats" => {
                let s = self.require_session(args)?;
                let win = parse_opt_window(args)?;
                let resp = execute_memory_stats(&s.recording, win);
                Ok((
                    format!(
                        "memory_stats: {} samples, peakDirect={} ({:?})",
                        resp.points.len(),
                        resp.max_direct_used_bytes,
                        resp.coverage
                    ),
                    serde_json::to_value(resp).unwrap(),
                ))
            }
            "get_system_stats" => {
                let s = self.require_session(args)?;
                let win = parse_opt_window(args)?;
                let resp = execute_system_stats(&s.recording, win);
                Ok((
                    format!(
                        "system_stats: {} cpu points, {} memory points ({:?})",
                        resp.cpu_points.len(),
                        resp.memory_points.len(),
                        resp.coverage
                    ),
                    serde_json::to_value(resp).unwrap(),
                ))
            }
            "get_attribution" => {
                let s = self.require_session(args)?;
                let win = parse_opt_window(args)?;
                let event_kind = parse_sample_source(args, &s.recording)?;
                let metric = parse_metric(args)?;
                let mode = parse_display_mode(args)?;
                let tf = parse_thread_filter(&s.recording, args)?;
                let resp = execute_attribution(
                    &s.recording,
                    &s.resolver,
                    mode,
                    win,
                    tf.as_ref(),
                    event_kind,
                    metric,
                );
                Ok((
                    format!(
                        "attribution: {} subsystems, {} mod buckets (denom={})",
                        resp.subsystems.len(),
                        resp.mods.len(),
                        resp.denominator
                    ),
                    serde_json::to_value(resp).unwrap(),
                ))
            }
            "compare_profiles" => {
                let before_id = req_str(args, "beforeRecordingId")?;
                let after_id = req_str(args, "afterRecordingId")?;
                let before = self.sessions.get(before_id).ok_or_else(|| {
                    ErrorEnvelope::new("UNKNOWN_HANDLE", format!("unknown beforeRecordingId '{before_id}'"), false)
                })?;
                let after = self.sessions.get(after_id).ok_or_else(|| {
                    ErrorEnvelope::new("UNKNOWN_HANDLE", format!("unknown afterRecordingId '{after_id}'"), false)
                })?;
                let event_kind = parse_sample_source(args, &before.recording)?;
                let metric = parse_metric(args)?;
                let mode = parse_display_mode(args)?;
                let group_sub = match args.get("groupBy") {
                    None | Some(Value::Null) => false,
                    Some(Value::String(g)) if g == "method" => false,
                    Some(Value::String(g)) if g == "subsystem" => true,
                    Some(other) => {
                        return Err(ErrorEnvelope::new(
                            "INVALID_ARGUMENT",
                            format!("invalid groupBy {other}, expected 'method' or 'subsystem'"),
                            false,
                        ));
                    }
                };
                let before_win = parse_opt_window_key(args, "beforeWindow")?;
                let after_win = parse_opt_window_key(args, "afterWindow")?;
                let before_tf = parse_thread_filter_keys(
                    &before.recording,
                    args,
                    "beforeThreadRole",
                    "beforeThreadIds",
                )?;
                let after_tf = parse_thread_filter_keys(
                    &after.recording,
                    args,
                    "afterThreadRole",
                    "afterThreadIds",
                )?;
                let limit = parse_opt_usize(args, "limit", 20)?;
                let resp = execute_compare(
                    &before.recording,
                    &after.recording,
                    &before.resolver,
                    &after.resolver,
                    mode,
                    before_win,
                    after_win,
                    before_tf.as_ref(),
                    after_tf.as_ref(),
                    event_kind,
                    metric,
                    group_sub,
                    limit,
                );
                Ok((
                    format!("compare: {:?}, {} diff rows", resp.comparability, resp.rows.len()),
                    serde_json::to_value(resp).unwrap(),
                ))
            }
            "resolve_symbol" => {
                let s = self.require_session(args)?;
                let mid = parse_opt_method_id(args)?.ok_or_else(|| {
                    ErrorEnvelope::new("INVALID_ARGUMENT", "missing 'methodId'", false)
                })?;
                let mode = parse_display_mode(args)?;
                let resolved = s.resolver.resolve(&s.recording, mid, mode);
                Ok((
                    resolved.display.clone(),
                    json!({
                        "schemaVersion": QUERY_SCHEMA_VERSION,
                        "methodId": format!("m{mid}"),
                        "symbol": resolved
                    }),
                ))
            }
            _ => Err(ErrorEnvelope::new(
                "INVALID_ARGUMENT",
                format!("unknown tool '{name}'"),
                false,
            )),
        }
    }

    fn require_session(&self, args: &Value) -> Result<&OpenSession, ErrorEnvelope> {
        let rid = req_str(args, "recordingId")?;
        let s = self.sessions.get(rid).ok_or_else(|| {
            ErrorEnvelope::new("UNKNOWN_HANDLE", format!("unknown recordingId '{rid}'"), false)
        })?;
        if let Some(rev_val) = args.get("revision") {
            if !rev_val.is_null() {
                let rev = rev_val.as_str().ok_or_else(|| {
                    ErrorEnvelope::new("INVALID_ARGUMENT", "revision must be a string", false)
                })?;
                if rev != s.revision {
                    return Err(ErrorEnvelope::new(
                        "STALE_REVISION",
                        format!("expected revision '{}', got '{rev}'", s.revision),
                        true,
                    ));
                }
            }
        }
        Ok(s)
    }
}

pub fn decode_err_to_envelope(e: DecodeError) -> ErrorEnvelope {
    match e {
        DecodeError::ResourceLimit { .. } => ErrorEnvelope::new("RESOURCE_LIMIT", e.to_string(), false),
        _ => ErrorEnvelope::new("CORRUPT_INPUT", e.to_string(), false),
    }
}

fn req_str<'a>(args: &'a Value, key: &str) -> Result<&'a str, ErrorEnvelope> {
    args.get(key)
        .and_then(|v| v.as_str())
        .ok_or_else(|| ErrorEnvelope::new("INVALID_ARGUMENT", format!("missing '{key}'"), false))
}

fn parse_opt_window(args: &Value) -> Result<Option<TimeWindow>, ErrorEnvelope> {
    parse_opt_window_key(args, "window")
}

fn parse_opt_window_key(args: &Value, key: &str) -> Result<Option<TimeWindow>, ErrorEnvelope> {
    let Some(w) = args.get(key) else {
        return Ok(None);
    };
    if w.is_null() {
        return Ok(None);
    }
    let dto: WindowDto = serde_json::from_value(w.clone()).map_err(|e| {
        ErrorEnvelope::new("INVALID_ARGUMENT", format!("invalid {key} object: {e}"), false)
    })?;
    Ok(Some(dto.parse()?))
}

fn parse_metric(args: &Value) -> Result<HotspotMetric, ErrorEnvelope> {
    match args.get("metric").and_then(|v| v.as_str()).unwrap_or("self") {
        "self" => Ok(HotspotMetric::SelfWeight),
        "inclusive" => Ok(HotspotMetric::InclusiveWeight),
        other => Err(ErrorEnvelope::new(
            "INVALID_ARGUMENT",
            format!("invalid metric '{other}', expected 'self' or 'inclusive'"),
            false,
        )),
    }
}

fn parse_display_mode(args: &Value) -> Result<SymbolDisplayMode, ErrorEnvelope> {
    match args.get("symbolMode") {
        None | Some(Value::Null) => Ok(SymbolDisplayMode::Named),
        Some(Value::String(s)) => match s.as_str() {
            "raw" => Ok(SymbolDisplayMode::Raw),
            "named" => Ok(SymbolDisplayMode::Named),
            "both" => Ok(SymbolDisplayMode::Both),
            other => Err(ErrorEnvelope::new(
                "INVALID_ARGUMENT",
                format!("invalid symbolMode '{other}', expected 'raw', 'named', or 'both'"),
                false,
            )),
        },
        Some(_) => Err(ErrorEnvelope::new(
            "INVALID_ARGUMENT",
            "symbolMode must be a string",
            false,
        )),
    }
}

fn parse_opt_usize(args: &Value, key: &str, default: usize) -> Result<usize, ErrorEnvelope> {
    match args.get(key) {
        None | Some(Value::Null) => Ok(default),
        Some(v) => {
            let n = v.as_u64().ok_or_else(|| {
                ErrorEnvelope::new(
                    "INVALID_ARGUMENT",
                    format!("'{key}' must be a non-negative integer"),
                    false,
                )
            })?;
            usize::try_from(n).map_err(|_| {
                ErrorEnvelope::new("INVALID_ARGUMENT", format!("'{key}' exceeds platform range"), false)
            })
        }
    }
}

fn parse_opt_f64(args: &Value, key: &str, default: f64) -> Result<f64, ErrorEnvelope> {
    match args.get(key) {
        None | Some(Value::Null) => Ok(default),
        Some(v) => v.as_f64().filter(|x| x.is_finite()).ok_or_else(|| {
            ErrorEnvelope::new("INVALID_ARGUMENT", format!("'{key}' must be a finite number"), false)
        }),
    }
}

fn parse_thread_filter(rec: &Recording, args: &Value) -> Result<Option<HashSet<ThreadId>>, ErrorEnvelope> {
    parse_thread_filter_keys(rec, args, "threadRole", "threadIds")
}

fn parse_thread_filter_keys(
    rec: &Recording,
    args: &Value,
    role_key: &str,
    ids_key: &str,
) -> Result<Option<HashSet<ThreadId>>, ErrorEnvelope> {
    let mut set = HashSet::new();
    let mut active = false;
    if let Some(role_val) = args.get(role_key) {
        if !role_val.is_null() {
            let role_str = role_val.as_str().ok_or_else(|| {
                ErrorEnvelope::new("INVALID_ARGUMENT", format!("'{role_key}' must be a string"), false)
            })?;
            active = true;
            let role = parse_role(role_str)?;
            set.extend(threads_by_role(rec, role));
        }
    }
    if let Some(ids_val) = args.get(ids_key) {
        if !ids_val.is_null() {
            let arr = ids_val.as_array().ok_or_else(|| {
                ErrorEnvelope::new("INVALID_ARGUMENT", format!("'{ids_key}' must be an array"), false)
            })?;
            if !arr.is_empty() {
                active = true;
                for item in arr {
                    let raw = item.as_str().ok_or_else(|| {
                        ErrorEnvelope::new(
                            "INVALID_ARGUMENT",
                            format!("{ids_key} elements must be strings"),
                            false,
                        )
                    })?;
                    if let Some(rest) = raw.strip_prefix('t') {
                        let tid: ThreadId = rest.parse().map_err(|_| {
                            ErrorEnvelope::new(
                                "INVALID_ARGUMENT",
                                format!("invalid threadId '{raw}'"),
                                false,
                            )
                        })?;
                        set.insert(tid);
                    } else if let Ok(java_tid) = raw.parse::<i64>() {
                        if let Some(tid) = rec.find_thread_by_java_id(java_tid) {
                            set.insert(tid);
                        }
                    } else {
                        return Err(ErrorEnvelope::new(
                            "INVALID_ARGUMENT",
                            format!("invalid threadId '{raw}'"),
                            false,
                        ));
                    }
                }
            }
        }
    }
    Ok(active.then_some(set))
}

fn parse_role(s: &str) -> Result<ThreadRole, ErrorEnvelope> {
    match s {
        "main" => Ok(ThreadRole::Main),
        "render" => Ok(ThreadRole::Render),
        "shared_worker" | "worker" => Ok(ThreadRole::SharedWorker),
        "jvm" => Ok(ThreadRole::Jvm),
        "other" => Ok(ThreadRole::Other),
        _ => Err(ErrorEnvelope::new(
            "INVALID_ARGUMENT",
            format!("unknown threadRole '{s}'"),
            false,
        )),
    }
}

fn parse_target_filter(args: &Value) -> Result<Option<TargetSymbolFilter>, ErrorEnvelope> {
    let Some(v) = args.get("target") else {
        return Ok(None);
    };
    if v.is_null() {
        return Ok(None);
    }
    let f: TargetSymbolFilter = serde_json::from_value(v.clone()).map_err(|e| {
        ErrorEnvelope::new("INVALID_ARGUMENT", format!("invalid target filter: {e}"), false)
    })?;
    Ok(Some(f))
}

fn parse_pagination(expected_rev: &str, args: &Value) -> Result<(usize, usize), ErrorEnvelope> {
    let limit = parse_opt_usize(args, "limit", 20)?;
    if let Some(cursor_val) = args.get("cursor") {
        if !cursor_val.is_null() {
            let cursor = cursor_val.as_str().ok_or_else(|| {
                ErrorEnvelope::new("INVALID_CURSOR", "cursor must be a string", false)
            })?;
            let Some((rev, off_str)) = cursor.split_once(':') else {
                return Err(ErrorEnvelope::new("INVALID_CURSOR", "malformed cursor", false));
            };
            if rev != expected_rev {
                return Err(ErrorEnvelope::new(
                    "STALE_REVISION",
                    "cursor belongs to a different revision",
                    true,
                ));
            }
            let off: usize = off_str
                .parse()
                .map_err(|_| ErrorEnvelope::new("INVALID_CURSOR", "invalid cursor offset", false))?;
            return Ok((off, limit));
        }
    }
    let offset = parse_opt_usize(args, "offset", 0)?;
    Ok((offset, limit))
}

fn parse_opt_method_id(args: &Value) -> Result<Option<u32>, ErrorEnvelope> {
    let Some(v) = args.get("methodId") else {
        return Ok(None);
    };
    if v.is_null() {
        return Ok(None);
    }
    let raw = v
        .as_str()
        .ok_or_else(|| ErrorEnvelope::new("INVALID_ARGUMENT", "methodId must be string", false))?;
    let num = raw.strip_prefix('m').unwrap_or(raw);
    let id: u32 = num
        .parse()
        .map_err(|_| ErrorEnvelope::new("INVALID_ARGUMENT", format!("invalid methodId '{raw}'"), false))?;
    Ok(Some(id))
}

fn jsonrpc_ok(id: Value, result: Value) -> Value {
    json!({ "jsonrpc": "2.0", "id": id, "result": result })
}

fn jsonrpc_error(id: Value, code: i32, message: &str) -> Value {
    json!({ "jsonrpc": "2.0", "id": id, "error": { "code": code, "message": message } })
}

fn tool_definitions() -> Value {
    json!([
        {
            "name": "get_context",
            "description": "Return configured recording aliases, open recording handles, capabilities, and protocol version.",
            "inputSchema": { "type": "object", "properties": {} }
        },
        {
            "name": "open_recording",
            "description": "Open a configured recording alias with its assigned mod index and an optional mapping alias.",
            "inputSchema": {
                "type": "object",
                "required": ["alias"],
                "additionalProperties": false,
                "properties": {
                    "alias": { "type": "string" },
                    "mappingAlias": { "type": "string" }
                }
            }
        },
        {
            "name": "close_recording",
            "description": "Close an open recording handle and free its index memory.",
            "inputSchema": {
                "type": "object",
                "required": ["recordingId"],
                "properties": { "recordingId": { "type": "string" } }
            }
        },
        {
            "name": "get_summary",
            "description": "Return recording metadata, JVM tuning options, thread catalog, capabilities, frame summary, scene peaks, GC pause union, and limitations.",
            "inputSchema": {
                "type": "object",
                "required": ["recordingId"],
                "properties": {
                    "recordingId": { "type": "string" },
                    "revision": { "type": "string" },
                    "window": { "type": "object" }
                }
            }
        },
        {
            "name": "get_hotspots",
            "description": "Rank top methods by self or inclusive sample weight without shrinking the denominator when target filter is set.",
            "inputSchema": {
                "type": "object",
                "required": ["recordingId"],
                "properties": {
                    "recordingId": { "type": "string" },
                    "revision": { "type": "string" },
                    "window": { "type": "object" },
                    "threadIds": { "type": "array", "items": { "type": "string" } },
                    "threadRole": { "type": "string" },
                    "eventType": { "type": "string" },
                    "metric": { "type": "string", "enum": ["self", "inclusive"] },
                    "symbolMode": { "type": "string", "enum": ["raw", "named", "both"] },
                    "target": { "type": "object" },
                    "offset": { "type": "integer" },
                    "limit": { "type": "integer" },
                    "cursor": { "type": "string" }
                }
            }
        },
        {
            "name": "get_call_tree",
            "description": "Build top-down call tree for a recording window and thread filter.",
            "inputSchema": {
                "type": "object",
                "required": ["recordingId"],
                "properties": {
                    "recordingId": { "type": "string" },
                    "revision": { "type": "string" },
                    "window": { "type": "object" },
                    "threadIds": { "type": "array", "items": { "type": "string" } },
                    "threadRole": { "type": "string" },
                    "eventType": { "type": "string" },
                    "symbolMode": { "type": "string", "enum": ["raw", "named", "both"] },
                    "methodId": { "type": "string" },
                    "depth": { "type": "integer" },
                    "limit": { "type": "integer" }
                }
            }
        },
        {
            "name": "get_callers",
            "description": "Build bottom-up caller tree starting from a method.",
            "inputSchema": {
                "type": "object",
                "required": ["recordingId"],
                "properties": {
                    "recordingId": { "type": "string" },
                    "revision": { "type": "string" },
                    "window": { "type": "object" },
                    "threadIds": { "type": "array", "items": { "type": "string" } },
                    "threadRole": { "type": "string" },
                    "eventType": { "type": "string" },
                    "symbolMode": { "type": "string", "enum": ["raw", "named", "both"] },
                    "methodId": { "type": "string" },
                    "depth": { "type": "integer" },
                    "limit": { "type": "integer" }
                }
            }
        },
        {
            "name": "get_timeline",
            "description": "Aggregate sample density, GC pauses, and peak frame times into time buckets.",
            "inputSchema": {
                "type": "object",
                "required": ["recordingId"],
                "properties": {
                    "recordingId": { "type": "string" },
                    "revision": { "type": "string" },
                    "window": { "type": "object" },
                    "threadIds": { "type": "array", "items": { "type": "string" } },
                    "threadRole": { "type": "string" },
                    "eventType": { "type": "string" },
                    "buckets": { "type": "integer" }
                }
            }
        },
        {
            "name": "find_slow_frames",
            "description": "Find slowest complete frames and report FPS, P50/P95/P99, 1%/0.1% Low, and combat simulation speed.",
            "inputSchema": {
                "type": "object",
                "required": ["recordingId"],
                "properties": {
                    "recordingId": { "type": "string" },
                    "revision": { "type": "string" },
                    "window": { "type": "object" },
                    "budgetMs": { "type": "number" },
                    "worstRatio": { "type": "number" },
                    "limit": { "type": "integer" }
                }
            }
        },
        {
            "name": "inspect_frame",
            "description": "Inspect a single frame, its context frames, submissions, cross-frame backpressure waits, and replay slices.",
            "inputSchema": {
                "type": "object",
                "required": ["recordingId", "frameId"],
                "properties": {
                    "recordingId": { "type": "string" },
                    "revision": { "type": "string" },
                    "frameId": { "type": "string" },
                    "context": { "type": "integer" }
                }
            }
        },
        {
            "name": "analyze_waits",
            "description": "Partition waits per thread, then sum thread time and effective durations across all selected members.",
            "inputSchema": {
                "type": "object",
                "required": ["recordingId"],
                "properties": {
                    "recordingId": { "type": "string" },
                    "revision": { "type": "string" },
                    "window": { "type": "object" },
                    "threadIds": { "type": "array", "items": { "type": "string" } },
                    "threadRole": { "type": "string" }
                }
            }
        },
        {
            "name": "get_render_stats",
            "description": "Aggregate Flare2D draws, batches, batch breaks, uploads, wraps, fence waits, and blocking GL sites.",
            "inputSchema": {
                "type": "object",
                "required": ["recordingId"],
                "properties": {
                    "recordingId": { "type": "string" },
                    "revision": { "type": "string" },
                    "window": { "type": "object" }
                }
            }
        },
        {
            "name": "get_worker_stats",
            "description": "Aggregate Stride parallel batch counts, tasks, caller/worker slices, and span durations.",
            "inputSchema": {
                "type": "object",
                "required": ["recordingId"],
                "properties": {
                    "recordingId": { "type": "string" },
                    "revision": { "type": "string" },
                    "window": { "type": "object" }
                }
            }
        },
        {
            "name": "get_stages",
            "description": "Return load/save stage waterfall spans (sso.LoadStage / sso.SaveStage) and scene phase boundaries.",
            "inputSchema": {
                "type": "object",
                "required": ["recordingId"],
                "properties": {
                    "recordingId": { "type": "string" },
                    "revision": { "type": "string" },
                    "window": { "type": "object" }
                }
            }
        },
        {
            "name": "get_memory_stats",
            "description": "Return off-heap DirectBuffer, Flare2D ring buffer, and resident texture memory series.",
            "inputSchema": {
                "type": "object",
                "required": ["recordingId"],
                "properties": {
                    "recordingId": { "type": "string" },
                    "revision": { "type": "string" },
                    "window": { "type": "object" }
                }
            }
        },
        {
            "name": "get_system_stats",
            "description": "Return CPU model metadata and system/process CPU, system/process RAM, and JVM heap usage time series, plus the latest heap and non-heap pool snapshots and recorded post-GC usage in the window.",
            "inputSchema": {
                "type": "object",
                "required": ["recordingId"],
                "properties": {
                    "recordingId": { "type": "string" },
                    "revision": { "type": "string" },
                    "window": { "type": "object" }
                }
            }
        },
        {
            "name": "get_attribution",
            "description": "Aggregate sample weights by semantic subsystem and trusted mod attribution.",
            "inputSchema": {
                "type": "object",
                "required": ["recordingId"],
                "properties": {
                    "recordingId": { "type": "string" },
                    "revision": { "type": "string" },
                    "window": { "type": "object" },
                    "threadIds": { "type": "array", "items": { "type": "string" } },
                    "threadRole": { "type": "string" },
                    "eventType": { "type": "string" },
                    "metric": { "type": "string", "enum": ["self", "inclusive"] },
                    "symbolMode": { "type": "string", "enum": ["raw", "named", "both"] }
                }
            }
        },
        {
            "name": "compare_profiles",
            "description": "Compare two open recordings with environment comparability assessment and percentage-point deltas.",
            "inputSchema": {
                "type": "object",
                "required": ["beforeRecordingId", "afterRecordingId"],
                "properties": {
                    "beforeRecordingId": { "type": "string" },
                    "afterRecordingId": { "type": "string" },
                    "beforeWindow": { "type": "object" },
                    "afterWindow": { "type": "object" },
                    "beforeThreadIds": { "type": "array", "items": { "type": "string" } },
                    "afterThreadIds": { "type": "array", "items": { "type": "string" } },
                    "beforeThreadRole": { "type": "string" },
                    "afterThreadRole": { "type": "string" },
                    "eventType": { "type": "string" },
                    "metric": { "type": "string", "enum": ["self", "inclusive"] },
                    "symbolMode": { "type": "string", "enum": ["raw", "named", "both"] },
                    "groupBy": { "type": "string", "enum": ["method", "subsystem"] },
                    "limit": { "type": "integer" }
                }
            }
        },
        {
            "name": "resolve_symbol",
            "description": "Resolve mapped symbol name, semantic subsystem, and trusted mod attribution for a methodId.",
            "inputSchema": {
                "type": "object",
                "required": ["recordingId", "methodId"],
                "properties": {
                    "recordingId": { "type": "string" },
                    "revision": { "type": "string" },
                    "methodId": { "type": "string" },
                    "symbolMode": { "type": "string", "enum": ["raw", "named", "both"] }
                }
            }
        }
    ])
}
