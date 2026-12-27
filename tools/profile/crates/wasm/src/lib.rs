use serde_json::{Value, json};
use sso_profile_core::model::{Recording, SampleKind, ThreadId, ThreadRole};
use sso_profile_core::query::{
    ErrorEnvelope, QUERY_SCHEMA_VERSION, WindowDto, execute_analyze_waits, execute_attribution,
    execute_call_tree, execute_compare, execute_find_slow_frames, execute_hotspots,
    execute_memory_stats, execute_render_stats, execute_stages, execute_summary, execute_timeline,
    execute_worker_stats, recording_capabilities,
};
use sso_profile_core::stats::{
    HotspotMetric, SymbolDisplayMode, SymbolResolver, TargetSymbolFilter, TimeWindow,
    threads_by_role,
};
use sso_profile_jfr::{DecodeBudget, DecodeError, StreamingJfrDecoder, inspect_chunk_header};
use sso_profile_starsector::{StarsectorResolver, TinyMapping, inspect_frame};
use std::collections::{BTreeMap, HashSet};
use wasm_bindgen::prelude::*;

struct ActiveImport {
    source_label: String,
    decoder: StreamingJfrDecoder,
}

struct OpenRecording {
    recording_id: String,
    alias: String,
    revision_num: u32,
    recording: Recording,
    resolver: StarsectorResolver,
}

impl OpenRecording {
    fn revision(&self) -> String {
        format!("v{}", self.revision_num)
    }
}

/// 供 Web Worker 在浏览器内逐 Chunk 扫描 JFR 文件头的轻量入口。
#[wasm_bindgen]
pub fn inspect_chunk_header_len(header_bytes: &[u8], file_offset: f64) -> Result<f64, JsValue> {
    let offset = if file_offset.is_finite() && file_offset >= 0.0 {
        file_offset as u64
    } else {
        0
    };
    inspect_chunk_header(header_bytes, offset)
        .map(|len| len as f64)
        .map_err(|e| JsValue::from_str(&e.to_string()))
}

/// 浏览器 Web Worker 侧管理的多录制只读工作区。
/// 支持多个录制并发驻留（用于左右对比）、逐 Chunk 流式导入、随时取消以及运行期切换 Tiny v2 映射。
#[wasm_bindgen]
pub struct WasmWorkspace {
    next_import_id: u32,
    next_recording_id: u32,
    imports: BTreeMap<String, ActiveImport>,
    recordings: BTreeMap<String, OpenRecording>,
}

impl Default for WasmWorkspace {
    fn default() -> Self {
        Self::new()
    }
}

#[wasm_bindgen]
impl WasmWorkspace {
    #[wasm_bindgen(constructor)]
    pub fn new() -> Self {
        Self {
            next_import_id: 1,
            next_recording_id: 1,
            imports: BTreeMap::new(),
            recordings: BTreeMap::new(),
        }
    }

    pub fn begin_import(&mut self, source_label: &str, total_file_bytes: f64) -> String {
        let import_id = format!("imp{}", self.next_import_id);
        self.next_import_id = self.next_import_id.saturating_add(1);
        let bytes = if total_file_bytes.is_finite() && total_file_bytes >= 0.0 {
            total_file_bytes as u64
        } else {
            0
        };
        let decoder = StreamingJfrDecoder::new(source_label, bytes, DecodeBudget::default());
        self.imports.insert(
            import_id.clone(),
            ActiveImport {
                source_label: source_label.to_owned(),
                decoder,
            },
        );
        import_id
    }

    pub fn feed_chunk(
        &mut self,
        import_id: &str,
        chunk_bytes: &[u8],
        file_offset: f64,
    ) -> Result<String, JsValue> {
        let offset = if file_offset.is_finite() && file_offset >= 0.0 {
            file_offset as u64
        } else {
            0
        };
        let Some(imp) = self.imports.get_mut(import_id) else {
            return Err(JsValue::from_str("unknown or cancelled importId"));
        };
        match imp.decoder.feed_chunk(chunk_bytes.to_vec(), offset) {
            Ok(meta) => serde_json::to_string(&meta).map_err(|e| JsValue::from_str(&e.to_string())),
            Err(err) => {
                let env = decode_err_to_envelope(err);
                Err(JsValue::from_str(
                    &serde_json::to_string(&env).unwrap_or_else(|_| env.message),
                ))
            }
        }
    }

    pub fn add_trailing_bytes(&mut self, import_id: &str, bytes: f64) {
        if let Some(imp) = self.imports.get_mut(import_id) {
            if bytes.is_finite() && bytes > 0.0 {
                imp.decoder.add_trailing_bytes(bytes as u64);
            }
        }
    }

