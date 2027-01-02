use crate::compare::{CompareResult, compare_hotspots};
use crate::model::{
    CpuInfoMetadata, EnvironmentMetadata, MethodId, Recording, SampleKind, SampleSource,
    SessionMetadata, SpanKind, ThreadId, ThreadRole,
};
use crate::stats::{
    CallTreeFilter, CallTreeNode, FrameMetrics, HotspotMetric, SymbolDisplayMode, SymbolResolver,
    TargetSymbolFilter, ThreadRoot, TimeWindow, TimelineBucket, analyze_thread_waits,
    build_call_tree, build_timeline, compute_frame_metrics, compute_hotspots, selected_stacks,
    threads_by_role, union_duration_ns,
};
use serde::{Deserialize, Serialize};
use serde_json::Value;
use std::collections::{BTreeMap, HashMap, HashSet};

pub const QUERY_SCHEMA_VERSION: u32 = 1;

pub fn parse_sample_source(args: &Value, rec: &Recording) -> Result<SampleSource, ErrorEnvelope> {
    match args.get("eventType") {
        None | Some(Value::Null) => Ok(rec.default_source()),
        Some(Value::String(name)) => SampleSource::parse(name).ok_or_else(|| {
            ErrorEnvelope::new(
                "INVALID_ARGUMENT",
                format!("unsupported sample eventType '{name}'"),
                false,
            )
        }),
        _ => Err(ErrorEnvelope::new(
            "INVALID_ARGUMENT",
            "eventType must be a string",
            false,
        )),
    }
}

fn source_limitations(source: SampleSource, rec: &Recording) -> Vec<String> {
    let mut result = match source_evidence(source) {
        EvidenceKind::Measured => vec!["THRESHOLD_FILTERED".to_owned()],
        EvidenceKind::Sampled => vec!["SAMPLES_NOT_CALL_COUNT".to_owned()],
        _ => Vec::new(),
    };
    if source == SampleSource::Activity {
        result.push("EXECUTION_PERIOD_ESTIMATED".to_owned());
        if !rec.idle_native_threads.is_empty() {
            result.push("IDLE_NATIVE_FILTERED".to_owned());
        }
    }
    if matches!(
        source,
        SampleSource::Event(SampleKind::Cpu | SampleKind::Wall)
    ) && source.unit(rec) != "ns"
    {
        result.push("UNVERIFIED_SAMPLE_PERIOD".to_owned());
    }
    result
}

