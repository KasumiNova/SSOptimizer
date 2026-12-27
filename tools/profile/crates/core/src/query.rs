use crate::compare::{CompareResult, compare_hotspots};
use crate::model::{
    EnvironmentMetadata, MethodId, Recording, SampleKind, SessionMetadata, SpanKind, ThreadId,
    ThreadRole,
};
use crate::stats::{
    CallTreeNode, FrameMetrics, HotspotMetric, SymbolDisplayMode, SymbolResolver,
    TargetSymbolFilter, TimeWindow, TimelineBucket, analyze_thread_waits, build_call_tree,
    build_timeline, compute_frame_metrics, compute_hotspots, threads_by_role, union_duration_ns,
};
use serde::{Deserialize, Serialize};
use std::collections::{BTreeMap, HashMap, HashSet};

pub const QUERY_SCHEMA_VERSION: u32 = 1;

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
            ErrorEnvelope::new("INVALID_ARGUMENT", "invalid window.startNs integer string", false)
        })?;
        let e: i64 = self.end_ns.parse().map_err(|_| {
            ErrorEnvelope::new("INVALID_ARGUMENT", "invalid window.endNs integer string", false)
        })?;
        if s < 0 || e <= s {
            return Err(ErrorEnvelope::new(
                "INVALID_ARGUMENT",
                "window must satisfy 0 <= startNs < endNs",
                false,
            ));
        }
        Ok(TimeWindow { start_ns: s, end_ns: e })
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
}

