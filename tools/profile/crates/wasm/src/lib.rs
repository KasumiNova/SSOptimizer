mod archive;
mod example;
use serde_json::{Value, json};
use sso_profile_core::mod_index::ModClasses;
use sso_profile_core::model::{Recording, ThreadId, ThreadRole};
use sso_profile_core::query::{
    ErrorEnvelope, QUERY_SCHEMA_VERSION, WindowDto, execute_analyze_waits, execute_attribution,
    execute_call_tree, execute_compare, execute_find_slow_frames, execute_hotspots,
    execute_memory_stats, execute_render_stats, execute_stages, execute_summary,
    execute_system_stats, execute_timeline, execute_worker_stats, parse_sample_source,
    recording_capabilities,
};
use sso_profile_core::stats::{
    AttributionFilter, AttributionGroup, CallTreeFilter, HotspotMetric, SymbolDisplayMode,
    SymbolResolver, TargetSymbolFilter, ThreadGrouping, TimeWindow, threads_by_role,
};
use sso_profile_jfr::{DecodeBudget, DecodeError, StreamingJfrDecoder, inspect_chunk_header};
use sso_profile_starsector::{StarsectorResolver, TinyMapping, inspect_frame};
use std::collections::{BTreeMap, HashSet};
use wasm_bindgen::prelude::*;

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

    fn metadata(&self) -> Value {
        let mods = &self.recording.mod_index;
        json!({
            "schemaVersion": QUERY_SCHEMA_VERSION,
            "recordingId": self.recording_id,
            "revision": self.revision(),
            "hasMapping": self.resolver.has_mapping(),
            "hasModIndex": !mods.names.is_empty(),
            "modSourceCount": mods.names.len(),
            "matchedClassCount": mods.matched_class_count()
        })
    }

    fn description(&self) -> Value {
        let mut value = self.metadata();
        value["alias"] = json!(self.alias);
        value["capabilities"] = json!(recording_capabilities(&self.recording));
        value
    }

    fn advance_revision(&mut self) -> String {
        self.revision_num = self.revision_num.saturating_add(1);
        self.metadata().to_string()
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
    imports: BTreeMap<String, StreamingJfrDecoder>,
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
        self.imports.insert(import_id.clone(), decoder);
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
        match imp.feed_chunk(chunk_bytes.to_vec(), offset) {
            Ok(meta) => serde_json::to_string(&meta).map_err(|e| JsValue::from_str(&e.to_string())),
            Err(err) => {
                let env = decode_err_to_envelope(err);
                Err(JsValue::from_str(
                    &serde_json::to_string(&env).unwrap_or(env.message),
                ))
            }
        }
    }

    pub fn add_trailing_bytes(&mut self, import_id: &str, bytes: f64) {
        if let Some(imp) = self.imports.get_mut(import_id) {
            if bytes.is_finite() && bytes > 0.0 {
                imp.add_trailing_bytes(bytes as u64);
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
            Some(bytes) if !bytes.is_empty() => {
                Some(TinyMapping::from_bytes(&bytes).map_err(|e| {
                    let env =
                        ErrorEnvelope::new("CORRUPT_INPUT", format!("invalid mapping: {e}"), false);
                    JsValue::from_str(&serde_json::to_string(&env).unwrap_or(env.message))
                })?)
            }
            _ => None,
        };
        let recording = imp.finish().map_err(|err| {
            let env = decode_err_to_envelope(err);
            JsValue::from_str(&serde_json::to_string(&env).unwrap_or(env.message))
        })?;
        self.open_recording(recording, mapping)
    }

    /// 首次访问的交互样例不携带任何用户文件或私有符号。
    pub fn open_example(&mut self) -> Result<String, JsValue> {
        self.open_recording(example::combat(), None)
    }

    fn open_recording(
        &mut self,
        rec: Recording,
        mapping: Option<TinyMapping>,
    ) -> Result<String, JsValue> {
        let alias = rec.source_label.clone();
        let resolver = StarsectorResolver::for_recording(&rec, mapping);
        let recording_id = format!("r{}", self.next_recording_id);
        self.next_recording_id = self.next_recording_id.saturating_add(1);
        let open = OpenRecording {
            recording_id: recording_id.clone(),
            alias,
            revision_num: 1,
            recording: rec,
            resolver,
        };
        let mut payload = open.description();
        // 整份录制的静态清单仅在打开时传给 UI，不随每次选区查询重复传输。
        payload["modSources"] = json!(open.recording.mod_sources);
        let collectors: std::collections::BTreeSet<_> = open.recording.spans.iter()
            .filter(|span| span.kind == sso_profile_core::model::SpanKind::GcCycle)
            .map(|span| open.recording.strings.get(span.label))
            .filter(|name| !name.is_empty())
            .collect();
        payload["gcNames"] = json!(collectors);
        payload["summary"] = json!(execute_summary(
            &recording_id,
            &open.revision(),
            &open.recording,
            None
        ));
        self.recordings.insert(recording_id, open);
        Ok(payload.to_string())
    }

    /// 没有内嵌类归属的录制可由调用方提供 JSON 清单。空数组清除外部清单。
    pub fn apply_mod_index(&mut self, recording_id: &str, json: &str) -> Result<String, JsValue> {
        let Some(open) = self.recordings.get_mut(recording_id) else {
            return Err(JsValue::from_str("unknown recordingId"));
        };
        let invalid = |message: String| {
            JsValue::from_str(
                &json!(ErrorEnvelope::new("INVALID_ARGUMENT", message, false)).to_string(),
            )
        };
        let entries: Vec<ModClasses> = serde_json::from_str(json)
            .map_err(|error| invalid(format!("invalid mod index: {error}")))?;
        open.recording.apply_mod_index(entries).map_err(invalid)?;
        Ok(open.advance_revision())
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
            Some(bytes) if !bytes.is_empty() => {
                Some(TinyMapping::from_bytes(&bytes).map_err(|e| {
                    let env =
                        ErrorEnvelope::new("CORRUPT_INPUT", format!("invalid mapping: {e}"), false);
                    JsValue::from_str(&serde_json::to_string(&env).unwrap_or(env.message))
                })?)
            }
            _ => None,
        };
        open.resolver = StarsectorResolver::for_recording(&open.recording, mapping);
        Ok(open.advance_revision())
    }

    pub fn close_recording(&mut self, recording_id: &str) -> bool {
        self.recordings.remove(recording_id).is_some()
    }

    pub fn list_recordings(&self) -> String {
        Value::Array(
            self.recordings
                .values()
                .map(OpenRecording::description)
                .collect(),
        )
        .to_string()
    }

    /// 统一查询入口，输入工具名与 JSON 参数，返回 `{ "ok": true, "result": ... }` 或 `{ "ok": false, "error": ... }`。
    pub fn dispatch_query(&self, tool: &str, args_json: &str) -> String {
        let parsed: Value = match serde_json::from_str(args_json) {
            Ok(v) => v,
            Err(e) => {
                let err = ErrorEnvelope::new(
                    "INVALID_ARGUMENT",
                    format!("invalid JSON arguments: {e}"),
                    false,
                );
                return encode_error_response(&err);
            }
        };
        // 直接转移结果，避免 json! 宏再次复制整棵深调用树。
        #[derive(serde::Serialize)]
        struct Success {
            ok: bool,
            result: Value,
        }
        match self.dispatch_inner(tool, &parsed) {
            Ok(result) => match serde_json::to_string(&Success { ok: true, result }) {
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
                let event_kind = parse_sample_source(args, &s.recording)?;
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
                let event_kind = parse_sample_source(args, &s.recording)?;
                let mode = parse_display_mode(args)?;
                let tf = parse_thread_filter_keys(&s.recording, args, "threadRole", "threadIds")?;
                let reverse = tool == "get_callers";
                let filter = parse_tree_filter(args, reverse)?;
                let depth = parse_opt_usize(args, "depth", 48)?;
                // 为宽树的下层保留节点预算，剩余同级方法由 nextOffset 续查。
                let limit = parse_opt_usize(args, "limit", 1024)?;
                let resp = execute_call_tree(
                    &s.recording,
                    &s.resolver,
                    mode,
                    win,
                    tf.as_ref(),
                    event_kind,
                    filter,
                    reverse,
                    depth,
                    limit,
                );
                to_json_value(resp)
            }
            "get_frame_chart" => {
                let s = self.require_recording(args)?;
                let win = parse_opt_window_key(args, "window")?;
                to_json_value(sso_profile_core::frames_chart::frame_chart(
                    &s.recording,
                    win,
                ))
            }
            "get_timeline" => {
                let s = self.require_recording(args)?;
                let win = parse_opt_window_key(args, "window")?;
                let tf = parse_thread_filter_keys(&s.recording, args, "threadRole", "threadIds")?;
                let buckets = parse_opt_usize(args, "buckets", 120)?;
                let resp = execute_timeline(
                    &s.recording,
                    win,
                    buckets,
                    tf.as_ref(),
                    parse_sample_source(args, &s.recording)?,
                );
                to_json_value(resp)
            }
            "find_slow_frames" => {
                let s = self.require_recording(args)?;
                let win = parse_opt_window_key(args, "window")?;
                let budget_ms = parse_opt_f64(args, "budgetMs", 16.6667)?;
                let worst = match args.get("worstRatio") {
                    None | Some(Value::Null) => None,
                    Some(v) => Some(v.as_f64().filter(|x| x.is_finite()).ok_or_else(|| {
                        ErrorEnvelope::new(
                            "INVALID_ARGUMENT",
                            "worstRatio must be a finite number",
                            false,
                        )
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
                        ErrorEnvelope::new(
                            "INVALID_ARGUMENT",
                            format!("invalid frameId '{st}'"),
                            false,
                        )
                    })?,
                    _ => {
                        return Err(ErrorEnvelope::new(
                            "INVALID_ARGUMENT",
                            "missing 'frameId'",
                            false,
                        ));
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
                let resp = execute_analyze_waits(&s.recording, win, tf.as_ref());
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
            "get_system_stats" => {
                let s = self.require_recording(args)?;
                let win = parse_opt_window_key(args, "window")?;
                let resp = execute_system_stats(&s.recording, win);
                to_json_value(resp)
            }
            "get_attribution" => {
                let s = self.require_recording(args)?;
                let win = parse_opt_window_key(args, "window")?;
                let event_kind = parse_sample_source(args, &s.recording)?;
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
                    ErrorEnvelope::new(
                        "UNKNOWN_HANDLE",
                        format!("unknown beforeRecordingId '{before_id}'"),
                        false,
                    )
                })?;
                let after = self.recordings.get(after_id).ok_or_else(|| {
                    ErrorEnvelope::new(
                        "UNKNOWN_HANDLE",
                        format!("unknown afterRecordingId '{after_id}'"),
                        false,
                    )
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
            ErrorEnvelope::new(
                "UNKNOWN_HANDLE",
                format!("unknown recordingId '{rid}'"),
                false,
            )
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
        DecodeError::ResourceLimit { .. } => {
            ErrorEnvelope::new("RESOURCE_LIMIT", e.to_string(), false)
        }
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
        ErrorEnvelope::new(
            "INVALID_ARGUMENT",
            format!("invalid {key} object: {e}"),
            false,
        )
    })?;
    Ok(Some(dto.parse()?))
}

fn parse_metric(args: &Value) -> Result<HotspotMetric, ErrorEnvelope> {
    let metric = match args.get("metric") {
        None | Some(Value::Null) => "self",
        Some(Value::String(s)) => s.as_str(),
        _ => {
            return Err(ErrorEnvelope::new(
                "INVALID_ARGUMENT",
                "metric must be a string",
                false,
            ));
        }
    };
    match metric {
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
                ErrorEnvelope::new(
                    "INVALID_ARGUMENT",
                    format!("'{key}' must be a non-negative integer"),
                    false,
                )
            })?;
            usize::try_from(n).map_err(|_| {
                ErrorEnvelope::new(
                    "INVALID_ARGUMENT",
                    format!("'{key}' exceeds platform range"),
                    false,
                )
            })
        }
    }
}

fn parse_opt_f64(args: &Value, key: &str, default: f64) -> Result<f64, ErrorEnvelope> {
    match args.get(key) {
        None | Some(Value::Null) => Ok(default),
        Some(v) => v.as_f64().filter(|x| x.is_finite()).ok_or_else(|| {
            ErrorEnvelope::new(
                "INVALID_ARGUMENT",
                format!("'{key}' must be a finite number"),
                false,
            )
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
                ErrorEnvelope::new(
                    "INVALID_ARGUMENT",
                    format!("'{role_key}' must be a string"),
                    false,
                )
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
                ErrorEnvelope::new(
                    "INVALID_ARGUMENT",
                    format!("'{ids_key}' must be an array"),
                    false,
                )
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
    let descriptor = t.get("descriptor").and_then(|v| v.as_str()).unwrap_or("");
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
    parse_method_id(v).map(Some)
}

fn parse_method_id(v: &Value) -> Result<u32, ErrorEnvelope> {
    let raw = v.as_str().ok_or_else(|| {
        ErrorEnvelope::new("INVALID_ARGUMENT", "methodId must be a string", false)
    })?;
    raw.strip_prefix('m').unwrap_or(raw).parse().map_err(|_| {
        ErrorEnvelope::new(
            "INVALID_ARGUMENT",
            format!("invalid methodId '{raw}'"),
            false,
        )
    })
}

fn parse_tree_filter(args: &Value, reverse: bool) -> Result<CallTreeFilter, ErrorEnvelope> {
    let invalid = |msg: &str| ErrorEnvelope::new("INVALID_ARGUMENT", msg, false);
    let flag = |field: &str| match args.get(field) {
        None | Some(Value::Null) => Ok(false),
        Some(Value::Bool(value)) => Ok(*value),
        _ => Err(invalid(&format!("{field} must be a boolean"))),
    };
    let mut filter = CallTreeFilter::from(parse_opt_method_id(args)?);
    if let Some(value) = args.get("rootPath").filter(|v| !v.is_null()) {
        let path = value
            .as_array()
            .ok_or_else(|| invalid("rootPath must be an array"))?;
        if !path.is_empty() && !filter.root_path.is_empty() {
            return Err(invalid("choose rootPath or methodId"));
        }
        for item in path {
            filter.root_path.push(parse_method_id(item)?);
        }
    }
    let self_only = flag("selfOnly")?;
    if self_only && (!reverse || filter.root_path.is_empty()) {
        return Err(invalid(
            "selfOnly requires get_callers with methodId or rootPath",
        ));
    }
    filter.exact_path = flag("exactPath")? || self_only;
    filter.offset = Some(parse_opt_usize(args, "offset", 0)?);
    if let Some(value) = args.get("threadGrouping").filter(|v| !v.is_null()) {
        filter.thread_grouping = Some(match value.as_str() {
            Some("pool") => ThreadGrouping::Pool,
            Some("thread") => ThreadGrouping::Thread,
            _ => return Err(invalid("threadGrouping must be pool or thread")),
        });
    }
    if let Some(value) = args.get("branchThreadIds").filter(|v| !v.is_null()) {
        let ids = value
            .as_array()
            .ok_or_else(|| invalid("branchThreadIds must be an array"))?;
        let mut branch = HashSet::new();
        for id in ids {
            let tid = id
                .as_str()
                .and_then(|s| s.strip_prefix('t'))
                .filter(|s| s.bytes().all(|b| b.is_ascii_digit()))
                .and_then(|s| s.parse::<ThreadId>().ok())
                .ok_or_else(|| invalid("branchThreadIds must contain thread handles such as t1"))?;
            branch.insert(tid);
        }
        filter.branch_thread_ids = Some(branch);
    }
    if let Some(group) = args.get("attribution").filter(|v| !v.is_null()) {
        let kind = match req_str(group, "kind")? {
            "subsystems" => AttributionGroup::Subsystems,
            "mods" => AttributionGroup::Mods,
            _ => return Err(invalid("attribution.kind must be subsystems or mods")),
        };
        let key = req_str(group, "key")?.to_owned();
        let metric = parse_metric(group)?;
        filter.attribution = Some(AttributionFilter { kind, key, metric });
    }
    Ok(filter)
}

fn parse_pagination(revision: &str, args: &Value) -> Result<(usize, usize), ErrorEnvelope> {
    let limit = parse_opt_usize(args, "limit", 50)?;
    if let Some(cur_val) = args.get("cursor") {
        if !cur_val.is_null() {
            let cur = cur_val.as_str().ok_or_else(|| {
                ErrorEnvelope::new("INVALID_CURSOR", "cursor must be a string", false)
            })?;
            let Some((rev, rest)) = cur.split_once(':') else {
                return Err(ErrorEnvelope::new(
                    "INVALID_CURSOR",
                    format!("malformed cursor '{cur}'"),
                    false,
                ));
            };
            if rev != revision {
                return Err(ErrorEnvelope::new(
                    "STALE_REVISION",
                    format!("cursor revision '{rev}' does not match '{revision}'"),
                    true,
                ));
            }
            let off: usize = rest.parse().map_err(|_| {
                ErrorEnvelope::new(
                    "INVALID_CURSOR",
                    format!("invalid offset in cursor '{cur}'"),
                    false,
                )
            })?;
            return Ok((off, limit));
        }
    }
    let offset = parse_opt_usize(args, "offset", 0)?;
    Ok((offset, limit))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn exact_class_index_follows_each_recording_across_queries_and_display_mapping() {
        let mut ws = WasmWorkspace::new();
        let before: Value = serde_json::from_str(&ws.open_example().unwrap()).unwrap();
        assert_eq!(before["modSources"][0]["mod_id"], "demo_vanguard");
        // 外部清单用例要求第二份录制没有限制可用 ID 的已启用模组清单。
        let mut unindexed = example::combat();
        unindexed.mod_sources.clear();
        unindexed.environment = None;
        let after: Value = serde_json::from_str(&ws.open_recording(unindexed, None).unwrap()).unwrap();
        let id = after["recordingId"].as_str().unwrap();
        assert_eq!(before["hasModIndex"], true);
        assert_eq!(before["matchedClassCount"], 1);
        let index = json!([
            {"id":"test","name":"Custom AI","classes":["com/fs/starfarer/combat/ai/ShipAI"]},
            {"id":"other","name":"Mapped name","classes":["other/Name"]}
        ]);
        let info: Value =
            serde_json::from_str(&ws.apply_mod_index(id, &index.to_string()).unwrap()).unwrap();
        assert_eq!(info["revision"], "v2");
        assert_eq!(info["modSourceCount"], 2);
        assert_eq!(info["matchedClassCount"], 1);
        let args = json!({"recordingId":id});
        let hot = ws.dispatch_inner("get_hotspots", &args).unwrap();
        let owned = hot["rows"]
            .as_array()
            .unwrap()
            .iter()
            .find(|r| r["modId"] == "test")
            .unwrap();
        assert_eq!(owned["modName"], "Custom AI");
        assert_eq!(
            owned["symbol"],
            "com.fs.starfarer.combat.ai.ShipAI.selectTarget()V"
        );
        let method = json!({"recordingId":id,"methodId":owned["methodId"]});
        let callers = ws.dispatch_inner("get_callers", &method).unwrap();
        assert_eq!(callers["roots"][0]["mod_name"], "Custom AI");
        assert_eq!(callers["roots"][0]["children"][0]["mod_name"], Value::Null);
        let attr = ws.dispatch_inner("get_attribution", &args).unwrap();
        let bucket = attr["mods"]
            .as_array()
            .unwrap()
            .iter()
            .find(|m| m["key"] == "test")
            .unwrap();
        assert_eq!(bucket["label"], "Custom AI (test)");
        assert_eq!(bucket["weight"], owned["weight"]);
        let tree = ws
            .dispatch_inner(
                "get_call_tree",
                &json!({
                    "recordingId":id, "attribution":{"kind":"mods", "key":"test"}
                }),
            )
            .unwrap();
        assert_eq!(
            tree["roots"][0]["inclusive_weight"].to_string(),
            owned["weight"]
        );
        let mut compare = json!({"beforeRecordingId":before["recordingId"],"afterRecordingId":id});
        let diff = ws.dispatch_inner("compare_profiles", &compare).unwrap();
        let rows = diff["rows"].as_array().unwrap();
        let pair = rows.iter().find(|r| r["key"] == owned["symbol"]).unwrap();
        assert_eq!(pair["before_mod_name"], Value::Null);
        assert_eq!(pair["after_mod_name"], "Custom AI");
        assert_eq!(pair["before_weight"], pair["after_weight"]);
        assert!(
            rows.iter().any(
                |r| r["before_mod_name"] == "Vanguard Tactics" && r["after_mod_name"].is_null()
            )
        );
        compare["groupBy"] = json!("subsystem");
        let groups = ws.dispatch_inner("compare_profiles", &compare).unwrap();
        assert!(
            groups["rows"]
                .as_array()
                .unwrap()
                .iter()
                .all(|r| r["before_mod_id"].is_null() && r["after_mod_id"].is_null())
        );

        let tiny = b"tiny\t2\t0\tobf\tnamed\nc\tcom/fs/starfarer/combat/ai/ShipAI\tother/Name\n";
        let mapped: Value =
            serde_json::from_str(&ws.apply_mapping(id, Some(tiny.to_vec())).unwrap()).unwrap();
        assert_eq!(mapped["hasModIndex"], true);
        assert_eq!(mapped["revision"], "v3");
        let resolved = ws.dispatch_inner("resolve_symbol", &method).unwrap();
        assert_eq!(resolved["symbol"]["display"], "other.Name.selectTarget()V");
        assert_eq!(resolved["symbol"]["mod_id"], "test");
        assert_eq!(resolved["symbol"]["mod_name"], "Custom AI");
        let cleared: Value = serde_json::from_str(&ws.apply_mod_index(id, "[]").unwrap()).unwrap();
        assert_eq!(cleared["hasMapping"], true);
        assert_eq!(cleared["hasModIndex"], false);
        assert_eq!(cleared["revision"], "v4");
        let list: Value = serde_json::from_str(&ws.list_recordings()).unwrap();
        assert_eq!(list[0]["matchedClassCount"], 1);
        assert_eq!(list[1]["matchedClassCount"], 0);
        assert_eq!(
            ws.dispatch_inner("resolve_symbol", &method).unwrap()["symbol"]["mod_name"],
            Value::Null
        );
    }

    #[test]
    fn tree_arguments_distinguish_exact_self_callers_and_inclusive_attribution() {
        let args = json!({
            "rootPath": ["m20", "m7"],
            "selfOnly": true,
            "attribution": { "kind": "mods", "key": "example", "metric": "inclusive" }
        });
        let filter = parse_tree_filter(&args, true).unwrap();
        assert!(filter.exact_path);
        assert_eq!(filter.root_path, vec![20, 7]);
        let attr = filter.attribution.unwrap();
        assert!(matches!(attr.kind, AttributionGroup::Mods));
        assert_eq!(attr.key, "example");
        assert_eq!(attr.metric, HotspotMetric::InclusiveWeight);
        assert!(parse_tree_filter(&args, false).is_err());
        for invalid in [
            json!({"rootPath":["m1"], "methodId":"m2"}),
            json!({"rootPath":[42]}),
            json!({"threadGrouping":"role"}),
            json!({"branchThreadIds":"t1"}),
            json!({"branchThreadIds":["main"]}),
            json!({"selfOnly":true}),
            json!({"attribution":{"kind":"mods", "key":"example", "metric":true}}),
        ] {
            assert!(parse_tree_filter(&invalid, true).is_err());
        }
    }

    #[test]
    fn grouped_demo_supports_thread_paging_and_branch_continuation() {
        let mut ws = WasmWorkspace::new();
        let info: Value = serde_json::from_str(&ws.open_example().unwrap()).unwrap();
        let id = &info["recordingId"];
        let query = |args| ws.dispatch_inner("get_callers", &args).unwrap();
        let first = query(json!({"recordingId":id, "threadGrouping":"pool", "limit":1}));
        assert_eq!(first["roots"], json!([]));
        assert_eq!(first["nextOffset"], 1);
        assert_eq!(first["threadRoots"][0]["has_more"], true);
        assert_eq!(first["threadRoots"][0]["children"], json!([]));
        let next = query(json!({"recordingId":id, "threadGrouping":"pool", "offset":1}));
        let pool = &next["threadRoots"][1];
        assert_eq!(pool["symbol"], "Stride");
        assert_eq!(pool["threadIds"], json!(["t3", "t4"]));
        let branch = query(json!({"recordingId":id, "branchThreadIds":pool["threadIds"]}));
        assert_eq!(branch["roots"], pool["children"]);
        assert_eq!(branch["denominator"], first["denominator"]);
        assert!(!branch.as_object().unwrap().contains_key("threadRoots"));
        let workers =
            query(json!({"recordingId":id, "threadGrouping":"thread", "threadRole":"worker"}));
        assert_eq!(workers["threadRoots"].as_array().unwrap().len(), 2);
        assert_eq!(workers["denominator"], pool["inclusive_weight"].to_string());
        let focus = query(json!({
            "recordingId":id, "threadGrouping":"pool", "exactPath":true,
            "rootPath":[format!("m{}", branch["roots"][0]["method_id"])]
        }));
        assert_eq!(focus["threadRoots"][0], *pool);
    }

    #[test]
    fn default_tree_merges_execution_sources_but_keeps_allocation_separate() {
        let mut ws = WasmWorkspace::new();
        let info: Value = serde_json::from_str(&ws.open_example().unwrap()).unwrap();
        let mut args = json!({"recordingId":info["recordingId"]});
        let tree = |args: &Value| ws.dispatch_inner("get_call_tree", args).unwrap();
        let weight = |tree: &Value| {
            tree["denominator"]
                .as_str()
                .unwrap()
                .parse::<u64>()
                .unwrap()
        };
        let merged = tree(&args);
        args["eventType"] = json!("jdk.ExecutionSample");
        let java = tree(&args);
        args["eventType"] = json!("jdk.NativeMethodSample");
        let native = tree(&args);
        assert!(weight(&java) > 0 && weight(&native) > 0);
        assert_eq!(weight(&merged), weight(&java) + weight(&native));
        args["eventType"] = json!("jdk.ObjectAllocationSample");
        assert_eq!(tree(&args)["unit"], "bytes");
        args["eventType"] = json!("execution");
        assert_eq!(tree(&args), merged);

        args["limit"] = json!(1);
        let first = tree(&args);
        assert_eq!(first["nextOffset"], 1);
        args["offset"] = first["nextOffset"].clone();
        let second = tree(&args);
        assert_eq!(
            second["roots"][0]["method_id"],
            merged["roots"][1]["method_id"]
        );
        assert_eq!(second["denominator"], merged["denominator"]);
    }
}