    pub fn cancel_import(&mut self, import_id: &str) -> bool {
        self.imports.remove(import_id).is_some()
    }

    pub fn finish_import(
        &mut self,
        import_id: &str,
        mapping_bytes: Option<Vec<u8>>,
    ) -> Result<String, JsValue> {
        let Some(imp) = self.imports.remove(import_id) else {
            return Err(JsValue::from_str("unknown or already finalized importId"));
        };
        let mapping = match mapping_bytes {
            Some(bytes) if !bytes.is_empty() => Some(TinyMapping::from_bytes(&bytes).map_err(|e| {
                let env = ErrorEnvelope::new("CORRUPT_INPUT", format!("invalid mapping: {e}"), false);
                JsValue::from_str(&serde_json::to_string(&env).unwrap_or_else(|_| env.message))
            })?),
            _ => None,
        };
        let rec = imp.decoder.finish();
        let resolver = StarsectorResolver::for_recording(&rec, mapping);
        let recording_id = format!("r{}", self.next_recording_id);
        self.next_recording_id = self.next_recording_id.saturating_add(1);
        let revision = "v1".to_owned();
        let caps = recording_capabilities(&rec);
        let summary = execute_summary(&recording_id, &revision, &rec, None);
        let has_mapping = resolver.has_mapping();
        self.recordings.insert(
            recording_id.clone(),
            OpenRecording {
                recording_id: recording_id.clone(),
                alias: imp.source_label.clone(),
                revision_num: 1,
                recording: rec,
                resolver,
            },
        );
        let payload = json!({
            "schemaVersion": QUERY_SCHEMA_VERSION,
            "recordingId": recording_id,
            "alias": imp.source_label,
            "revision": revision,
            "hasMapping": has_mapping,
            "capabilities": caps,
            "summary": summary
        });
        serde_json::to_string(&payload).map_err(|e| JsValue::from_str(&e.to_string()))
    }

    pub fn apply_mapping(
        &mut self,
        recording_id: &str,
        mapping_bytes: Option<Vec<u8>>,
    ) -> Result<String, JsValue> {
        let Some(open) = self.recordings.get_mut(recording_id) else {
            return Err(JsValue::from_str("unknown recordingId"));
        };
        let mapping = match mapping_bytes {
            Some(bytes) if !bytes.is_empty() => Some(TinyMapping::from_bytes(&bytes).map_err(|e| {
                let env = ErrorEnvelope::new("CORRUPT_INPUT", format!("invalid mapping: {e}"), false);
                JsValue::from_str(&serde_json::to_string(&env).unwrap_or_else(|_| env.message))
            })?),
            _ => None,
        };
        open.resolver = StarsectorResolver::for_recording(&open.recording, mapping);
        open.revision_num = open.revision_num.saturating_add(1);
        let rev = open.revision();
        let payload = json!({
            "schemaVersion": QUERY_SCHEMA_VERSION,
            "recordingId": open.recording_id,
            "revision": rev,
            "hasMapping": open.resolver.has_mapping()
        });
        serde_json::to_string(&payload).map_err(|e| JsValue::from_str(&e.to_string()))
    }

    pub fn close_recording(&mut self, recording_id: &str) -> bool {
        self.recordings.remove(recording_id).is_some()
    }

    pub fn list_recordings(&self) -> String {
        let items: Vec<Value> = self
            .recordings
            .values()
            .map(|r| {
                json!({
                    "recordingId": r.recording_id,
                    "alias": r.alias,
                    "revision": r.revision(),
                    "hasMapping": r.resolver.has_mapping(),
                    "capabilities": recording_capabilities(&r.recording)
                })
            })
            .collect();
        serde_json::to_string(&items).unwrap_or_else(|_| "[]".to_owned())
    }

    /// 统一查询入口，输入工具名与 JSON 参数，返回 `{ "ok": true, "result": ... }` 或 `{ "ok": false, "error": ... }`。
    pub fn dispatch_query(&self, tool: &str, args_json: &str) -> String {
        let parsed: Value = match serde_json::from_str(args_json) {
            Ok(v) => v,
            Err(e) => {
                let err = ErrorEnvelope::new("INVALID_ARGUMENT", format!("invalid JSON arguments: {e}"), false);
                return encode_error_response(&err);
            }
        };
        match self.dispatch_inner(tool, &parsed) {
            Ok(val) => match serde_json::to_string(&json!({ "ok": true, "result": val })) {
                Ok(s) => s,
                Err(e) => encode_error_response(&ErrorEnvelope::new(
                    "SERIALIZATION_ERROR",
                    format!("failed to serialize query result: {e}"),
                    false,
                )),
            },
            Err(err) => encode_error_response(&err),
        }
    }
}