pub fn recording_capabilities(rec: &Recording) -> CapabilitiesDto {
    let has_samples = !rec.samples.is_empty();
    let has_frames = !rec.frames.is_empty();
    let has_wait_spans = rec.spans.iter().any(|s| {
        matches!(
            s.kind,
            SpanKind::FlareWait
                | SpanKind::StrideWait
                | SpanKind::ThreadPark
                | SpanKind::ThreadSleep
                | SpanKind::JavaMonitorEnter
                | SpanKind::JavaMonitorWait
        ) || (s.kind == SpanKind::SsoWork && rec.strings.get(s.label) == "FRAME_LIMIT_SLEEP")
    });
    let has_waits = has_wait_spans || !rec.wait_totals.is_empty();
    let has_render = !rec.flare_stats.is_empty() || !rec.submissions.is_empty();
    let has_worker = rec.spans.iter().any(|s| s.kind == SpanKind::StrideBatch);
    let has_gc = rec
        .spans
        .iter()
        .any(|s| matches!(s.kind, SpanKind::GcCycle | SpanKind::GcPause));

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
            Coverage::Complete
        } else {
            Coverage::Unavailable
        },
        gc: if has_gc {
            Coverage::Complete
        } else {
            Coverage::Unavailable
        },
    }
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct ThreadSummaryDto {
    #[serde(rename = "threadId")]
    pub thread_id: String,
    #[serde(rename = "javaThreadId")]
    pub java_thread_id: String,
    pub name: String,
    pub role: ThreadRole,
    #[serde(rename = "roleBasis")]
    pub role_basis: String,
    pub samples: String,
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
    #[serde(rename = "frameMetrics")]
    pub frame_metrics: Option<FrameMetrics>,
    #[serde(rename = "gcPauseUnionNs")]
    pub gc_pause_union_ns: String,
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
    let mut thread_samples: HashMap<ThreadId, u64> = HashMap::new();
    for s in &rec.samples {
        if win.contains_point(s.time_ns) {
            *thread_samples.entry(s.thread_id).or_insert(0) += 1;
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
            samples: thread_samples.get(&t.id).copied().unwrap_or(0).to_string(),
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
    if caps.frames == Coverage::Unavailable {
        limitations.push("NO_FRAME_BOUNDARIES".to_owned());
    }
    if caps.waits == Coverage::Unavailable {
        limitations.push("NO_WAIT_EVENTS".to_owned());
    }
    if rec.environment.is_none() {
        limitations.push("NO_ENVIRONMENT_SNAPSHOT".to_owned());
    }
    if rec.mod_sources.is_empty() {
        limitations.push("NO_MOD_CODE_SOURCE".to_owned());
    }
    if rec.quality.truncated_stacks > 0 {
        limitations.push("TRUNCATED_STACK".to_owned());
    }

    SummaryResponse {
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
        frame_metrics: compute_frame_metrics(rec, win, false),
        gc_pause_union_ns: gc_union.to_string(),
        threads,
        limitations,
    }
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct HotspotRowDto {
    #[serde(rename = "methodId")]
    pub method_id: String,
    pub symbol: String,
    pub weight: String,
    pub share: f64,
    pub subsystem: String,
    #[serde(rename = "modId")]
    pub mod_id: Option<String>,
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
    event_kind: SampleKind,
    metric: HotspotMetric,
    target: Option<&TargetSymbolFilter>,
    offset: usize,
    limit: usize,
) -> HotspotsResponse {
    let win = window.unwrap_or_else(|| full_recording_window(rec));
    let res = compute_hotspots(rec, resolver, mode, win, thread_filter, event_kind, metric, target);
    let page_limit = limit.clamp(1, 200);
    let total_rows = res.rows.len();
    let end = offset.saturating_add(page_limit).min(total_rows);
    let page_rows = if offset < total_rows {
        res.rows[offset..end]
            .iter()
            .map(|r| HotspotRowDto {
                method_id: format!("m{}", r.method_id),
                symbol: r.symbol.clone(),
                weight: r.weight.to_string(),
                share: r.share,
                subsystem: r.subsystem.clone(),
                mod_id: r.mod_id.clone(),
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
    } else if rec.samples.iter().any(|s| s.kind == event_kind) {
        Coverage::Complete
    } else {
        Coverage::Unavailable
    };

    let mut limitations = vec!["SAMPLES_NOT_CALL_COUNT".to_owned(), "NO_GPU_TIMING".to_owned()];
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
        unit: event_kind.unit().to_owned(),
        denominator: res.denominator.to_string(),
        stackless_weight: res.stackless_weight.to_string(),
        evidence_kind: EvidenceKind::Sampled,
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
}

#[allow(clippy::too_many_arguments)]
pub fn execute_call_tree(
    rec: &Recording,
    resolver: &dyn SymbolResolver,
    mode: SymbolDisplayMode,
    window: Option<TimeWindow>,
    thread_filter: Option<&HashSet<ThreadId>>,
    event_kind: SampleKind,
    root_method: Option<MethodId>,
    reverse_callers: bool,
    max_depth: usize,
    limit: usize,
) -> CallTreeResponse {
    let win = window.unwrap_or_else(|| full_recording_window(rec));
    let (denom, roots) = build_call_tree(
        rec,
        resolver,
        mode,
        win,
        thread_filter,
        event_kind,
        root_method,
        reverse_callers,
        max_depth,
        limit.clamp(1, 200),
    );
    CallTreeResponse {
        schema_version: QUERY_SCHEMA_VERSION,
        denominator: denom.to_string(),
        unit: event_kind.unit().to_owned(),
        evidence_kind: EvidenceKind::Sampled,
        coverage: if denom > 0 {
            Coverage::Complete
        } else {
            Coverage::Unavailable
        },
        roots,
    }
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct TimelineResponse {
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
) -> TimelineResponse {
    let win = window.unwrap_or_else(|| full_recording_window(rec));
    let rows = build_timeline(rec, win, buckets, thread_filter);
    TimelineResponse {
        schema_version: QUERY_SCHEMA_VERSION,
        window: WindowDto::from_window(win),
        evidence_kind: EvidenceKind::Derived,
        coverage: if rec.samples.is_empty() && rec.frames.is_empty() {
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
    thread_id: Option<ThreadId>,
) -> WaitsResponse {
    let win = window.unwrap_or_else(|| full_recording_window(rec));
    let target_tid = thread_id.or_else(|| {
        threads_by_role(rec, ThreadRole::Main).into_iter().min()
    });
    let Some(tid) = target_tid else {
        return WaitsResponse {
            schema_version: QUERY_SCHEMA_VERSION,
            evidence_kind: EvidenceKind::Measured,
            coverage: Coverage::Unavailable,
            source: None,
            denominator_ns: "0".to_owned(),
            total_wait_ns: "0".to_owned(),
            unclassified_ns: "0".to_owned(),
            by_reason_ns: BTreeMap::new(),
            limitations: vec!["NO_WAIT_EVENTS".to_owned()],
        };
    };

    match analyze_thread_waits(rec, win, tid) {
        Some((part, src)) => {
            let mut limitations = vec!["NO_GPU_TIMING".to_owned()];
            let coverage = if src == "jdk_threshold_lower_bound" {
                limitations.push("THRESHOLD_FILTERED".to_owned());
                Coverage::Partial
            } else {
                Coverage::Complete
            };
            WaitsResponse {
                schema_version: QUERY_SCHEMA_VERSION,
                evidence_kind: EvidenceKind::Measured,
                coverage,
                source: Some(src.to_owned()),
                denominator_ns: part.denominator_ns.to_string(),
                total_wait_ns: part.total_wait_ns.to_string(),
                unclassified_ns: part.unclassified_ns.to_string(),
                by_reason_ns: part
                    .by_reason_ns
                    .into_iter()
                    .map(|(k, v)| (k, v.to_string()))
                    .collect(),
                limitations,
            }
        }
        None => WaitsResponse {
            schema_version: QUERY_SCHEMA_VERSION,
            evidence_kind: EvidenceKind::Measured,
            coverage: Coverage::Unavailable,
            source: None,
            denominator_ns: win.duration_ns().to_string(),
            total_wait_ns: "0".to_owned(),
            unclassified_ns: win.duration_ns().to_string(),
            by_reason_ns: BTreeMap::new(),
            limitations: vec!["NO_WAIT_EVENTS".to_owned()],
        },
    }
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

    let coverage = if submissions > 0 {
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
        limitations,
    }
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct WorkerStatsResponse {
    #[serde(rename = "schemaVersion")]
    pub schema_version: u32,
    #[serde(rename = "evidenceKind")]
    pub evidence_kind: EvidenceKind,
    pub coverage: Coverage,
    #[serde(rename = "batchCount")]
    pub batch_count: u64,
    #[serde(rename = "totalTasks")]
    pub total_tasks: u64,
    #[serde(rename = "totalBatchSpanNs")]
    pub total_batch_span_ns: String,
    #[serde(rename = "sliceCount")]
    pub slice_count: u64,
    #[serde(rename = "callerSliceWork")]
    pub caller_slice_work: u64,
    #[serde(rename = "workerSliceWork")]
    pub worker_slice_work: u64,
    pub limitations: Vec<String>,
}

pub fn execute_worker_stats(rec: &Recording, window: Option<TimeWindow>) -> WorkerStatsResponse {
    let win = window.unwrap_or_else(|| full_recording_window(rec));
    let mut batch_count = 0u64;
    let mut total_tasks = 0u64;
    let mut total_span_ns = 0i64;
    let mut slice_count = 0u64;
    let mut caller_work = 0u64;
    let mut worker_work = 0u64;

    for sp in &rec.spans {
        if window_overlap_opt(win, sp.start_ns, sp.end_ns).is_none() {
            continue;
        }
        match sp.kind {
            SpanKind::StrideBatch => {
                batch_count = batch_count.saturating_add(1);
                total_tasks = total_tasks.saturating_add(sp.count.max(0) as u64);
                total_span_ns = total_span_ns.saturating_add(sp.end_ns.saturating_sub(sp.start_ns).max(0));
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

    let coverage = if batch_count > 0 {
        Coverage::Complete
    } else {
        Coverage::Unavailable
    };
    let limitations = if coverage == Coverage::Unavailable {
        vec!["NO_WORKER_STATS".to_owned()]
    } else {
        Vec::new()
    };

    WorkerStatsResponse {
        schema_version: QUERY_SCHEMA_VERSION,
        evidence_kind: EvidenceKind::Measured,
        coverage,
        batch_count,
        total_tasks,
        total_batch_span_ns: total_span_ns.to_string(),
        slice_count,
        caller_slice_work: caller_work,
        worker_slice_work: worker_work,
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
    event_kind: SampleKind,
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
pub struct StagesResponse {
    #[serde(rename = "schemaVersion")]
    pub schema_version: u32,
    #[serde(rename = "evidenceKind")]
    pub evidence_kind: EvidenceKind,
    pub coverage: Coverage,
    pub stages: Vec<StageSpanDto>,
    pub phases: Vec<PhaseMarkerDto>,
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
        sa.cmp(&sb).then_with(|| ea.cmp(&eb)).then_with(|| a.stage.cmp(&b.stage))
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

    let coverage = if !stages.is_empty() || !phases.is_empty() {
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
    event_kind: SampleKind,
    metric: HotspotMetric,
) -> AttributionResponse {
    let win = window.unwrap_or_else(|| full_recording_window(rec));
    let mut denom: u64 = 0;
    let mut method_cache: HashMap<MethodId, (String, String, String)> = HashMap::new();
    let mut sub_weights: BTreeMap<String, u64> = BTreeMap::new();
    let mut mod_weights: BTreeMap<String, u64> = BTreeMap::new();
    let mut sub_top: BTreeMap<String, HashMap<MethodId, u64>> = BTreeMap::new();
    let mut mod_top: BTreeMap<String, HashMap<MethodId, u64>> = BTreeMap::new();
    let mut seen_subs: HashSet<String> = HashSet::new();
    let mut seen_mods: HashSet<String> = HashSet::new();

    for s in &rec.samples {
        if s.kind != event_kind || !win.contains_point(s.time_ns) {
            continue;
        }
        if let Some(tf) = thread_filter {
            if !tf.contains(&s.thread_id) {
                continue;
            }
        }
        denom = denom.saturating_add(s.weight);
        if s.stack_id == crate::model::NO_STACK {
            continue;
        }
        match metric {
            HotspotMetric::SelfWeight => {
                if let Some(node) = rec.stacks.node(s.stack_id) {
                    let (sub, mod_key, _) = method_cache.entry(node.method).or_insert_with(|| {
                        let r = resolver.resolve(rec, node.method, mode);
                        (
                            r.subsystem,
                            r.mod_id.unwrap_or_else(|| "unattributed".to_owned()),
                            r.display,
                        )
                    });
                    let sw = sub_weights.entry(sub.clone()).or_insert(0);
                    *sw = sw.saturating_add(s.weight);
                    let st = sub_top.entry(sub.clone()).or_default().entry(node.method).or_insert(0);
                    *st = st.saturating_add(s.weight);

                    let mw = mod_weights.entry(mod_key.clone()).or_insert(0);
                    *mw = mw.saturating_add(s.weight);
                    let mt = mod_top.entry(mod_key.clone()).or_default().entry(node.method).or_insert(0);
                    *mt = mt.saturating_add(s.weight);
                }
            }
            HotspotMetric::InclusiveWeight => {
                // 单条样本内按去重后的子系统/模组集合各计一次权重，确保每项占比不超过 100%。
                seen_subs.clear();
                seen_mods.clear();
                let mut cur = s.stack_id;
                while let Some(node) = rec.stacks.node(cur) {
                    let (sub, mod_key, _) = method_cache.entry(node.method).or_insert_with(|| {
                        let r = resolver.resolve(rec, node.method, mode);
                        (
                            r.subsystem,
                            r.mod_id.unwrap_or_else(|| "unattributed".to_owned()),
                            r.display,
                        )
                    });
                    if seen_subs.insert(sub.clone()) {
                        let sw = sub_weights.entry(sub.clone()).or_insert(0);
                        *sw = sw.saturating_add(s.weight);
                        let st = sub_top.entry(sub.clone()).or_default().entry(node.method).or_insert(0);
                        *st = st.saturating_add(s.weight);
                    }
                    if seen_mods.insert(mod_key.clone()) {
                        let mw = mod_weights.entry(mod_key.clone()).or_insert(0);
                        *mw = mw.saturating_add(s.weight);
                        let mt = mod_top.entry(mod_key.clone()).or_default().entry(node.method).or_insert(0);
                        *mt = mt.saturating_add(s.weight);
                    }
                    cur = node.parent;
                }
            }
        }
    }

    let mod_names: BTreeMap<&str, &str> = rec
        .mod_sources
        .iter()
        .map(|m| (m.mod_id.as_str(), m.mod_name.as_str()))
        .collect();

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
                    mod_names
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

    let mut limitations = vec!["SAMPLES_NOT_CALL_COUNT".to_owned()];
    if rec.mod_sources.is_empty() {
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
        evidence_kind: EvidenceKind::Sampled,
        coverage,
        unit: event_kind.unit().to_owned(),
        denominator: denom.to_string(),
        subsystems: to_buckets(sub_weights, sub_top, false),
        mods: to_buckets(mod_weights, mod_top, true),
        mod_source_count: rec.mod_sources.len(),
        limitations,
    }
}

pub fn full_recording_window(rec: &Recording) -> TimeWindow {
    let start = rec.min_time_ns;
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