fn source_evidence(source: SampleSource) -> EvidenceKind {
    match source {
        SampleSource::Activity => EvidenceKind::Derived,
        SampleSource::Waits => EvidenceKind::Measured,
        SampleSource::Event(k) if k.is_duration() => EvidenceKind::Measured,
        SampleSource::Event(SampleKind::Outstanding | SampleKind::Free) => EvidenceKind::Derived,
        _ => EvidenceKind::Sampled,
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum EvidenceKind {
    Measured,
    Sampled,
    Derived,
    Inferred,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum Coverage {
    Complete,
    Partial,
    Unavailable,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct ErrorEnvelope {
    #[serde(rename = "schemaVersion")]
    pub schema_version: u32,
    pub code: String,
    pub message: String,
    pub retryable: bool,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub details: Option<serde_json::Value>,
}

impl ErrorEnvelope {
    pub fn new(code: &str, message: impl Into<String>, retryable: bool) -> Self {
        Self {
            schema_version: QUERY_SCHEMA_VERSION,
            code: code.to_owned(),
            message: message.into(),
            retryable,
            details: None,
        }
    }
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct WindowDto {
    #[serde(rename = "startNs")]
    pub start_ns: String,
    #[serde(rename = "endNs")]
    pub end_ns: String,
}

impl WindowDto {
    pub fn from_window(w: TimeWindow) -> Self {
        Self {
            start_ns: w.start_ns.to_string(),
            end_ns: w.end_ns.to_string(),
        }
    }

    pub fn parse(&self) -> Result<TimeWindow, ErrorEnvelope> {
        let s: i64 = self.start_ns.parse().map_err(|_| {
            ErrorEnvelope::new(
                "INVALID_ARGUMENT",
                "invalid window.startNs integer string",
                false,
            )
        })?;
        let e: i64 = self.end_ns.parse().map_err(|_| {
            ErrorEnvelope::new(
                "INVALID_ARGUMENT",
                "invalid window.endNs integer string",
                false,
            )
        })?;
        if s < 0 || e <= s {
            return Err(ErrorEnvelope::new(
                "INVALID_ARGUMENT",
                "window must satisfy 0 <= startNs < endNs",
                false,
            ));
        }
        Ok(TimeWindow {
            start_ns: s,
            end_ns: e,
        })
    }
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct CapabilitiesDto {
    pub hotspots: Coverage,
    pub frames: Coverage,
    pub waits: Coverage,
    pub render_stats: Coverage,
    pub worker_stats: Coverage,
    pub gc: Coverage,
    pub system_stats: Coverage,
}

pub fn recording_capabilities(rec: &Recording) -> CapabilitiesDto {
    let has_samples = !rec.sources.is_empty();
    let has_frames = !rec.frames.is_empty();
    let has_wait_spans = rec.spans.iter().any(|s| {
        matches!(
            s.kind,
            SpanKind::FlareWait
                | SpanKind::StrideWait
                | SpanKind::NativeLock
                | SpanKind::ThreadPark
                | SpanKind::ThreadSleep
                | SpanKind::JavaMonitorEnter
                | SpanKind::JavaMonitorWait
        ) || (s.kind == SpanKind::SsoWork && rec.strings.get(s.label) == "FRAME_LIMIT_SLEEP")
    });
    let has_waits = has_wait_spans || !rec.wait_totals.is_empty();
    let has_render = !rec.flare_stats.is_empty()
        || !rec.submissions.is_empty()
        || !rec.replay_timings.is_empty()
        || !rec.present_timings.is_empty()
        || !rec.shared_context_events.is_empty()
        || !rec.aux_gl_sync_events.is_empty();
    let has_worker_summary = !rec.stride_summaries.is_empty();
    let has_worker_spans = rec.spans.iter().any(|s| s.kind == SpanKind::StrideBatch);
    let has_worker = has_worker_summary || has_worker_spans;
    let worker_threshold_filtered =
        !has_worker_summary && stride_batch_threshold_ns(rec).is_some_and(|v| v > 0);
    let has_gc = rec
        .spans
        .iter()
        .any(|s| matches!(s.kind, SpanKind::GcCycle | SpanKind::GcPause));
    let sys_dims = usize::from(!rec.cpu_loads.is_empty())
        + usize::from(!rec.physical_memories.is_empty())
        + usize::from(!rec.process_rss.is_empty())
        + usize::from(!rec.heap_usages.is_empty() || !rec.gc_heap_summaries.is_empty());

    CapabilitiesDto {
        hotspots: if has_samples {
            if rec.quality.incomplete_chunks > 0 || rec.quality.data_loss_events > 0 {
                Coverage::Partial
            } else {
                Coverage::Complete
            }
        } else {
            Coverage::Unavailable
        },
        frames: if has_frames {
            Coverage::Complete
        } else {
            Coverage::Unavailable
        },
        waits: if has_waits {
            if has_wait_spans && rec.spans.iter().any(|s| s.kind == SpanKind::FlareWait) {
                Coverage::Complete
            } else {
                Coverage::Partial
            }
        } else {
            Coverage::Unavailable
        },
        render_stats: if has_render {
            Coverage::Complete
        } else {
            Coverage::Unavailable
        },
        worker_stats: if has_worker {
            if worker_threshold_filtered {
                Coverage::Partial
            } else {
                Coverage::Complete
            }
        } else {
            Coverage::Unavailable
        },
        gc: if has_gc {
            Coverage::Complete
        } else {
            Coverage::Unavailable
        },
        system_stats: match sys_dims {
            0 if !rec.memory_pools.is_empty() => Coverage::Partial,
            0 => Coverage::Unavailable,
            4 => Coverage::Complete,
            _ => Coverage::Partial,
        },
    }
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct SampleSourceDto {
    pub event_type: String,
    pub unit: String,
    pub interval_ns: Option<String>,
    pub engine: Option<String>,
    pub counter: Option<String>,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ThreadActivity {
    pub cpu_ns: Option<String>,
    pub wall_ns: Option<String>,
    pub wall_states: BTreeMap<String, String>,
}

#[derive(Default)]
struct ThreadWeights {
    cpu: u64,
    wall: u64,
    states: BTreeMap<u32, u64>,
    records: u64,
}

impl ThreadWeights {
    fn activity(&self, rec: &Recording) -> ThreadActivity {
        let duration = |kind, value: u64| {
            (SampleSource::Event(kind).unit(rec) == "ns").then(|| value.to_string())
        };
        ThreadActivity {
            cpu_ns: duration(SampleKind::Cpu, self.cpu),
            wall_ns: duration(SampleKind::Wall, self.wall),
            wall_states: self
                .states
                .iter()
                .map(|(&state, n)| {
                    let label = if state == 0 {
                        "STATE_UNKNOWN"
                    } else {
                        rec.strings.get(state)
                    };
                    (label.to_owned(), n.to_string())
                })
                .collect(),
        }
    }
}

fn thread_weights(
    rec: &Recording,
    win: TimeWindow,
    threads: Option<&HashSet<ThreadId>>,
) -> HashMap<ThreadId, ThreadWeights> {
    let mut weights = HashMap::<ThreadId, ThreadWeights>::new();
    let cpu_scale = SampleSource::Event(SampleKind::Cpu).scale(rec);
    let wall_scale = SampleSource::Event(SampleKind::Wall).scale(rec);
    for sample in &rec.samples {
        if threads.is_some_and(|ids| !ids.contains(&sample.thread_id)) {
            continue;
        }
        let w = sample.in_window(win);
        if w == 0 {
            continue;
        }
        let row = weights.entry(sample.thread_id).or_default();
        row.records += 1;
        match sample.kind {
            SampleKind::Cpu => {
                row.cpu = row.cpu.saturating_add(w.saturating_mul(cpu_scale(sample)))
            }
            SampleKind::Wall => {
                let w = w.saturating_mul(wall_scale(sample));
                row.wall = row.wall.saturating_add(w);
                *row.states.entry(sample.state).or_default() += w;
            }
            _ => {}
        }
    }
    weights
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct ThreadSummaryDto {
    #[serde(flatten)]
    pub activity: ThreadActivity,
    #[serde(rename = "threadId")]
    pub thread_id: String,
    #[serde(rename = "javaThreadId")]
    pub java_thread_id: String,
    pub name: String,
    pub role: ThreadRole,
    #[serde(rename = "roleBasis")]
    pub role_basis: String,
    #[serde(rename = "poolName", skip_serializing_if = "Option::is_none")]
    pub pool_name: Option<String>,
    pub samples: String,
    #[serde(rename = "avgCpuPct", skip_serializing_if = "Option::is_none")]
    pub avg_cpu_pct: Option<f64>,
    #[serde(rename = "idleNative", skip_serializing_if = "Option::is_none")]
    pub idle_native: Option<bool>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct SummaryResponse {
    #[serde(rename = "schemaVersion")]
    pub schema_version: u32,
    #[serde(rename = "recordingId")]
    pub recording_id: String,
    pub revision: String,
    pub source: String,
    #[serde(rename = "fileBytes")]
    pub file_bytes: String,
    #[serde(rename = "originEpochNanos")]
    pub origin_epoch_nanos: String,
    pub window: WindowDto,
    #[serde(rename = "chunkCount")]
    pub chunk_count: usize,
    pub capabilities: CapabilitiesDto,
    #[serde(rename = "eventTypeCounts")]
    pub event_type_counts: BTreeMap<String, String>,
    pub session: Option<SessionMetadata>,
    pub environment: Option<EnvironmentMetadata>,
    #[serde(rename = "scenePeaks")]
    pub scene_peaks: BTreeMap<String, i32>,
    #[serde(rename = "cpuInfo", skip_serializing_if = "Option::is_none")]
    pub cpu_info: Option<CpuInfoMetadata>,
    #[serde(rename = "frameMetrics")]
    pub frame_metrics: Option<FrameMetrics>,
    #[serde(rename = "gcPauseUnionNs")]
    pub gc_pause_union_ns: String,
    #[serde(rename = "sampleSources")]
    pub sample_sources: Vec<SampleSourceDto>,
    pub threads: Vec<ThreadSummaryDto>,
    pub limitations: Vec<String>,
}

pub fn execute_summary(
    recording_id: &str,
    revision: &str,
    rec: &Recording,
    window: Option<TimeWindow>,
) -> SummaryResponse {
    let full_win = full_recording_window(rec);
    let win = window.unwrap_or(full_win);
    let caps = recording_capabilities(rec);
    let thread_samples = thread_weights(rec, win, None);
    let empty = ThreadWeights::default();
    let sample_sources = rec
        .sources
        .iter()
        .map(|&source| SampleSourceDto {
            event_type: source.event_name().to_owned(),
            unit: source.unit(rec).to_owned(),
            interval_ns: source.interval(rec).map(|v| v.to_string()),
            engine: source.engine(rec).map(str::to_owned),
            counter: if source == SampleSource::Event(SampleKind::Hardware) {
                rec.sampling.iter().find_map(|c| c.counter.clone())
            } else {
                None
            },
        })
        .collect();
    let mut thread_cpu_sums: HashMap<ThreadId, (f64, u64)> = HashMap::new();
    for c in &rec.thread_cpu_loads {
        if win.contains_point(c.time_ns) {
            let entry = thread_cpu_sums.entry(c.thread_id).or_default();
            entry.0 += (c.user.max(0.0) + c.system.max(0.0)) as f64;
            entry.1 += 1;
        }
    }
    let mut threads: Vec<ThreadSummaryDto> = rec
        .threads
        .iter()
        .skip(1)
        .map(|t| ThreadSummaryDto {
            thread_id: format!("t{}", t.id),
            java_thread_id: t.java_thread_id.to_string(),
            name: t.name.clone(),
            role: t.role,
            role_basis: t.role_basis.to_owned(),
            pool_name: crate::stats::pool_name(t).map(str::to_owned),
            samples: thread_samples
                .get(&t.id)
                .unwrap_or(&empty)
                .records
                .to_string(),
            activity: thread_samples.get(&t.id).unwrap_or(&empty).activity(rec),
            avg_cpu_pct: thread_cpu_sums
                .get(&t.id)
                .filter(|(_, n)| *n > 0)
                .map(|&(sum, n)| (sum / n as f64).clamp(0.0, 1.0)),
            idle_native: rec.idle_native_threads.contains(&t.id).then_some(true),
        })
        .collect();
    threads.sort_by(|a, b| {
        let sa: u64 = a.samples.parse().unwrap_or(0);
        let sb: u64 = b.samples.parse().unwrap_or(0);
        sb.cmp(&sa).then_with(|| a.name.cmp(&b.name))
    });

    let gc_pauses: Vec<(i64, i64)> = rec
        .spans
        .iter()
        .filter(|s| s.kind == SpanKind::GcPause)
        .map(|s| (s.start_ns, s.end_ns))
        .collect();
    let gc_union = union_duration_ns(win, &gc_pauses);

    let mut limitations = vec!["NO_GPU_TIMING".to_owned()];
    if rec.sources.iter().any(|s| {
        matches!(s, SampleSource::Event(SampleKind::Cpu | SampleKind::Wall)) && s.unit(rec) != "ns"
    }) {
        limitations.push("UNVERIFIED_SAMPLE_PERIOD".to_owned());
    }
    if caps.frames == Coverage::Unavailable {
        limitations.push("NO_FRAME_BOUNDARIES".to_owned());
    }
    if caps.waits == Coverage::Unavailable {
        limitations.push("NO_WAIT_EVENTS".to_owned());
    }
    if rec.environment.is_none() {
        limitations.push("NO_ENVIRONMENT_SNAPSHOT".to_owned());
    }
    if rec.mod_index.names.is_empty() {
        limitations.push("NO_MOD_CODE_SOURCE".to_owned());
    }
    if rec.quality.truncated_stacks > 0 {
        limitations.push("TRUNCATED_STACK".to_owned());
    }

    let start = rec.scene_stats.partition_point(|s| s.time_ns < win.start_ns);
    let mut peaks = [-1; 5];
    for scene in rec.scene_stats[start..].iter().take_while(|s| s.time_ns < win.end_ns) {
        let counts = [scene.ships, scene.fighters, scene.projectiles, scene.missiles, scene.particles];
        for (peak, count) in peaks.iter_mut().zip(counts) {
            *peak = (*peak).max(count);
        }
    }
    let scene_peaks = ["ships", "fighters", "projectiles", "missiles", "particles"]
        .into_iter().zip(peaks)
        .filter(|&(_, peak)| peak >= 0)
        .map(|(key, peak)| (key.to_owned(), peak))
        .collect();

    SummaryResponse {
        scene_peaks,
        schema_version: QUERY_SCHEMA_VERSION,
        recording_id: recording_id.to_owned(),
        revision: revision.to_owned(),
        source: rec.source_label.clone(),
        file_bytes: rec.file_bytes.to_string(),
        origin_epoch_nanos: rec.origin_epoch_nanos.to_string(),
        window: WindowDto::from_window(win),
        chunk_count: rec.chunks.len(),
        capabilities: caps,
        event_type_counts: rec
            .event_type_counts
            .iter()
            .map(|(k, v)| (k.clone(), v.to_string()))
            .collect(),
        session: rec.session.clone(),
        environment: rec.environment.clone(),
        cpu_info: rec.cpu_info.clone(),
        frame_metrics: compute_frame_metrics(rec, win, false),
        gc_pause_union_ns: gc_union.to_string(),
        sample_sources,
        threads,
        limitations,
    }
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct TraceStats {
    pub calls: usize,
    pub p95_ns: String,
    pub p99_ns: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct HotspotRowDto {
    #[serde(rename = "frameType")]
    pub frame_type: Option<String>,
    #[serde(rename = "traceTarget")]
    pub trace_target: Option<String>,
    pub trace: Option<TraceStats>,
    #[serde(rename = "methodId")]
    pub method_id: String,
    pub symbol: String,
    pub weight: String,
    #[serde(rename = "execWeight", skip_serializing_if = "Option::is_none")]
    pub exec_weight: Option<String>,
    #[serde(rename = "waitWeight", skip_serializing_if = "Option::is_none")]
    pub wait_weight: Option<String>,
    pub share: f64,
    pub subsystem: String,
    #[serde(rename = "modId")]
    pub mod_id: Option<String>,
    #[serde(rename = "modName")]
    pub mod_name: Option<String>,
    pub mapped: bool,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct HotspotsResponse {
    #[serde(rename = "schemaVersion")]
    pub schema_version: u32,
    pub scope: serde_json::Value,
    pub unit: String,
    pub denominator: String,
    #[serde(rename = "stacklessWeight")]
    pub stackless_weight: String,
    #[serde(rename = "evidenceKind")]
    pub evidence_kind: EvidenceKind,
    pub coverage: Coverage,
    pub rows: Vec<HotspotRowDto>,
    pub limitations: Vec<String>,
    #[serde(rename = "nextCursor")]
    pub next_cursor: Option<String>,
}

#[allow(clippy::too_many_arguments)]
pub fn execute_hotspots(
    recording_id: &str,
    revision: &str,
    rec: &Recording,
    resolver: &dyn SymbolResolver,
    mode: SymbolDisplayMode,
    window: Option<TimeWindow>,
    thread_filter: Option<&HashSet<ThreadId>>,
    event_kind: impl Into<SampleSource>,
    metric: HotspotMetric,
    target: Option<&TargetSymbolFilter>,
    offset: usize,
    limit: usize,
) -> HotspotsResponse {
    let event_kind = event_kind.into();
    let win = window.unwrap_or_else(|| full_recording_window(rec));
    let res = compute_hotspots(
        rec,
        resolver,
        mode,
        win,
        thread_filter,
        event_kind,
        metric,
        target,
    );
    let page_limit = limit.clamp(1, 200);
    let total_rows = res.rows.len();
    let end = offset.saturating_add(page_limit).min(total_rows);
    // 分位数只包括完整落在选区内、栈顶确为目标方法的调用。父级聚合不代表父方法被追踪。
    let mut traces = HashMap::<MethodId, Vec<u64>>::new();
    if event_kind == SampleSource::Event(SampleKind::Trace) && offset < end {
        for row in &res.rows[offset..end] {
            traces.insert(row.method_id, Vec::new());
        }
        for sample in &rec.samples {
            if sample.kind != SampleKind::Trace
                || thread_filter.is_some_and(|ids| !ids.contains(&sample.thread_id))
                || !win.contains_span_completely(
                    sample.time_ns,
                    sample.time_ns.saturating_add(sample.span_ns),
                )
            {
                continue;
            }
            if let Some(values) = rec
                .stacks
                .node(sample.stack_id)
                .and_then(|node| traces.get_mut(&node.method))
            {
                values.push(sample.weight);
            }
        }
    }
    let page_rows = if offset < total_rows {
        res.rows[offset..end]
            .iter()
            .map(|r| HotspotRowDto {
                method_id: format!("m{}", r.method_id),
                frame_type: rec
                    .methods
                    .get(r.method_id as usize)
                    .and_then(|m| m.frame_type)
                    .map(str::to_owned),
                trace_target: rec.trace_target(r.method_id),
                trace: traces
                    .remove(&r.method_id)
                    .filter(|v| !v.is_empty())
                    .map(|mut v| {
                        v.sort_unstable();
                        let rank = |p: usize| v[(v.len() * p).div_ceil(100) - 1].to_string();
                        TraceStats {
                            calls: v.len(),
                            p95_ns: rank(95),
                            p99_ns: rank(99),
                        }
                    }),
                symbol: r.symbol.clone(),
                weight: r.weight.to_string(),
                exec_weight: r.exec_weight.map(|v| v.to_string()),
                wait_weight: r.wait_weight.map(|v| v.to_string()),
                share: r.share,
                subsystem: r.subsystem.clone(),
                mod_id: r.mod_id.clone(),
                mod_name: r.mod_name.clone(),
                mapped: r.mapped,
            })
            .collect()
    } else {
        Vec::new()
    };
    let next_cursor = if end < total_rows {
        Some(format!("{revision}:{end}"))
    } else {
        None
    };

    let coverage = if res.denominator > 0 {
        if rec.quality.incomplete_chunks > 0 || rec.quality.data_loss_events > 0 {
            Coverage::Partial
        } else {
            Coverage::Complete
        }
    } else if rec.samples.iter().any(|s| event_kind.matches_sample(rec, s)) {
        Coverage::Complete
    } else {
        Coverage::Unavailable
    };

    let mut limitations = source_limitations(event_kind, rec);
    limitations.push("NO_GPU_TIMING".to_owned());
    if rec.quality.truncated_stacks > 0 {
        limitations.push("TRUNCATED_STACK".to_owned());
    }

    let thread_ids_json: Vec<String> = thread_filter
        .map(|set| {
            let mut ids: Vec<ThreadId> = set.iter().copied().collect();
            ids.sort_unstable();
            ids.into_iter().map(|id| format!("t{id}")).collect()
        })
        .unwrap_or_default();

    HotspotsResponse {
        schema_version: QUERY_SCHEMA_VERSION,
        scope: serde_json::json!({
            "recordingId": recording_id,
            "revision": revision,
            "window": WindowDto::from_window(win),
            "threadIds": thread_ids_json,
            "eventType": event_kind.event_name(),
            "metric": match metric { HotspotMetric::SelfWeight => "self", HotspotMetric::InclusiveWeight => "inclusive" }
        }),
        unit: event_kind.unit(rec).to_owned(),
        denominator: res.denominator.to_string(),
        stackless_weight: res.stackless_weight.to_string(),
        evidence_kind: source_evidence(event_kind),
        coverage,
        rows: page_rows,
        limitations,
        next_cursor,
    }
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct CallTreeResponse {
    #[serde(rename = "schemaVersion")]
    pub schema_version: u32,
    pub denominator: String,
    pub unit: String,
    #[serde(rename = "evidenceKind")]
    pub evidence_kind: EvidenceKind,
    pub coverage: Coverage,
    pub roots: Vec<CallTreeNode>,
    #[serde(rename = "threadRoots", skip_serializing_if = "Option::is_none")]
    pub thread_roots: Option<Vec<ThreadRoot>>,
    #[serde(rename = "nextOffset")]
    pub next_offset: Option<usize>,
}

#[allow(clippy::too_many_arguments)]
pub fn execute_call_tree(
    rec: &Recording,
    resolver: &dyn SymbolResolver,
    mode: SymbolDisplayMode,
    window: Option<TimeWindow>,
    thread_filter: Option<&HashSet<ThreadId>>,
    event_kind: impl Into<SampleSource>,
    root_method: impl Into<CallTreeFilter>,
    reverse_callers: bool,
    max_depth: usize,
    limit: usize,
) -> CallTreeResponse {
    let event_kind = event_kind.into();
    let win = window.unwrap_or_else(|| full_recording_window(rec));
    let page = build_call_tree(
        rec,
        resolver,
        mode,
        win,
        thread_filter,
        event_kind,
        root_method,
        reverse_callers,
        max_depth,
        limit,
    );
    CallTreeResponse {
        schema_version: QUERY_SCHEMA_VERSION,
        denominator: page.denominator.to_string(),
        unit: event_kind.unit(rec).to_owned(),
        evidence_kind: source_evidence(event_kind),
        coverage: if page.denominator > 0 {
            Coverage::Complete
        } else {
            Coverage::Unavailable
        },
        roots: page.roots,
        thread_roots: page.thread_roots,
        next_offset: page.next_offset,
    }
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct TimelineResponse {
    pub unit: String,
    #[serde(rename = "schemaVersion")]
    pub schema_version: u32,
    pub window: WindowDto,
    #[serde(rename = "evidenceKind")]
    pub evidence_kind: EvidenceKind,
    pub coverage: Coverage,
    pub buckets: Vec<TimelineBucket>,
}

pub fn execute_timeline(
    rec: &Recording,
    window: Option<TimeWindow>,
    buckets: usize,
    thread_filter: Option<&HashSet<ThreadId>>,
    source: SampleSource,
) -> TimelineResponse {
    let win = window.unwrap_or_else(|| full_recording_window(rec));
    let rows = build_timeline(rec, win, buckets, thread_filter, source);
    TimelineResponse {
        unit: source.unit(rec).to_owned(),
        schema_version: QUERY_SCHEMA_VERSION,
        window: WindowDto::from_window(win),
        evidence_kind: EvidenceKind::Derived,
        coverage: if !rec.samples.iter().any(|s| source.matches_sample(rec, s))
            && rec.frames.is_empty()
        {
            Coverage::Unavailable
        } else {
            Coverage::Complete
        },
        buckets: rows,
    }
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct SlowFrameRow {
    #[serde(rename = "frameId")]
    pub frame_id: String,
    #[serde(rename = "startNs")]
    pub start_ns: String,
    #[serde(rename = "endNs")]
    pub end_ns: String,
    #[serde(rename = "durationMs")]
    pub duration_ms: f64,
    #[serde(rename = "budgetExcessMs")]
    pub budget_excess_ms: f64,
    #[serde(rename = "simDeltaMs")]
    pub sim_delta_ms: f64,
    pub paused: bool,
    #[serde(rename = "timeScale")]
    pub time_scale: f32,
    pub status: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct SlowFramesResponse {
    #[serde(rename = "schemaVersion")]
    pub schema_version: u32,
    #[serde(rename = "evidenceKind")]
    pub evidence_kind: EvidenceKind,
    pub coverage: Coverage,
    pub metrics: Option<FrameMetrics>,
    pub frames: Vec<SlowFrameRow>,
    pub limitations: Vec<String>,
}

pub fn execute_find_slow_frames(
    rec: &Recording,
    window: Option<TimeWindow>,
    budget_ms: f64,
    worst_ratio: Option<f64>,
    limit: usize,
) -> SlowFramesResponse {
    let win = window.unwrap_or_else(|| full_recording_window(rec));
    let Some(metrics) = compute_frame_metrics(rec, win, false) else {
        return SlowFramesResponse {
            schema_version: QUERY_SCHEMA_VERSION,
            evidence_kind: EvidenceKind::Measured,
            coverage: Coverage::Unavailable,
            metrics: None,
            frames: Vec::new(),
            limitations: vec!["NO_FRAME_BOUNDARIES".to_owned()],
        };
    };

    let mut rows: Vec<SlowFrameRow> = rec
        .frames
        .iter()
        .filter(|f| window_contains_complete_frame(win, f))
        .map(|f| {
            let dur_ms = ((f.end_ns - f.start_ns) as f64) / 1_000_000.0;
            SlowFrameRow {
                frame_id: f.frame_id.to_string(),
                start_ns: f.start_ns.to_string(),
                end_ns: f.end_ns.to_string(),
                duration_ms: dur_ms,
                budget_excess_ms: (dur_ms - budget_ms).max(0.0),
                sim_delta_ms: (f.sim_delta_ns as f64) / 1_000_000.0,
                paused: f.paused,
                time_scale: f.time_scale,
                status: f.status.clone(),
            }
        })
        .collect();

    rows.sort_by(|a, b| {
        b.duration_ms
            .total_cmp(&a.duration_ms)
            .then_with(|| a.start_ns.cmp(&b.start_ns))
            .then_with(|| a.frame_id.cmp(&b.frame_id))
    });

    let cap = if let Some(ratio) = worst_ratio {
        (((rows.len() as f64) * ratio.clamp(0.0001, 1.0)).ceil() as usize).min(limit.clamp(1, 200))
    } else {
        limit.clamp(1, 200)
    };
    rows.truncate(cap);

    SlowFramesResponse {
        schema_version: QUERY_SCHEMA_VERSION,
        evidence_kind: EvidenceKind::Measured,
        coverage: Coverage::Complete,
        metrics: Some(metrics),
        frames: rows,
        limitations: vec!["NO_GPU_TIMING".to_owned()],
    }
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct WaitsResponse {
    #[serde(flatten)]
    pub activity: ThreadActivity,
    #[serde(rename = "schemaVersion")]
    pub schema_version: u32,
    #[serde(rename = "evidenceKind")]
    pub evidence_kind: EvidenceKind,
    pub coverage: Coverage,
    pub source: Option<String>,
    #[serde(rename = "denominatorNs")]
    pub denominator_ns: String,
    #[serde(rename = "totalWaitNs")]
    pub total_wait_ns: String,
    #[serde(rename = "unclassifiedNs")]
    pub unclassified_ns: String,
    #[serde(rename = "byReasonNs")]
    pub by_reason_ns: BTreeMap<String, String>,
    pub limitations: Vec<String>,
}

pub fn execute_analyze_waits(
    rec: &Recording,
    window: Option<TimeWindow>,
    threads: Option<&HashSet<ThreadId>>,
) -> WaitsResponse {
    let win = window.unwrap_or_else(|| full_recording_window(rec));
    let default;
    let ids = match threads {
        Some(ids) => ids,
        None => {
            default = threads_by_role(rec, ThreadRole::Main)
                .into_iter()
                .min()
                .into_iter()
                .collect();
            &default
        }
    };
    let mut weights = ThreadWeights::default();
    for row in thread_weights(rec, win, Some(ids)).into_values() {
        weights.cpu = weights.cpu.saturating_add(row.cpu);
        weights.wall = weights.wall.saturating_add(row.wall);
        for (state, weight) in row.states {
            *weights.states.entry(state).or_default() += weight;
        }
    }
    let mut denominator = 0u128;
    let mut total = 0u128;
    let mut unclassified = 0u128;
    let mut reasons = BTreeMap::<String, u128>::new();
    let mut sources = HashSet::new();
    let mut missing = false;
    for (part, source) in analyze_thread_waits(rec, win, ids) {
        denominator += part.denominator_ns as u128;
        total += part.total_wait_ns as u128;
        unclassified += part.unclassified_ns as u128;
        for (reason, ns) in part.by_reason_ns {
            *reasons.entry(reason).or_default() += ns as u128;
        }
        if let Some(source) = source {
            sources.insert(source);
        } else {
            missing = true;
        }
    }
    let mut limitations = vec!["NO_GPU_TIMING".to_owned()];
    let threshold = sources.contains("jdk_threshold_lower_bound");
    if threshold {
        limitations.push("THRESHOLD_FILTERED".to_owned());
    }
    let coverage = if sources.is_empty() {
        limitations.push("NO_WAIT_EVENTS".to_owned());
        Coverage::Unavailable
    } else if threshold || missing {
        if missing {
            limitations.push("MISSING_THREAD_WAITS".to_owned());
        }
        Coverage::Partial
    } else {
        Coverage::Complete
    };
    let source = if sources.len() > 1 {
        Some("mixed")
    } else {
        sources.into_iter().next()
    };
    WaitsResponse {
        activity: weights.activity(rec),
        schema_version: QUERY_SCHEMA_VERSION,
        evidence_kind: EvidenceKind::Measured,
        coverage,
        source: source.map(str::to_owned),
        denominator_ns: denominator.to_string(),
        total_wait_ns: total.to_string(),
        unclassified_ns: unclassified.to_string(),
        by_reason_ns: reasons
            .into_iter()
            .map(|(k, v)| (k, v.to_string()))
            .collect(),
        limitations,
    }
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ReplayTimingSummaryDto {
    pub slices: u64,
    pub avg_queue_delay_ms: f64,
    pub p99_queue_delay_ms: f64,
    pub max_queue_delay_ms: f64,
    pub total_lock_wait_ms: f64,
    pub max_lock_wait_ms: f64,
    pub avg_tail_overhead_ms: f64,
    pub max_tail_overhead_ms: f64,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct PresentTimingSummaryDto {
    pub presents: u64,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub avg_swap_buffers_ms: Option<f64>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub max_swap_buffers_ms: Option<f64>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub avg_pump_events_ms: Option<f64>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub max_pump_events_ms: Option<f64>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct SharedContextSummaryDto {
    pub lifecycle_events: u64,
    pub by_action: BTreeMap<String, u64>,
    pub slow_aux_sync_count: u64,
    pub total_aux_sync_ms: f64,
    pub max_aux_sync_ms: f64,
    pub total_aux_lock_wait_ms: f64,
    pub by_operation: BTreeMap<String, u64>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct RenderStatsResponse {
    #[serde(rename = "schemaVersion")]
    pub schema_version: u32,
    #[serde(rename = "evidenceKind")]
    pub evidence_kind: EvidenceKind,
    pub coverage: Coverage,
    pub submissions: u64,
    pub draws: u64,
    pub batches: u64,
    #[serde(rename = "uploadedBytes")]
    pub uploaded_bytes: String,
    pub wraps: u64,
    #[serde(rename = "fencesCreated")]
    pub fences_created: u64,
    #[serde(rename = "fenceWaitNs")]
    pub fence_wait_ns: String,
    #[serde(rename = "stateChanges")]
    pub state_changes: u64,
    #[serde(rename = "blockingCalls")]
    pub blocking_calls: u64,
    #[serde(rename = "breaksByReason")]
    pub breaks_by_reason: BTreeMap<String, u64>,
    #[serde(rename = "topBlockingSites")]
    pub top_blocking_sites: BTreeMap<String, u64>,
    #[serde(rename = "replayTiming", default, skip_serializing_if = "Option::is_none")]
    pub replay_timing: Option<ReplayTimingSummaryDto>,
    #[serde(rename = "presentTiming", default, skip_serializing_if = "Option::is_none")]
    pub present_timing: Option<PresentTimingSummaryDto>,
    #[serde(rename = "sharedContext", default, skip_serializing_if = "Option::is_none")]
    pub shared_context: Option<SharedContextSummaryDto>,
    pub limitations: Vec<String>,
}

pub fn execute_render_stats(rec: &Recording, window: Option<TimeWindow>) -> RenderStatsResponse {
    let win = window.unwrap_or_else(|| full_recording_window(rec));
    let mut submissions = 0u64;
    let mut draws = 0u64;
    let mut batches = 0u64;
    let mut uploaded = 0u64;
    let mut wraps = 0u64;
    let mut fences = 0u64;
    let mut fence_wait_ns = 0u64;
    let mut state_changes = 0u64;
    let mut blocking_calls = 0u64;
    let mut breaks: BTreeMap<String, u64> = BTreeMap::new();
    let mut sites: BTreeMap<String, u64> = BTreeMap::new();

    for st in &rec.flare_stats {
        if !win.contains_point(st.time_ns) {
            continue;
        }
        submissions = submissions.saturating_add(1);
        draws = draws.saturating_add(st.draws.max(0) as u64);
        batches = batches.saturating_add(st.batches.max(0) as u64);
        uploaded = uploaded.saturating_add(st.uploaded_bytes.max(0) as u64);
        wraps = wraps.saturating_add(st.wraps.max(0) as u64);
        fences = fences.saturating_add(st.fences_created.max(0) as u64);
        fence_wait_ns = fence_wait_ns.saturating_add(st.fence_wait_ns.max(0) as u64);
        state_changes = state_changes.saturating_add(st.state_changes.max(0) as u64);
        blocking_calls = blocking_calls.saturating_add(st.blocking_calls.max(0) as u64);
        if !st.breaks_by_reason.is_empty() {
            for part in st.breaks_by_reason.split(',') {
                if let Some((k, v)) = part.split_once('=') {
                    if let Ok(n) = v.parse::<u64>() {
                        let e = breaks.entry(k.to_owned()).or_insert(0);
                        *e = e.saturating_add(n);
                    }
                }
            }
        }
        if st.blocking_calls > 0 && !st.top_blocking_site.is_empty() {
            let e = sites.entry(st.top_blocking_site.clone()).or_insert(0);
            *e = e.saturating_add(st.blocking_calls as u64);
        }
    }

    let mut queue_delays: Vec<i64> = Vec::new();
    let mut sum_queue_delay_ns = 0u128;
    let mut max_queue_delay_ns = 0i64;
    let mut total_lock_wait_ns = 0u128;
    let mut max_lock_wait_ns = 0i64;
    let mut sum_tail_overhead_ns = 0u128;
    let mut max_tail_overhead_ns = 0i64;
    for r in &rec.replay_timings {
        if window_overlap_opt(win, r.start_ns, r.end_ns).is_none() {
            continue;
        }
        let q_delay = r.queue_delay_ns.max(0);
        let l_wait = r.lock_wait_ns.max(0);
        let t_over = r.tail_overhead_ns.max(0);
        queue_delays.push(q_delay);
        sum_queue_delay_ns += q_delay as u128;
        max_queue_delay_ns = max_queue_delay_ns.max(q_delay);
        total_lock_wait_ns += l_wait as u128;
        max_lock_wait_ns = max_lock_wait_ns.max(l_wait);
        sum_tail_overhead_ns += t_over as u128;
        max_tail_overhead_ns = max_tail_overhead_ns.max(t_over);
    }
    let replay_timing = if !queue_delays.is_empty() {
        queue_delays.sort_unstable();
        let n = queue_delays.len();
        let p99_idx = ((n as f64 * 0.99).ceil() as usize).saturating_sub(1).min(n - 1);
        Some(ReplayTimingSummaryDto {
            slices: n as u64,
            avg_queue_delay_ms: (sum_queue_delay_ns as f64) / (n as f64) / 1_000_000.0,
            p99_queue_delay_ms: (queue_delays[p99_idx] as f64) / 1_000_000.0,
            max_queue_delay_ms: (max_queue_delay_ns as f64) / 1_000_000.0,
            total_lock_wait_ms: (total_lock_wait_ns as f64) / 1_000_000.0,
            max_lock_wait_ms: (max_lock_wait_ns as f64) / 1_000_000.0,
            avg_tail_overhead_ms: (sum_tail_overhead_ns as f64) / (n as f64) / 1_000_000.0,
            max_tail_overhead_ms: (max_tail_overhead_ns as f64) / 1_000_000.0,
        })
    } else {
        None
    };

    let mut present_count = 0u64;
    let mut swap_count = 0u64;
    let mut sum_swap_ns = 0u128;
    let mut max_swap_ns = 0i64;
    let mut pump_count = 0u64;
    let mut sum_pump_ns = 0u128;
    let mut max_pump_ns = 0i64;
    for p in &rec.present_timings {
        if window_overlap_opt(win, p.start_ns, p.end_ns).is_none() {
            continue;
        }
        present_count = present_count.saturating_add(1);
        if p.swap_buffers_ns >= 0 {
            swap_count = swap_count.saturating_add(1);
            sum_swap_ns += p.swap_buffers_ns as u128;
            max_swap_ns = max_swap_ns.max(p.swap_buffers_ns);
        }
        if p.pump_events_ns >= 0 {
            pump_count = pump_count.saturating_add(1);
            sum_pump_ns += p.pump_events_ns as u128;
            max_pump_ns = max_pump_ns.max(p.pump_events_ns);
        }
    }
    let present_timing = (present_count > 0).then(|| PresentTimingSummaryDto {
        presents: present_count,
        avg_swap_buffers_ms: (swap_count > 0)
            .then(|| (sum_swap_ns as f64) / (swap_count as f64) / 1_000_000.0),
        max_swap_buffers_ms: (swap_count > 0).then(|| (max_swap_ns as f64) / 1_000_000.0),
        avg_pump_events_ms: (pump_count > 0)
            .then(|| (sum_pump_ns as f64) / (pump_count as f64) / 1_000_000.0),
        max_pump_events_ms: (pump_count > 0).then(|| (max_pump_ns as f64) / 1_000_000.0),
    });

    let mut lifecycle_events = 0u64;
    let mut by_action: BTreeMap<String, u64> = BTreeMap::new();
    for ev in &rec.shared_context_events {
        if window_overlap_opt(win, ev.start_ns, ev.end_ns).is_none() {
            continue;
        }
        lifecycle_events = lifecycle_events.saturating_add(1);
        *by_action.entry(ev.action.clone()).or_insert(0) += 1;
    }
    let mut slow_aux_sync_count = 0u64;
    let mut total_aux_sync_ns = 0u128;
    let mut max_aux_sync_ns = 0i64;
    let mut total_aux_lock_wait_ns = 0u128;
    let mut by_operation: BTreeMap<String, u64> = BTreeMap::new();
    for ev in &rec.aux_gl_sync_events {
        if window_overlap_opt(win, ev.start_ns, ev.end_ns).is_none() {
            continue;
        }
        slow_aux_sync_count = slow_aux_sync_count.saturating_add(1);
        total_aux_sync_ns += ev.duration_ns.max(0) as u128;
        max_aux_sync_ns = max_aux_sync_ns.max(ev.duration_ns);
        total_aux_lock_wait_ns += ev.lock_wait_ns.max(0) as u128;
        *by_operation.entry(ev.operation.clone()).or_insert(0) += 1;
    }
    let shared_context = (lifecycle_events > 0 || slow_aux_sync_count > 0).then(|| {
        SharedContextSummaryDto {
            lifecycle_events,
            by_action,
            slow_aux_sync_count,
            total_aux_sync_ms: (total_aux_sync_ns as f64) / 1_000_000.0,
            max_aux_sync_ms: (max_aux_sync_ns as f64) / 1_000_000.0,
            total_aux_lock_wait_ms: (total_aux_lock_wait_ns as f64) / 1_000_000.0,
            by_operation,
        }
    });

    let coverage = if submissions > 0
        || replay_timing.is_some()
        || present_timing.is_some()
        || shared_context.is_some()
    {
        Coverage::Complete
    } else {
        Coverage::Unavailable
    };
    let mut limitations = vec!["NO_GPU_TIMING".to_owned()];
    if coverage == Coverage::Unavailable {
        limitations.push("NO_RENDER_STATS".to_owned());
    }

    RenderStatsResponse {
        schema_version: QUERY_SCHEMA_VERSION,
        evidence_kind: EvidenceKind::Measured,
        coverage,
        submissions,
        draws,
        batches,
        uploaded_bytes: uploaded.to_string(),
        wraps,
        fences_created: fences,
        fence_wait_ns: fence_wait_ns.to_string(),
        state_changes,
        blocking_calls,
        breaks_by_reason: breaks,
        top_blocking_sites: sites,
        replay_timing,
        present_timing,
        shared_context,
        limitations,
    }
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct StrideTagStatDto {
    pub tag: String,
    #[serde(rename = "batchCount")]
    pub batch_count: u64,
    #[serde(rename = "totalTasks")]
    pub total_tasks: u64,
    #[serde(rename = "totalDurationNs")]
    pub total_duration_ns: String,
    #[serde(rename = "avgDurationNs")]
    pub avg_duration_ns: u64,
    #[serde(rename = "maxDurationNs")]
    pub max_duration_ns: u64,
    #[serde(rename = "smallBatchCount")]
    pub small_batch_count: u64,
    #[serde(rename = "slowBatchCount")]
    pub slow_batch_count: u64,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct WorkerStatsResponse {
    #[serde(rename = "schemaVersion")]
    pub schema_version: u32,
    #[serde(rename = "evidenceKind")]
    pub evidence_kind: EvidenceKind,
    pub coverage: Coverage,
    #[serde(rename = "dataSource")]
    pub data_source: String,
    #[serde(rename = "batchCount")]
    pub batch_count: u64,
    #[serde(rename = "totalTasks")]
    pub total_tasks: u64,
    #[serde(rename = "totalBatchSpanNs")]
    pub total_batch_span_ns: String,
    #[serde(rename = "smallBatchCount")]
    pub small_batch_count: u64,
    #[serde(rename = "slowBatchCount")]
    pub slow_batch_count: u64,
    #[serde(rename = "slowBatchThresholdNs")]
    pub slow_batch_threshold_ns: Option<u64>,
    #[serde(rename = "sliceCount")]
    pub slice_count: u64,
    #[serde(rename = "callerSliceWork")]
    pub caller_slice_work: u64,
    #[serde(rename = "workerSliceWork")]
    pub worker_slice_work: u64,
    #[serde(rename = "byTag")]
    pub by_tag: Vec<StrideTagStatDto>,
    pub limitations: Vec<String>,
}

const SMALL_BATCH_TASK_THRESHOLD: i32 = 4;

fn parse_jfr_duration_ns(raw: &str) -> Option<u64> {
    let trimmed = raw.trim();
    if trimmed.is_empty() {
        return None;
    }
    let (num_str, mult): (&str, f64) = if let Some(s) = trimmed.strip_suffix("ns") {
        (s.trim(), 1.0)
    } else if let Some(s) = trimmed.strip_suffix("us") {
        (s.trim(), 1_000.0)
    } else if let Some(s) = trimmed.strip_suffix("µs") {
        (s.trim(), 1_000.0)
    } else if let Some(s) = trimmed.strip_suffix("μs") {
        (s.trim(), 1_000.0)
    } else if let Some(s) = trimmed.strip_suffix("ms") {
        (s.trim(), 1_000_000.0)
    } else if let Some(s) = trimmed.strip_suffix('s') {
        (s.trim(), 1_000_000_000.0)
    } else if let Some(s) = trimmed.strip_suffix('m') {
        (s.trim(), 60_000_000_000.0)
    } else if let Some(s) = trimmed.strip_suffix('h') {
        (s.trim(), 3_600_000_000_000.0)
    } else {
        (trimmed, 1.0)
    };
    let val = num_str.parse::<f64>().ok()?;
    if !val.is_finite() || val < 0.0 {
        return None;
    }
    Some((val * mult).round() as u64)
}

pub fn stride_batch_threshold_ns(rec: &Recording) -> Option<u64> {
    let mut found: Option<u64> = None;
    for s in &rec.active_settings {
        if s.event_name == "stride.Batch" && s.setting_name == "threshold" {
            if let Some(ns) = parse_jfr_duration_ns(&s.value) {
                found = Some(match found {
                    Some(prev) => prev.max(ns),
                    None => ns,
                });
            }
        }
    }
    found
}

#[derive(Default)]
struct StrideTagAcc {
    batch_count: u64,
    total_tasks: u64,
    total_duration_ns: u64,
    max_duration_ns: u64,
    small_batch_count: u64,
    slow_batch_count: u64,
}

fn normalize_stride_tag(raw: &str) -> &str {
    if raw.is_empty() || raw == "COMPLETED" || raw == "FAILED" || raw == "RECOVERED_RERUN" {
        "untagged"
    } else {
        raw
    }
}

pub fn execute_worker_stats(rec: &Recording, window: Option<TimeWindow>) -> WorkerStatsResponse {
    let win = window.unwrap_or_else(|| full_recording_window(rec));
    let threshold_ns = stride_batch_threshold_ns(rec);

    let mut summary_by_tag: BTreeMap<String, StrideTagAcc> = BTreeMap::new();
    let mut summary_batches = 0u64;
    let mut summary_tasks = 0u64;
    let mut summary_duration_ns = 0u64;
    let mut summary_small_batches = 0u64;

    for sm in &rec.stride_summaries {
        if sm.time_ns < win.start_ns || sm.time_ns >= win.end_ns {
            continue;
        }
        let bc = sm.batch_count.max(0) as u64;
        let tasks = sm.total_tasks.max(0) as u64;
        let dur = sm.total_duration_ns.max(0) as u64;
        let max_dur = sm.max_duration_ns.max(0) as u64;
        let small = sm.small_batch_count.max(0) as u64;
        summary_batches = summary_batches.saturating_add(bc);
        summary_tasks = summary_tasks.saturating_add(tasks);
        summary_duration_ns = summary_duration_ns.saturating_add(dur);
        summary_small_batches = summary_small_batches.saturating_add(small);

        let tag = normalize_stride_tag(rec.strings.get(sm.tag));
        let entry = summary_by_tag.entry(tag.to_owned()).or_default();
        entry.batch_count = entry.batch_count.saturating_add(bc);
        entry.total_tasks = entry.total_tasks.saturating_add(tasks);
        entry.total_duration_ns = entry.total_duration_ns.saturating_add(dur);
        entry.max_duration_ns = entry.max_duration_ns.max(max_dur);
        entry.small_batch_count = entry.small_batch_count.saturating_add(small);
    }

    let mut span_by_tag: BTreeMap<String, StrideTagAcc> = BTreeMap::new();
    let mut span_batches = 0u64;
    let mut span_tasks = 0u64;
    let mut span_duration_ns = 0u64;
    let mut span_small_batches = 0u64;
    let mut slice_count = 0u64;
    let mut caller_work = 0u64;
    let mut worker_work = 0u64;

    for sp in &rec.spans {
        if window_overlap_opt(win, sp.start_ns, sp.end_ns).is_none() {
            continue;
        }
        match sp.kind {
            SpanKind::StrideBatch => {
                let dur = sp.end_ns.saturating_sub(sp.start_ns).max(0) as u64;
                let tasks = sp.count.max(0) as u64;
                let small = if sp.count <= SMALL_BATCH_TASK_THRESHOLD { 1 } else { 0 };
                span_batches = span_batches.saturating_add(1);
                span_tasks = span_tasks.saturating_add(tasks);
                span_duration_ns = span_duration_ns.saturating_add(dur);
                span_small_batches = span_small_batches.saturating_add(small);

                let tag = normalize_stride_tag(rec.strings.get(sp.label));
                let entry = span_by_tag.entry(tag.to_owned()).or_default();
                entry.batch_count = entry.batch_count.saturating_add(1);
                entry.total_tasks = entry.total_tasks.saturating_add(tasks);
                entry.total_duration_ns = entry.total_duration_ns.saturating_add(dur);
                entry.max_duration_ns = entry.max_duration_ns.max(dur);
                entry.small_batch_count = entry.small_batch_count.saturating_add(small);
                entry.slow_batch_count = entry.slow_batch_count.saturating_add(1);
            }
            SpanKind::StrideSlice => {
                slice_count = slice_count.saturating_add(1);
                let w = sp.count.max(0) as u64;
                if rec.strings.get(sp.label) == "CALLER" {
                    caller_work = caller_work.saturating_add(w);
                } else {
                    worker_work = worker_work.saturating_add(w);
                }
            }
            _ => {}
        }
    }

    let mut limitations = Vec::new();
    let (data_source, coverage, batch_count, total_tasks, total_span_ns, small_batch_count, tag_map) =
        if summary_batches > 0 {
            for (tag, span_acc) in &span_by_tag {
                let entry = summary_by_tag.entry(tag.clone()).or_default();
                entry.slow_batch_count = entry.slow_batch_count.saturating_add(span_acc.slow_batch_count);
                entry.max_duration_ns = entry.max_duration_ns.max(span_acc.max_duration_ns);
            }
            (
                "summary".to_owned(),
                Coverage::Complete,
                summary_batches,
                summary_tasks,
                summary_duration_ns,
                summary_small_batches,
                summary_by_tag,
            )
        } else if span_batches > 0 {
            let cov = if threshold_ns.is_some_and(|v| v > 0) {
                limitations.push("THRESHOLD_FILTERED".to_owned());
                Coverage::Partial
            } else {
                Coverage::Complete
            };
            (
                "batch_spans".to_owned(),
                cov,
                span_batches,
                span_tasks,
                span_duration_ns,
                span_small_batches,
                span_by_tag,
            )
        } else {
            limitations.push("NO_WORKER_STATS".to_owned());
            (
                "none".to_owned(),
                Coverage::Unavailable,
                0,
                0,
                0,
                0,
                BTreeMap::new(),
            )
        };

    let mut by_tag: Vec<StrideTagStatDto> = tag_map
        .into_iter()
        .map(|(tag, acc)| {
            let avg = if acc.batch_count > 0 {
                acc.total_duration_ns / acc.batch_count
            } else {
                0
            };
            StrideTagStatDto {
                tag,
                batch_count: acc.batch_count,
                total_tasks: acc.total_tasks,
                total_duration_ns: acc.total_duration_ns.to_string(),
                avg_duration_ns: avg,
                max_duration_ns: acc.max_duration_ns,
                small_batch_count: acc.small_batch_count,
                slow_batch_count: acc.slow_batch_count,
            }
        })
        .collect();
    by_tag.sort_by(|a, b| {
        let a_dur = a.total_duration_ns.parse::<u64>().unwrap_or(0);
        let b_dur = b.total_duration_ns.parse::<u64>().unwrap_or(0);
        b_dur
            .cmp(&a_dur)
            .then_with(|| b.batch_count.cmp(&a.batch_count))
            .then_with(|| a.tag.cmp(&b.tag))
    });

    WorkerStatsResponse {
        schema_version: QUERY_SCHEMA_VERSION,
        evidence_kind: EvidenceKind::Measured,
        coverage,
        data_source,
        batch_count,
        total_tasks,
        total_batch_span_ns: total_span_ns.to_string(),
        small_batch_count,
        slow_batch_count: span_batches,
        slow_batch_threshold_ns: threshold_ns,
        slice_count,
        caller_slice_work: caller_work,
        worker_slice_work: worker_work,
        by_tag,
        limitations,
    }
}

#[allow(clippy::too_many_arguments)]
pub fn execute_compare(
    before: &Recording,
    after: &Recording,
    before_resolver: &dyn SymbolResolver,
    after_resolver: &dyn SymbolResolver,
    mode: SymbolDisplayMode,
    before_win: Option<TimeWindow>,
    after_win: Option<TimeWindow>,
    before_threads: Option<&HashSet<ThreadId>>,
    after_threads: Option<&HashSet<ThreadId>>,
    event_kind: impl Into<SampleSource>,
    metric: HotspotMetric,
    group_by_subsystem: bool,
    limit: usize,
) -> CompareResult {
    compare_hotspots(
        before,
        after,
        before_resolver,
        after_resolver,
        mode,
        before_win.unwrap_or_else(|| full_recording_window(before)),
        after_win.unwrap_or_else(|| full_recording_window(after)),
        before_threads,
        after_threads,
        event_kind,
        metric,
        group_by_subsystem,
        limit,
    )
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct StageSpanDto {
    pub kind: String,
    pub stage: String,
    pub detail: String,
    #[serde(rename = "phaseId")]
    pub phase_id: String,
    #[serde(rename = "startNs")]
    pub start_ns: String,
    #[serde(rename = "endNs")]
    pub end_ns: String,
    #[serde(rename = "durationMs")]
    pub duration_ms: f64,
    #[serde(rename = "threadId")]
    pub thread_id: String,
    #[serde(rename = "itemCount")]
    pub item_count: i32,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct PhaseMarkerDto {
    #[serde(rename = "timeNs")]
    pub time_ns: String,
    #[serde(rename = "phaseId")]
    pub phase_id: String,
    #[serde(rename = "parentPhaseId")]
    pub parent_phase_id: String,
    pub kind: String,
    pub boundary: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct TexturePrepStatsDto {
    pub time_ns: String,
    pub phase_id: String,
    pub trigger: String,
    pub budget_bytes: String,
    pub peak_ready_bytes: String,
    pub current_ready_bytes: String,
    pub prepared_deferred: i32,
    pub prepared_ready: i32,
    pub prepared_ready_bytes: String,
    pub dropped_before_decode: i32,
    pub dropped_before_decode_bytes: String,
    pub dropped_after_decode: i32,
    pub dropped_after_decode_bytes: String,
    pub consumed_ready_hit: i32,
    pub consumed_ready_bytes: String,
    pub consumed_deferred: i32,
    pub consumed_redecode_eager: i32,
    pub consumed_redecode_compressed: i32,
    pub foreground_claimed: i32,
    pub unconsumed_cleared: i32,
    pub unconsumed_cleared_bytes: String,
    pub top_dropped_prefixes: String,
    pub top_redecoded_prefixes: String,
    pub top_unconsumed_prefixes: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct StagesResponse {
    #[serde(rename = "schemaVersion")]
    pub schema_version: u32,
    #[serde(rename = "evidenceKind")]
    pub evidence_kind: EvidenceKind,
    pub coverage: Coverage,
    pub stages: Vec<StageSpanDto>,
    pub phases: Vec<PhaseMarkerDto>,
    #[serde(rename = "texturePrepStats", default, skip_serializing_if = "Vec::is_empty")]
    pub texture_prep_stats: Vec<TexturePrepStatsDto>,
    pub limitations: Vec<String>,
}

pub fn execute_stages(rec: &Recording, window: Option<TimeWindow>) -> StagesResponse {
    let win = window.unwrap_or_else(|| full_recording_window(rec));
    let mut stages = Vec::new();
    for sp in &rec.spans {
        let kind_str = match sp.kind {
            SpanKind::SsoLoadStage => "load",
            SpanKind::SsoSaveStage => "save",
            _ => continue,
        };
        if window_overlap_opt(win, sp.start_ns, sp.end_ns).is_none() {
            continue;
        }
        let dur_ms = (sp.end_ns.saturating_sub(sp.start_ns).max(0) as f64) / 1_000_000.0;
        stages.push(StageSpanDto {
            kind: kind_str.to_owned(),
            stage: rec.strings.get(sp.label).to_owned(),
            detail: rec.strings.get(sp.detail).to_owned(),
            phase_id: sp.primary_id.to_string(),
            start_ns: sp.start_ns.to_string(),
            end_ns: sp.end_ns.to_string(),
            duration_ms: dur_ms,
            thread_id: format!("t{}", sp.thread_id),
            item_count: sp.count,
        });
    }
    stages.sort_by(|a, b| {
        let sa = a.start_ns.parse::<i64>().unwrap_or(0);
        let sb = b.start_ns.parse::<i64>().unwrap_or(0);
        let ea = a.end_ns.parse::<i64>().unwrap_or(0);
        let eb = b.end_ns.parse::<i64>().unwrap_or(0);
        sa.cmp(&sb)
            .then_with(|| ea.cmp(&eb))
            .then_with(|| a.stage.cmp(&b.stage))
    });

    let mut phases: Vec<PhaseMarkerDto> = rec
        .phases
        .iter()
        .filter(|p| win.contains_point(p.time_ns))
        .map(|p| PhaseMarkerDto {
            time_ns: p.time_ns.to_string(),
            phase_id: p.phase_id.to_string(),
            parent_phase_id: p.parent_phase_id.to_string(),
            kind: p.kind.clone(),
            boundary: p.boundary.clone(),
        })
        .collect();
    phases.sort_by(|a, b| {
        let ta = a.time_ns.parse::<i64>().unwrap_or(0);
        let tb = b.time_ns.parse::<i64>().unwrap_or(0);
        let pa = a.phase_id.parse::<i64>().unwrap_or(0);
        let pb = b.phase_id.parse::<i64>().unwrap_or(0);
        ta.cmp(&tb).then_with(|| pa.cmp(&pb))
    });

    let texture_prep_stats: Vec<TexturePrepStatsDto> = rec
        .texture_prep_stats
        .iter()
        .filter(|t| win.contains_point(t.time_ns))
        .map(|t| TexturePrepStatsDto {
            time_ns: t.time_ns.to_string(),
            phase_id: t.phase_id.to_string(),
            trigger: t.trigger.clone(),
            budget_bytes: t.budget_bytes.to_string(),
            peak_ready_bytes: t.peak_ready_bytes.to_string(),
            current_ready_bytes: t.current_ready_bytes.to_string(),
            prepared_deferred: t.prepared_deferred,
            prepared_ready: t.prepared_ready,
            prepared_ready_bytes: t.prepared_ready_bytes.to_string(),
            dropped_before_decode: t.dropped_before_decode,
            dropped_before_decode_bytes: t.dropped_before_decode_bytes.to_string(),
            dropped_after_decode: t.dropped_after_decode,
            dropped_after_decode_bytes: t.dropped_after_decode_bytes.to_string(),
            consumed_ready_hit: t.consumed_ready_hit,
            consumed_ready_bytes: t.consumed_ready_bytes.to_string(),
            consumed_deferred: t.consumed_deferred,
            consumed_redecode_eager: t.consumed_redecode_eager,
            consumed_redecode_compressed: t.consumed_redecode_compressed,
            foreground_claimed: t.foreground_claimed,
            unconsumed_cleared: t.unconsumed_cleared,
            unconsumed_cleared_bytes: t.unconsumed_cleared_bytes.to_string(),
            top_dropped_prefixes: t.top_dropped_prefixes.clone(),
            top_redecoded_prefixes: t.top_redecoded_prefixes.clone(),
            top_unconsumed_prefixes: t.top_unconsumed_prefixes.clone(),
        })
        .collect();

    let coverage = if !stages.is_empty() || !phases.is_empty() || !texture_prep_stats.is_empty() {
        Coverage::Complete
    } else {
        Coverage::Unavailable
    };
    let limitations = if coverage == Coverage::Unavailable {
        vec!["NO_STAGE_EVENTS".to_owned()]
    } else {
        Vec::new()
    };

    StagesResponse {
        schema_version: QUERY_SCHEMA_VERSION,
        evidence_kind: EvidenceKind::Measured,
        coverage,
        stages,
        phases,
        texture_prep_stats,
        limitations,
    }
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct MemoryPointDto {
    #[serde(rename = "timeNs")]
    pub time_ns: String,
    #[serde(rename = "frameId")]
    pub frame_id: String,
    #[serde(rename = "directUsedBytes")]
    pub direct_used_bytes: String,
    #[serde(rename = "directCount")]
    pub direct_count: String,
    #[serde(rename = "ringAllocatedBytes")]
    pub ring_allocated_bytes: String,
    #[serde(rename = "ringPeakBytes")]
    pub ring_peak_bytes: String,
    #[serde(rename = "texResidentBytes")]
    pub tex_resident_bytes: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct MemoryStatsResponse {
    #[serde(rename = "schemaVersion")]
    pub schema_version: u32,
    #[serde(rename = "evidenceKind")]
    pub evidence_kind: EvidenceKind,
    pub coverage: Coverage,
    #[serde(rename = "maxDirectUsedBytes")]
    pub max_direct_used_bytes: String,
    #[serde(rename = "maxRingPeakBytes")]
    pub max_ring_peak_bytes: String,
    #[serde(rename = "maxTexResidentBytes")]
    pub max_tex_resident_bytes: String,
    pub points: Vec<MemoryPointDto>,
    pub limitations: Vec<String>,
}

pub fn execute_memory_stats(rec: &Recording, window: Option<TimeWindow>) -> MemoryStatsResponse {
    let win = window.unwrap_or_else(|| full_recording_window(rec));
    let mut max_direct = 0i64;
    let mut max_ring = 0i64;
    let mut max_tex = 0i64;
    let mut points = Vec::new();
    for m in &rec.memory_stats {
        if !win.contains_point(m.time_ns) {
            continue;
        }
        max_direct = max_direct.max(m.direct_used_bytes);
        max_ring = max_ring.max(m.ring_peak_bytes);
        max_tex = max_tex.max(m.tex_resident_bytes);
        points.push(MemoryPointDto {
            time_ns: m.time_ns.to_string(),
            frame_id: m.frame_id.to_string(),
            direct_used_bytes: m.direct_used_bytes.to_string(),
            direct_count: m.direct_count.to_string(),
            ring_allocated_bytes: m.ring_allocated_bytes.to_string(),
            ring_peak_bytes: m.ring_peak_bytes.to_string(),
            tex_resident_bytes: m.tex_resident_bytes.to_string(),
        });
    }
    points.sort_by(|a, b| {
        let ta = a.time_ns.parse::<i64>().unwrap_or(0);
        let tb = b.time_ns.parse::<i64>().unwrap_or(0);
        let fa = a.frame_id.parse::<i64>().unwrap_or(0);
        let fb = b.frame_id.parse::<i64>().unwrap_or(0);
        ta.cmp(&tb).then_with(|| fa.cmp(&fb))
    });
    let coverage = if !points.is_empty() {
        Coverage::Complete
    } else {
        Coverage::Unavailable
    };
    let limitations = if coverage == Coverage::Unavailable {
        vec!["NO_MEMORY_STATS".to_owned()]
    } else {
        Vec::new()
    };
    MemoryStatsResponse {
        schema_version: QUERY_SCHEMA_VERSION,
        evidence_kind: EvidenceKind::Measured,
        coverage,
        max_direct_used_bytes: max_direct.to_string(),
        max_ring_peak_bytes: max_ring.to_string(),
        max_tex_resident_bytes: max_tex.to_string(),
        points,
        limitations,
    }
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct SystemCpuPointDto {
    pub time_ns: String,
    pub machine_pct: f64,
    pub process_pct: f64,
    pub jvm_user_pct: f64,
    pub jvm_system_pct: f64,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct SystemMemoryPointDto {
    pub time_ns: String,
    pub system_used_bytes: Option<String>,
    pub system_total_bytes: Option<String>,
    pub system_pct: Option<f64>,
    pub process_rss_bytes: Option<String>,
    pub process_pct: Option<f64>,
    pub heap_used_bytes: Option<String>,
    pub heap_committed_bytes: Option<String>,
    pub heap_max_bytes: Option<String>,
    pub heap_pct: Option<f64>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct MemorySnapshotDto {
    pub time_ns: String,
    pub heap: bool,
    /// No name denotes the JVM total for this memory type.
    pub name: Option<String>,
    pub used_bytes: String,
    pub committed_bytes: Option<String>,
    pub max_bytes: Option<String>,
    pub after_gc_used_bytes: Option<String>,
    pub after_gc_time_ns: Option<String>,
    pub after_gc_id: Option<u32>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct SystemStatsSummaryDto {
    pub avg_machine_cpu_pct: Option<f64>,
    pub max_machine_cpu_pct: Option<f64>,
    pub avg_process_cpu_pct: Option<f64>,
    pub max_process_cpu_pct: Option<f64>,
    pub avg_system_ram_pct: Option<f64>,
    pub max_system_ram_pct: Option<f64>,
    pub max_process_rss_bytes: Option<String>,
    pub max_process_ram_pct: Option<f64>,
    pub max_heap_used_bytes: Option<String>,
    pub max_heap_pct: Option<f64>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct SystemStatsResponse {
    pub schema_version: u32,
    pub evidence_kind: EvidenceKind,
    pub coverage: Coverage,
    pub window: WindowDto,
    pub cpu_info: Option<CpuInfoMetadata>,
    pub physical_total_bytes: Option<String>,
    pub heap_max_bytes: Option<String>,
    pub cpu_points: Vec<SystemCpuPointDto>,
    pub memory_points: Vec<SystemMemoryPointDto>,
    pub memory_snapshots: Vec<MemorySnapshotDto>,
    pub summary: SystemStatsSummaryDto,
    pub limitations: Vec<String>,
}

pub fn execute_system_stats(rec: &Recording, window: Option<TimeWindow>) -> SystemStatsResponse {
    let win = window.unwrap_or_else(|| full_recording_window(rec));
    let mut cpu_points = Vec::new();
    let mut machine_sum = 0.0f64;
    let mut machine_max = 0.0f64;
    let mut process_sum = 0.0f64;
    let mut process_max = 0.0f64;
    for c in &rec.cpu_loads {
        if !win.contains_point(c.time_ns) {
            continue;
        }
        if !c.jvm_user.is_finite()
            || !c.jvm_system.is_finite()
            || !c.machine_total.is_finite()
            || c.jvm_user < 0.0
            || c.jvm_system < 0.0
            || c.machine_total < 0.0
        {
            continue;
        }
        let jvm_user = (c.jvm_user as f64).clamp(0.0, 1.0);
        let jvm_sys = (c.jvm_system as f64).clamp(0.0, 1.0);
        let process = (jvm_user + jvm_sys).clamp(0.0, 1.0);
        let machine = (c.machine_total as f64).clamp(0.0, 1.0);
        machine_sum += machine;
        machine_max = machine_max.max(machine);
        process_sum += process;
        process_max = process_max.max(process);
        cpu_points.push(SystemCpuPointDto {
            time_ns: c.time_ns.to_string(),
            machine_pct: machine,
            process_pct: process,
            jvm_user_pct: jvm_user,
            jvm_system_pct: jvm_sys,
        });
    }

    let physical_total = rec
        .physical_memories
        .iter()
        .map(|m| m.total_bytes)
        .find(|&v| v > 0);
    let periodic_heap = rec.heap_usages.iter().any(|h| win.contains_point(h.time_ns));
    let heap_source = if periodic_heap {
        &rec.heap_usages
    } else {
        &rec.gc_heap_summaries
    };
    let heap_max = rec.heap_max_bytes.or_else(|| {
        heap_source
            .iter()
            .map(|h| h.max_bytes)
            .find(|&v| v > 0)
    });

    // 分池快照与整堆事件独立采集，保留各自的实际时刻。分池上限不能相加。
    let mut pools = BTreeMap::new();
    for pool in &rec.memory_pools {
        if win.contains_point(pool.time_ns) {
            pools.insert((pool.heap, pool.name), pool);
        }
    }
    let mut memory_snapshots = Vec::with_capacity(pools.len() + 1);
    let gc_in_window = rec.gc_heap_summaries.iter().rev().filter(|h| win.contains_point(h.time_ns));
    let last_gc = gc_in_window.clone().find(|h| h.after_gc_id.is_some());
    let last_heap = rec.heap_usages.iter().rev().find(|h| win.contains_point(h.time_ns));
    if let Some(h) = last_heap.into_iter().chain(gc_in_window.take(1)).max_by_key(|h| h.time_ns) {
        memory_snapshots.push(MemorySnapshotDto {
            time_ns: h.time_ns.to_string(),
            heap: true,
            name: None,
            used_bytes: h.used_bytes.to_string(),
            committed_bytes: (h.committed_bytes >= 0).then(|| h.committed_bytes.to_string()),
            max_bytes: (h.max_bytes > 0).then_some(h.max_bytes).or(heap_max).map(|v| v.to_string()),
            after_gc_used_bytes: last_gc.map(|g| g.used_bytes.to_string()),
            after_gc_time_ns: last_gc.map(|g| g.time_ns.to_string()),
            after_gc_id: last_gc.and_then(|g| g.after_gc_id),
        });
    }
    for pool in pools.into_values() {
        let name = rec.strings.get(pool.name);
        memory_snapshots.push(MemorySnapshotDto {
            time_ns: pool.time_ns.to_string(),
            heap: pool.heap,
            name: (!name.is_empty()).then(|| name.to_owned()),
            used_bytes: pool.used_bytes.to_string(),
            committed_bytes: (pool.committed_bytes >= 0).then(|| pool.committed_bytes.to_string()),
            max_bytes: (pool.max_bytes > 0).then(|| pool.max_bytes.to_string()),
            after_gc_used_bytes: (pool.after_gc_used_bytes >= 0).then(|| pool.after_gc_used_bytes.to_string()),
            after_gc_time_ns: None,
            after_gc_id: None,
        });
    }

    // 按时间戳做 250ms 窗口聚类，把同周期触发的三类内存事件合并到同一采样点，
    // 既避免整秒边界几毫秒抖动导致的断线，也不会把同一秒内多次 GC 摘要静默覆盖。
    #[derive(Clone, Copy)]
    enum MemEvent {
        Physical { used: Option<i64>, total: i64 },
        Rss { size: i64 },
        Heap { used: i64, committed: i64, max: Option<i64> },
    }
    let mut events: Vec<(i64, MemEvent)> = Vec::new();
    for m in &rec.physical_memories {
        if !win.contains_point(m.time_ns) || m.total_bytes <= 0 {
            continue;
        }
        events.push((
            m.time_ns,
            MemEvent::Physical {
                used: (m.used_bytes >= 0).then_some(m.used_bytes),
                total: m.total_bytes,
            },
        ));
    }
    for r in &rec.process_rss {
        if !win.contains_point(r.time_ns) || r.size_bytes <= 0 {
            continue;
        }
        events.push((r.time_ns, MemEvent::Rss { size: r.size_bytes }));
    }
    for h in heap_source {
        if !win.contains_point(h.time_ns) || h.used_bytes < 0 {
            continue;
        }
        events.push((
            h.time_ns,
            MemEvent::Heap {
                used: h.used_bytes,
                committed: h.committed_bytes,
                max: (h.max_bytes > 0).then_some(h.max_bytes),
            },
        ));
    }
    events.sort_by_key(|(t, _)| *t);

    struct MemCluster {
        time_ns: i64,
        sys_used: Option<i64>,
        sys_total: Option<i64>,
        has_physical: bool,
        rss: Option<i64>,
        heap_used: Option<i64>,
        heap_committed: Option<i64>,
        heap_max: Option<i64>,
    }
    const MERGE_WINDOW_NS: i64 = 250_000_000;
    let mut clusters: Vec<MemCluster> = Vec::new();
    for (time_ns, ev) in events {
        let can_merge = clusters.last().is_some_and(|c| {
            time_ns.saturating_sub(c.time_ns) <= MERGE_WINDOW_NS
                && match ev {
                    MemEvent::Physical { .. } => !c.has_physical,
                    MemEvent::Rss { .. } => c.rss.is_none(),
                    MemEvent::Heap { .. } => c.heap_used.is_none(),
                }
        });
        let target = if can_merge {
            clusters.last_mut().unwrap()
        } else {
            clusters.push(MemCluster {
                time_ns,
                sys_used: None,
                sys_total: None,
                has_physical: false,
                rss: None,
                heap_used: None,
                heap_committed: None,
                heap_max: None,
            });
            clusters.last_mut().unwrap()
        };
        match ev {
            MemEvent::Physical { used, total } => {
                target.has_physical = true;
                target.sys_used = used;
                target.sys_total = Some(total);
            }
            MemEvent::Rss { size } => {
                target.rss = Some(size);
            }
            MemEvent::Heap {
                used,
                committed,
                max,
            } => {
                target.heap_used = Some(used);
                target.heap_committed = (committed >= 0).then_some(committed);
                target.heap_max = max;
            }
        }
    }

    let mut memory_points = Vec::with_capacity(clusters.len());
    let mut sys_ram_sum = 0.0f64;
    let mut sys_ram_n = 0u64;
    let mut sys_ram_max = None::<f64>;
    let mut rss_max = None::<i64>;
    let mut proc_ram_max = None::<f64>;
    let mut heap_used_max = None::<i64>;
    let mut heap_pct_max = None::<f64>;
    for b in clusters {
        let time_ns = b.time_ns;
        let sys_total = b.sys_total.or(physical_total).filter(|&v| v > 0);
        let sys_pct = match (b.sys_used, sys_total) {
            (Some(u), Some(t)) if t > 0 => Some((u as f64 / t as f64).clamp(0.0, 1.0)),
            _ => None,
        };
        let proc_pct = match (b.rss, sys_total) {
            (Some(r), Some(t)) if t > 0 => Some((r as f64 / t as f64).clamp(0.0, 1.0)),
            _ => None,
        };
        let eff_heap_max = b.heap_max.or(heap_max).filter(|&v| v > 0);
        let heap_pct = match (b.heap_used, eff_heap_max) {
            (Some(u), Some(m)) if m > 0 => Some((u as f64 / m as f64).clamp(0.0, 1.0)),
            _ => None,
        };
        if let Some(p) = sys_pct {
            sys_ram_sum += p;
            sys_ram_n += 1;
            sys_ram_max = Some(sys_ram_max.map_or(p, |cur| cur.max(p)));
        }
        if let Some(r) = b.rss {
            rss_max = Some(rss_max.map_or(r, |cur| cur.max(r)));
        }
        if let Some(p) = proc_pct {
            proc_ram_max = Some(proc_ram_max.map_or(p, |cur| cur.max(p)));
        }
        if let Some(u) = b.heap_used {
            heap_used_max = Some(heap_used_max.map_or(u, |cur| cur.max(u)));
        }
        if let Some(p) = heap_pct {
            heap_pct_max = Some(heap_pct_max.map_or(p, |cur| cur.max(p)));
        }
        memory_points.push(SystemMemoryPointDto {
            time_ns: time_ns.to_string(),
            system_used_bytes: b.sys_used.map(|v| v.to_string()),
            system_total_bytes: sys_total.map(|v| v.to_string()),
            system_pct: sys_pct,
            process_rss_bytes: b.rss.map(|v| v.to_string()),
            process_pct: proc_pct,
            heap_used_bytes: b.heap_used.map(|v| v.to_string()),
            heap_committed_bytes: b.heap_committed.map(|v| v.to_string()),
            heap_max_bytes: eff_heap_max.map(|v| v.to_string()),
            heap_pct,
        });
    }

    let has_cpu = !cpu_points.is_empty();
    let has_sys_ram = memory_points.iter().any(|p| p.system_pct.is_some());
    let has_proc_rss = memory_points.iter().any(|p| p.process_rss_bytes.is_some());
    let has_heap = memory_points.iter().any(|p| p.heap_used_bytes.is_some());
    let mut limitations = Vec::new();
    if !has_cpu {
        limitations.push("NO_CPU_LOAD".to_owned());
    }
    if !has_sys_ram {
        limitations.push("NO_PHYSICAL_MEMORY".to_owned());
    }
    if !has_proc_rss {
        limitations.push("NO_PROCESS_RSS".to_owned());
    }
    if !has_heap {
        limitations.push("NO_HEAP_USAGE".to_owned());
    }
    if !periodic_heap && has_heap {
        limitations.push("HEAP_FROM_GC_SUMMARY".to_owned());
    }

    let present_dims = usize::from(has_cpu)
        + usize::from(has_sys_ram)
        + usize::from(has_proc_rss)
        + usize::from(has_heap);
    let coverage = match present_dims {
        0 if !memory_snapshots.is_empty() => Coverage::Partial,
        0 => Coverage::Unavailable,
        4 => Coverage::Complete,
        _ => Coverage::Partial,
    };

    let cpu_n = cpu_points.len() as f64;
    SystemStatsResponse {
        schema_version: QUERY_SCHEMA_VERSION,
        evidence_kind: EvidenceKind::Measured,
        coverage,
        window: WindowDto::from_window(win),
        cpu_info: rec.cpu_info.clone(),
        physical_total_bytes: physical_total.map(|v| v.to_string()),
        heap_max_bytes: heap_max.map(|v| v.to_string()),
        cpu_points,
        memory_points,
        memory_snapshots,
        summary: SystemStatsSummaryDto {
            avg_machine_cpu_pct: has_cpu.then(|| machine_sum / cpu_n),
            max_machine_cpu_pct: has_cpu.then_some(machine_max),
            avg_process_cpu_pct: has_cpu.then(|| process_sum / cpu_n),
            max_process_cpu_pct: has_cpu.then_some(process_max),
            avg_system_ram_pct: (sys_ram_n > 0).then(|| sys_ram_sum / sys_ram_n as f64),
            max_system_ram_pct: sys_ram_max,
            max_process_rss_bytes: rss_max.map(|v| v.to_string()),
            max_process_ram_pct: proc_ram_max,
            max_heap_used_bytes: heap_used_max.map(|v| v.to_string()),
            max_heap_pct: heap_pct_max,
        },
        limitations,
    }
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct AttributionBucketDto {
    pub key: String,
    pub label: String,
    pub weight: String,
    pub share: f64,
    #[serde(rename = "topMethod")]
    pub top_method: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct AttributionResponse {
    #[serde(rename = "schemaVersion")]
    pub schema_version: u32,
    #[serde(rename = "evidenceKind")]
    pub evidence_kind: EvidenceKind,
    pub coverage: Coverage,
    pub unit: String,
    pub denominator: String,
    pub subsystems: Vec<AttributionBucketDto>,
    pub mods: Vec<AttributionBucketDto>,
    #[serde(rename = "modSourceCount")]
    pub mod_source_count: usize,
    pub limitations: Vec<String>,
}

#[allow(clippy::too_many_arguments)]
pub fn execute_attribution(
    rec: &Recording,
    resolver: &dyn SymbolResolver,
    mode: SymbolDisplayMode,
    window: Option<TimeWindow>,
    thread_filter: Option<&HashSet<ThreadId>>,
    event_kind: impl Into<SampleSource>,
    metric: HotspotMetric,
) -> AttributionResponse {
    let event_kind = event_kind.into();
    let win = window.unwrap_or_else(|| full_recording_window(rec));
    let (denom, stacks) =
        selected_stacks(rec, event_kind, win, thread_filter, |s| Some(s.stack_id));
    let mut method_cache: HashMap<MethodId, (String, String, String)> = HashMap::new();
    let mut sub_weights: BTreeMap<String, u64> = BTreeMap::new();
    let mut mod_weights: BTreeMap<String, u64> = BTreeMap::new();
    let mut sub_top: BTreeMap<String, HashMap<MethodId, u64>> = BTreeMap::new();
    let mut mod_top: BTreeMap<String, HashMap<MethodId, u64>> = BTreeMap::new();
    let mut seen_subs: HashSet<String> = HashSet::new();
    let mut seen_mods: HashSet<String> = HashSet::new();

    for (stack_id, weight) in stacks {
        // 单条样本内按去重后的子系统/模组集合各计一次权重，确保每项占比不超过 100%。
        seen_subs.clear();
        seen_mods.clear();
        let mut cur = stack_id;
        while let Some(node) = rec.stacks.node(cur) {
            let (sub, mod_key, _) = method_cache.entry(node.method).or_insert_with(|| {
                let r = resolver.resolve(rec, node.method, mode);
                (
                    r.subsystem,
                    r.mod_id.unwrap_or_else(|| "unattributed".to_owned()),
                    r.display,
                )
            });
            if metric == HotspotMetric::SelfWeight || seen_subs.insert(sub.clone()) {
                let sw = sub_weights.entry(sub.clone()).or_insert(0);
                *sw = sw.saturating_add(weight);
                let st = sub_top
                    .entry(sub.clone())
                    .or_default()
                    .entry(node.method)
                    .or_insert(0);
                *st = st.saturating_add(weight);
            }
            if metric == HotspotMetric::SelfWeight || seen_mods.insert(mod_key.clone()) {
                let mw = mod_weights.entry(mod_key.clone()).or_insert(0);
                *mw = mw.saturating_add(weight);
                let mt = mod_top
                    .entry(mod_key.clone())
                    .or_default()
                    .entry(node.method)
                    .or_insert(0);
                *mt = mt.saturating_add(weight);
            }
            if metric == HotspotMetric::SelfWeight {
                break;
            }
            cur = node.parent;
        }
    }

    let to_buckets = |weights: BTreeMap<String, u64>,
                      tops: BTreeMap<String, HashMap<MethodId, u64>>,
                      lookup_mod: bool| {
        let mut out: Vec<AttributionBucketDto> = weights
            .into_iter()
            .map(|(k, w)| {
                let top_sym = tops
                    .get(&k)
                    .and_then(|m| {
                        m.iter()
                            .max_by(|a, b| a.1.cmp(b.1).then_with(|| b.0.cmp(a.0)))
                            .and_then(|(mid, _)| method_cache.get(mid).map(|v| v.2.clone()))
                    })
                    .unwrap_or_default();
                let label = if lookup_mod {
                    rec.mod_index.names
                        .get(k.as_str())
                        .map(|n| format!("{n} ({k})"))
                        .unwrap_or_else(|| k.clone())
                } else {
                    k.clone()
                };
                AttributionBucketDto {
                    key: k,
                    label,
                    weight: w.to_string(),
                    share: if denom > 0 {
                        (w as f64) / (denom as f64)
                    } else {
                        0.0
                    },
                    top_method: top_sym,
                }
            })
            .collect();
        out.sort_by(|a, b| {
            b.weight
                .parse::<u64>()
                .unwrap_or(0)
                .cmp(&a.weight.parse::<u64>().unwrap_or(0))
                .then_with(|| a.key.cmp(&b.key))
        });
        out
    };

    let mut limitations = source_limitations(event_kind, rec);
    if rec.mod_index.names.is_empty() {
        limitations.push("NO_MOD_CODE_SOURCE".to_owned());
    }
    let coverage = if denom > 0 {
        if rec.quality.incomplete_chunks > 0 || rec.quality.data_loss_events > 0 {
            Coverage::Partial
        } else {
            Coverage::Complete
        }
    } else {
        Coverage::Unavailable
    };

    AttributionResponse {
        schema_version: QUERY_SCHEMA_VERSION,
        evidence_kind: source_evidence(event_kind),
        coverage,
        unit: event_kind.unit(rec).to_owned(),
        denominator: denom.to_string(),
        subsystems: to_buckets(sub_weights, sub_top, false),
        mods: to_buckets(mod_weights, mod_top, true),
        mod_source_count: rec.mod_index.names.len(),
        limitations,
    }
}

pub fn full_recording_window(rec: &Recording) -> TimeWindow {
    // 线程等事件可能早于第一个保留的 Chunk。公开窗口必须可原样交给 WindowDto::parse。
    let start = rec.min_time_ns.max(0);
    let end = if rec.max_time_ns > start {
        rec.max_time_ns.saturating_add(1)
    } else {
        start.saturating_add(1)
    };
    TimeWindow {
        start_ns: start,
        end_ns: end,
    }
}

fn window_contains_complete_frame(win: TimeWindow, f: &crate::model::FrameRecord) -> bool {
    win.contains_span_completely(f.start_ns, f.end_ns) && f.status == "COMPLETE" && !f.paused
}

fn window_overlap_opt(win: TimeWindow, s: i64, e: i64) -> Option<(i64, i64)> {
    if e > s {
        win.overlap(s, e)
    } else if win.contains_point(s) {
        Some((s, s))
    } else {
        None
    }
}