fn encode_error_response(err: &ErrorEnvelope) -> String {
    serde_json::to_string(&json!({ "ok": false, "error": err })).unwrap_or_else(|_| {
        "{\"ok\":false,\"error\":{\"schemaVersion\":1,\"code\":\"SERIALIZATION_ERROR\",\"message\":\"serialization failed\",\"retryable\":false}}".to_owned()
    })
}

fn to_json_value<T: serde::Serialize>(val: T) -> Result<Value, ErrorEnvelope> {
    serde_json::to_value(val).map_err(|e| {
        ErrorEnvelope::new(
            "SERIALIZATION_ERROR",
            format!("failed to encode response payload: {e}"),
            false,
        )
    })
}

impl WasmWorkspace {
    pub fn dispatch_inner(&self, tool: &str, args: &Value) -> Result<Value, ErrorEnvelope> {
        match tool {
            "get_summary" => {
                let s = self.require_recording(args)?;
                let win = parse_opt_window_key(args, "window")?;
                let resp = execute_summary(&s.recording_id, &s.revision(), &s.recording, win);
                to_json_value(resp)
            }
            "get_hotspots" => {
                let s = self.require_recording(args)?;
                let win = parse_opt_window_key(args, "window")?;
                let event_kind = parse_sample_kind(args)?;
                let metric = parse_metric(args)?;
                let mode = parse_display_mode(args)?;
                let tf = parse_thread_filter_keys(&s.recording, args, "threadRole", "threadIds")?;
                let target = parse_target_filter(args)?;
                let (offset, limit) = parse_pagination(&s.revision(), args)?;
                let resp = execute_hotspots(
                    &s.recording_id,
                    &s.revision(),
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
                to_json_value(resp)
            }
            "get_call_tree" | "get_callers" => {
                let s = self.require_recording(args)?;
                let win = parse_opt_window_key(args, "window")?;
                let event_kind = parse_sample_kind(args)?;
                let mode = parse_display_mode(args)?;
                let tf = parse_thread_filter_keys(&s.recording, args, "threadRole", "threadIds")?;
                let root_method = parse_opt_method_id(args)?;
                let depth = parse_opt_usize(args, "depth", 4)?;
                let limit = parse_opt_usize(args, "limit", 50)?;
                let resp = execute_call_tree(
                    &s.recording,
                    &s.resolver,
                    mode,
                    win,
                    tf.as_ref(),
                    event_kind,
                    root_method,
                    tool == "get_callers",
                    depth,
                    limit,
                );
                to_json_value(resp)
            }
            "get_timeline" => {
                let s = self.require_recording(args)?;
                let win = parse_opt_window_key(args, "window")?;
                let tf = parse_thread_filter_keys(&s.recording, args, "threadRole", "threadIds")?;
                let buckets = parse_opt_usize(args, "buckets", 120)?;
                let resp = execute_timeline(&s.recording, win, buckets, tf.as_ref());
                to_json_value(resp)
            }
            "find_slow_frames" => {
                let s = self.require_recording(args)?;
                let win = parse_opt_window_key(args, "window")?;
                let budget_ms = parse_opt_f64(args, "budgetMs", 16.6667)?;
                let worst = match args.get("worstRatio") {
                    None | Some(Value::Null) => None,
                    Some(v) => Some(v.as_f64().filter(|x| x.is_finite()).ok_or_else(|| {
                        ErrorEnvelope::new("INVALID_ARGUMENT", "worstRatio must be a finite number", false)
                    })?),
                };
                let limit = parse_opt_usize(args, "limit", 40)?;
                let resp = execute_find_slow_frames(&s.recording, win, budget_ms, worst, limit);
                to_json_value(resp)
            }
            "inspect_frame" => {
                let s = self.require_recording(args)?;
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
                to_json_value(resp)
            }
            "analyze_waits" => {
                let s = self.require_recording(args)?;
                let win = parse_opt_window_key(args, "window")?;
                let tf = parse_thread_filter_keys(&s.recording, args, "threadRole", "threadIds")?;
                let tid = tf.as_ref().and_then(|set| set.iter().copied().min());
                let resp = execute_analyze_waits(&s.recording, win, tid);
                to_json_value(resp)
            }
            "get_render_stats" => {
                let s = self.require_recording(args)?;
                let win = parse_opt_window_key(args, "window")?;
                let resp = execute_render_stats(&s.recording, win);
                to_json_value(resp)
            }
            "get_worker_stats" => {
                let s = self.require_recording(args)?;
                let win = parse_opt_window_key(args, "window")?;
                let resp = execute_worker_stats(&s.recording, win);
                to_json_value(resp)
            }
            "get_stages" => {
                let s = self.require_recording(args)?;
                let win = parse_opt_window_key(args, "window")?;
                let resp = execute_stages(&s.recording, win);
                to_json_value(resp)
            }
            "get_memory_stats" => {
                let s = self.require_recording(args)?;
                let win = parse_opt_window_key(args, "window")?;
                let resp = execute_memory_stats(&s.recording, win);
                to_json_value(resp)
            }
            "get_attribution" => {
                let s = self.require_recording(args)?;
                let win = parse_opt_window_key(args, "window")?;
                let event_kind = parse_sample_kind(args)?;
                let metric = parse_metric(args)?;
                let mode = parse_display_mode(args)?;
                let tf = parse_thread_filter_keys(&s.recording, args, "threadRole", "threadIds")?;
                let resp = execute_attribution(
                    &s.recording,
                    &s.resolver,
                    mode,
                    win,
                    tf.as_ref(),
                    event_kind,
                    metric,
                );
                to_json_value(resp)
            }
            "compare_profiles" => {
                let before_id = req_str(args, "beforeRecordingId")?;
                let after_id = req_str(args, "afterRecordingId")?;
                let before = self.recordings.get(before_id).ok_or_else(|| {
                    ErrorEnvelope::new("UNKNOWN_HANDLE", format!("unknown beforeRecordingId '{before_id}'"), false)
                })?;
                let after = self.recordings.get(after_id).ok_or_else(|| {
                    ErrorEnvelope::new("UNKNOWN_HANDLE", format!("unknown afterRecordingId '{after_id}'"), false)
                })?;
                let event_kind = parse_sample_kind(args)?;
                let metric = parse_metric(args)?;
                let mode = parse_display_mode(args)?;
                let group_sub = match args.get("groupBy") {
                    None | Some(Value::Null) => false,
                    Some(Value::String(g)) if g == "method" => false,
                    Some(Value::String(g)) if g == "subsystem" => true,
                    Some(other) => {
                        return Err(ErrorEnvelope::new(
                            "INVALID_ARGUMENT",
                            format!("invalid groupBy {other}"),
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
                let limit = parse_opt_usize(args, "limit", 50)?;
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
                to_json_value(resp)
            }
            "resolve_symbol" => {
                let s = self.require_recording(args)?;
                let mid = parse_opt_method_id(args)?.ok_or_else(|| {
                    ErrorEnvelope::new("INVALID_ARGUMENT", "missing 'methodId'", false)
                })?;
                let mode = parse_display_mode(args)?;
                let resolved = s.resolver.resolve(&s.recording, mid, mode);
                Ok(json!({
                    "schemaVersion": QUERY_SCHEMA_VERSION,
                    "methodId": format!("m{mid}"),
                    "symbol": resolved
                }))
            }
            _ => Err(ErrorEnvelope::new(
                "INVALID_ARGUMENT",
                format!("unknown tool '{tool}'"),
                false,
            )),
        }
    }

    fn require_recording(&self, args: &Value) -> Result<&OpenRecording, ErrorEnvelope> {
        let rid = req_str(args, "recordingId")?;
        let s = self.recordings.get(rid).ok_or_else(|| {
            ErrorEnvelope::new("UNKNOWN_HANDLE", format!("unknown recordingId '{rid}'"), false)
        })?;
        if let Some(rev_val) = args.get("revision") {
            if !rev_val.is_null() {
                let rev = rev_val.as_str().ok_or_else(|| {
                    ErrorEnvelope::new("INVALID_ARGUMENT", "revision must be a string", false)
                })?;
                if rev != s.revision() {
                    return Err(ErrorEnvelope::new(
                        "STALE_REVISION",
                        format!("expected revision '{}', got '{rev}'", s.revision()),
                        true,
                    ));
                }
            }
        }
        Ok(s)
    }
}

fn decode_err_to_envelope(e: DecodeError) -> ErrorEnvelope {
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

fn parse_sample_kind(args: &Value) -> Result<SampleKind, ErrorEnvelope> {
    let ev = args
        .get("eventType")
        .and_then(|v| v.as_str())
        .unwrap_or("jdk.ExecutionSample");
    SampleKind::from_event_name(ev).ok_or_else(|| {
        ErrorEnvelope::new("INVALID_ARGUMENT", format!("unsupported sample eventType '{ev}'"), false)
    })
}

fn parse_metric(args: &Value) -> Result<HotspotMetric, ErrorEnvelope> {
    match args.get("metric").and_then(|v| v.as_str()).unwrap_or("self") {
        "self" => Ok(HotspotMetric::SelfWeight),
        "inclusive" => Ok(HotspotMetric::InclusiveWeight),
        other => Err(ErrorEnvelope::new(
            "INVALID_ARGUMENT",
            format!("invalid metric '{other}'"),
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
                format!("invalid symbolMode '{other}'"),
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
                ErrorEnvelope::new("INVALID_ARGUMENT", format!("'{key}' must be a non-negative integer"), false)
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
            let role = match role_str {
                "main" => ThreadRole::Main,
                "render" => ThreadRole::Render,
                "shared_worker" | "worker" => ThreadRole::SharedWorker,
                "jvm" => ThreadRole::Jvm,
                "other" => ThreadRole::Other,
                _ => {
                    return Err(ErrorEnvelope::new(
                        "INVALID_ARGUMENT",
                        format!("invalid {role_key} '{role_str}'"),
                        false,
                    ));
                }
            };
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
                        ErrorEnvelope::new("INVALID_ARGUMENT", format!("{ids_key} elements must be strings"), false)
                    })?;
                    if let Some(rest) = raw.strip_prefix('t') {
                        let tid: ThreadId = rest.parse().map_err(|_| {
                            ErrorEnvelope::new("INVALID_ARGUMENT", format!("invalid threadId '{raw}'"), false)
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

fn parse_target_filter(args: &Value) -> Result<Option<TargetSymbolFilter>, ErrorEnvelope> {
    let Some(t) = args.get("target") else {
        return Ok(None);
    };
    if t.is_null() {
        return Ok(None);
    }
    let owner = t
        .get("owner")
        .and_then(|v| v.as_str())
        .ok_or_else(|| ErrorEnvelope::new("INVALID_ARGUMENT", "target.owner required", false))?;
    let name = t
        .get("name")
        .and_then(|v| v.as_str())
        .ok_or_else(|| ErrorEnvelope::new("INVALID_ARGUMENT", "target.name required", false))?;
    let descriptor = t
        .get("descriptor")
        .and_then(|v| v.as_str())
        .unwrap_or("");
    Ok(Some(TargetSymbolFilter {
        owner: owner.to_owned(),
        name: name.to_owned(),
        descriptor: descriptor.to_owned(),
    }))
}

fn parse_opt_method_id(args: &Value) -> Result<Option<u32>, ErrorEnvelope> {
    let Some(v) = args.get("methodId") else {
        return Ok(None);
    };
    if v.is_null() {
        return Ok(None);
    }
    let raw = v.as_str().ok_or_else(|| {
        ErrorEnvelope::new("INVALID_ARGUMENT", "methodId must be a string", false)
    })?;
    let num = raw.strip_prefix('m').unwrap_or(raw);
    let mid: u32 = num.parse().map_err(|_| {
        ErrorEnvelope::new("INVALID_ARGUMENT", format!("invalid methodId '{raw}'"), false)
    })?;
    Ok(Some(mid))
}

fn parse_pagination(revision: &str, args: &Value) -> Result<(usize, usize), ErrorEnvelope> {
    let limit = parse_opt_usize(args, "limit", 50)?;
    if let Some(cur_val) = args.get("cursor") {
        if !cur_val.is_null() {
            let cur = cur_val.as_str().ok_or_else(|| {
                ErrorEnvelope::new("INVALID_CURSOR", "cursor must be a string", false)
            })?;
            let Some((rev, rest)) = cur.split_once(':') else {
                return Err(ErrorEnvelope::new("INVALID_CURSOR", format!("malformed cursor '{cur}'"), false));
            };
            if rev != revision {
                return Err(ErrorEnvelope::new(
                    "STALE_REVISION",
                    format!("cursor revision '{rev}' does not match '{revision}'"),
                    true,
                ));
            }
            let off: usize = rest.parse().map_err(|_| {
                ErrorEnvelope::new("INVALID_CURSOR", format!("invalid offset in cursor '{cur}'"), false)
            })?;
            return Ok((off, limit));
        }
    }
    let offset = parse_opt_usize(args, "offset", 0)?;
    Ok((offset, limit))
}
