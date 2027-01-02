use serde::{Deserialize, Serialize};
use sso_profile_core::model::{FrameRecord, Recording, SpanKind, SubmissionRecord};
use sso_profile_core::query::{Coverage, EvidenceKind, QUERY_SCHEMA_VERSION};
use sso_profile_core::stats::{TimeWindow, union_duration_ns};
use std::collections::HashMap;

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct FrameBriefDto {
    #[serde(rename = "frameId")]
    pub frame_id: String,
    #[serde(rename = "startNs")]
    pub start_ns: String,
    #[serde(rename = "endNs")]
    pub end_ns: String,
    #[serde(rename = "durationMs")]
    pub duration_ms: f64,
    #[serde(rename = "simDeltaMs")]
    pub sim_delta_ms: f64,
    pub paused: bool,
    pub status: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct WorkSpanDto {
    pub kind: String,
    #[serde(rename = "startNs")]
    pub start_ns: String,
    #[serde(rename = "endNs")]
    pub end_ns: String,
    #[serde(rename = "durationMs")]
    pub duration_ms: f64,
    #[serde(rename = "batchId")]
    pub batch_id: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct SubmissionDetailDto {
    #[serde(rename = "submissionId")]
    pub submission_id: String,
    #[serde(rename = "frameId")]
    pub frame_id: Option<String>,
    pub kind: String,
    pub tracked: bool,
    pub depth: i32,
    pub status: String,
    #[serde(rename = "replaySlices")]
    pub replay_slices: Vec<ReplaySliceDto>,
    pub present: Option<PresentSpanDto>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct ReplaySliceDto {
    #[serde(rename = "sliceIndex")]
    pub slice_index: i32,
    #[serde(rename = "startNs")]
    pub start_ns: String,
    #[serde(rename = "endNs")]
    pub end_ns: String,
    #[serde(rename = "durationMs")]
    pub duration_ms: f64,
    pub outcome: String,
    #[serde(rename = "queueDelayMs", default, skip_serializing_if = "Option::is_none")]
    pub queue_delay_ms: Option<f64>,
    #[serde(rename = "lockWaitMs", default, skip_serializing_if = "Option::is_none")]
    pub lock_wait_ms: Option<f64>,
    #[serde(rename = "tailOverheadMs", default, skip_serializing_if = "Option::is_none")]
    pub tail_overhead_ms: Option<f64>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct PresentSpanDto {
    pub action: String,
    pub outcome: String,
    #[serde(rename = "startNs")]
    pub start_ns: String,
    #[serde(rename = "endNs")]
    pub end_ns: String,
    #[serde(rename = "durationMs")]
    pub duration_ms: f64,
    #[serde(rename = "swapBuffersMs", default, skip_serializing_if = "Option::is_none")]
    pub swap_buffers_ms: Option<f64>,
    #[serde(rename = "pumpEventsMs", default, skip_serializing_if = "Option::is_none")]
    pub pump_events_ms: Option<f64>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct WaitLinkDto {
    pub reason: String,
    #[serde(rename = "startNs")]
    pub start_ns: String,
    #[serde(rename = "endNs")]
    pub end_ns: String,
    #[serde(rename = "durationMs")]
    pub duration_ms: f64,
    #[serde(rename = "targetKind")]
    pub target_kind: String,
    #[serde(rename = "targetId")]
    pub target_id: Option<String>,
    #[serde(rename = "targetSourceFrameId")]
    pub target_source_frame_id: Option<String>,
    #[serde(rename = "targetOverlapNs")]
    pub target_overlap_ns: String,
    #[serde(rename = "unexplainedNs")]
    pub unexplained_ns: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct InspectFrameResponse {
    #[serde(rename = "schemaVersion")]
    pub schema_version: u32,
    #[serde(rename = "evidenceKind")]
    pub evidence_kind: EvidenceKind,
    pub coverage: Coverage,
    pub frame: Option<FrameBriefDto>,
    #[serde(rename = "contextFrames")]
    pub context_frames: Vec<FrameBriefDto>,
    pub works: Vec<WorkSpanDto>,
    pub submissions: Vec<SubmissionDetailDto>,
    pub waits: Vec<WaitLinkDto>,
    #[serde(rename = "referencedSubmissions")]
    pub referenced_submissions: Vec<SubmissionDetailDto>,
    pub limitations: Vec<String>,
}

/// 检查单帧完整上下文与跨帧等待因果链：等待与目标回放重叠只计一次，缺证据部分保留为 unexplained。
pub fn inspect_frame(rec: &Recording, target_frame_id: i64, context_frames: usize) -> InspectFrameResponse {
    let Some(idx) = rec.frames.iter().position(|f| f.frame_id == target_frame_id) else {
        let mut lim = Vec::new();
        if rec.frames.is_empty() {
            lim.push("NO_FRAME_BOUNDARIES".to_owned());
        }
        return InspectFrameResponse {
            schema_version: QUERY_SCHEMA_VERSION,
            evidence_kind: EvidenceKind::Measured,
            coverage: Coverage::Unavailable,
            frame: None,
            context_frames: Vec::new(),
            works: Vec::new(),
            submissions: Vec::new(),
            waits: Vec::new(),
            referenced_submissions: Vec::new(),
            limitations: lim,
        };
    };

    let target = &rec.frames[idx];
    let ctx_n = context_frames.min(20);
    let ctx_start = idx.saturating_sub(ctx_n);
    let ctx_end = (idx + ctx_n + 1).min(rec.frames.len());
    let context_list: Vec<FrameBriefDto> = rec.frames[ctx_start..ctx_end]
        .iter()
        .map(to_frame_brief)
        .collect();

    let sub_by_id: HashMap<i64, &SubmissionRecord> = rec
        .submissions
        .iter()
        .map(|s| (s.submission_id, s))
        .collect();
    let replay_timing_by_key: HashMap<(i64, i32), (i64, i64, i64)> = rec
        .replay_timings
        .iter()
        .map(|r| {
            (
                (r.submission_id, r.slice_index),
                (r.queue_delay_ns, r.lock_wait_ns, r.tail_overhead_ns),
            )
        })
        .collect();
    let present_timing_by_sub: HashMap<i64, (i64, i64)> = rec
        .present_timings
        .iter()
        .map(|p| (p.submission_id, (p.swap_buffers_ns, p.pump_events_ns)))
        .collect();

    let mut replays_by_sub: HashMap<i64, Vec<ReplaySliceDto>> = HashMap::new();
    let mut replay_ranges_by_sub: HashMap<i64, Vec<(i64, i64)>> = HashMap::new();
    let mut present_by_sub: HashMap<i64, PresentSpanDto> = HashMap::new();
    let mut present_range_by_sub: HashMap<i64, (i64, i64)> = HashMap::new();
    let mut works: Vec<WorkSpanDto> = Vec::new();
    let mut frame_wait_spans = Vec::new();

    for sp in &rec.spans {
        match sp.kind {
            SpanKind::FlareReplay => {
                replay_ranges_by_sub
                    .entry(sp.primary_id)
                    .or_default()
                    .push((sp.start_ns, sp.end_ns));
                let timing = replay_timing_by_key.get(&(sp.primary_id, sp.count));
                replays_by_sub
                    .entry(sp.primary_id)
                    .or_default()
                    .push(ReplaySliceDto {
                        slice_index: sp.count,
                        start_ns: sp.start_ns.to_string(),
                        end_ns: sp.end_ns.to_string(),
                        duration_ms: ((sp.end_ns - sp.start_ns) as f64) / 1_000_000.0,
                        outcome: rec.strings.get(sp.label).to_owned(),
                        queue_delay_ms: timing.map(|t| (t.0 as f64) / 1_000_000.0),
                        lock_wait_ms: timing.map(|t| (t.1 as f64) / 1_000_000.0),
                        tail_overhead_ms: timing.map(|t| (t.2 as f64) / 1_000_000.0),
                    });
            }
            SpanKind::FlarePresent => {
                present_range_by_sub.insert(sp.primary_id, (sp.start_ns, sp.end_ns));
                let timing = present_timing_by_sub.get(&sp.primary_id);
                present_by_sub.insert(
                    sp.primary_id,
                    PresentSpanDto {
                        action: rec.strings.get(sp.label).to_owned(),
                        outcome: rec.strings.get(sp.detail).to_owned(),
                        start_ns: sp.start_ns.to_string(),
                        end_ns: sp.end_ns.to_string(),
                        duration_ms: ((sp.end_ns - sp.start_ns) as f64) / 1_000_000.0,
                        swap_buffers_ms: timing
                            .and_then(|t| (t.0 >= 0).then(|| (t.0 as f64) / 1_000_000.0)),
                        pump_events_ms: timing
                            .and_then(|t| (t.1 >= 0).then(|| (t.1 as f64) / 1_000_000.0)),
                    },
                );
            }
            SpanKind::SsoWork if sp.primary_id == target_frame_id => {
                works.push(WorkSpanDto {
                    kind: rec.strings.get(sp.label).to_owned(),
                    start_ns: sp.start_ns.to_string(),
                    end_ns: sp.end_ns.to_string(),
                    duration_ms: ((sp.end_ns - sp.start_ns) as f64) / 1_000_000.0,
                    batch_id: (sp.secondary_id >= 0).then(|| sp.secondary_id.to_string()),
                });
            }
            SpanKind::FlareWait if sp.primary_id == target_frame_id => {
                frame_wait_spans.push(sp);
            }
            _ => {}
        }
    }

    for slices in replays_by_sub.values_mut() {
        slices.sort_by_key(|s| s.slice_index);
    }

    let build_sub_detail = |s: &SubmissionRecord| -> SubmissionDetailDto {
        SubmissionDetailDto {
            submission_id: s.submission_id.to_string(),
            frame_id: (s.frame_id >= 0).then(|| s.frame_id.to_string()),
            kind: s.kind.clone(),
            tracked: s.tracked,
            depth: s.depth,
            status: s.status.clone(),
            replay_slices: replays_by_sub
                .get(&s.submission_id)
                .cloned()
                .unwrap_or_default(),
            present: present_by_sub.get(&s.submission_id).cloned(),
        }
    };

    let own_subs: Vec<SubmissionDetailDto> = rec
        .submissions
        .iter()
        .filter(|s| s.frame_id == target_frame_id)
        .map(build_sub_detail)
        .collect();

    let mut waits: Vec<WaitLinkDto> = Vec::new();
    let mut referenced_sub_ids: Vec<i64> = Vec::new();

    for sp in frame_wait_spans {
        let wait_win = TimeWindow {
            start_ns: sp.start_ns,
            end_ns: sp.end_ns,
        };
        let wait_dur = wait_win.duration_ns();
        let detail = rec.strings.get(sp.detail);
        let target_kind = detail
            .split(':')
            .next()
            .filter(|s| !s.is_empty())
            .unwrap_or("UNKNOWN")
            .to_owned();
        let target_id = (sp.secondary_id >= 0).then_some(sp.secondary_id);
        let mut source_frame_id = None;
        let mut explained_spans: Vec<(i64, i64)> = Vec::new();

        if target_kind == "SUBMISSION" {
            if let Some(sub_id) = target_id {
                if !referenced_sub_ids.contains(&sub_id) {
                    referenced_sub_ids.push(sub_id);
                }
                if let Some(sub_rec) = sub_by_id.get(&sub_id) {
                    if sub_rec.frame_id >= 0 {
                        source_frame_id = Some(sub_rec.frame_id.to_string());
                    }
                }
                if let Some(ranges) = replay_ranges_by_sub.get(&sub_id) {
                    explained_spans.extend_from_slice(ranges);
                }
                if let Some(&pr) = present_range_by_sub.get(&sub_id) {
                    explained_spans.push(pr);
                }
            }
        }

        // 等待与目标回放/呈递的重叠区间取并集，不重复叠加到主线程等待时长，未覆盖区间保留为 unexplained_ns。
        let overlap_ns = union_duration_ns(wait_win, &explained_spans);
        let unexplained_ns = (wait_dur - overlap_ns).max(0);

        waits.push(WaitLinkDto {
            reason: rec.strings.get(sp.label).to_owned(),
            start_ns: sp.start_ns.to_string(),
            end_ns: sp.end_ns.to_string(),
            duration_ms: (wait_dur as f64) / 1_000_000.0,
            target_kind,
            target_id: target_id.map(|id| id.to_string()),
            target_source_frame_id: source_frame_id,
            target_overlap_ns: overlap_ns.to_string(),
            unexplained_ns: unexplained_ns.to_string(),
        });
    }

    let referenced_submissions: Vec<SubmissionDetailDto> = referenced_sub_ids
        .into_iter()
        .filter_map(|id| sub_by_id.get(&id).copied())
        .map(build_sub_detail)
        .collect();

    InspectFrameResponse {
        schema_version: QUERY_SCHEMA_VERSION,
        evidence_kind: EvidenceKind::Measured,
        coverage: Coverage::Complete,
        frame: Some(to_frame_brief(target)),
        context_frames: context_list,
        works,
        submissions: own_subs,
        waits,
        referenced_submissions,
        limitations: vec!["NO_GPU_TIMING".to_owned()],
    }
}

fn to_frame_brief(f: &FrameRecord) -> FrameBriefDto {
    FrameBriefDto {
        frame_id: f.frame_id.to_string(),
        start_ns: f.start_ns.to_string(),
        end_ns: f.end_ns.to_string(),
        duration_ms: ((f.end_ns - f.start_ns) as f64) / 1_000_000.0,
        sim_delta_ms: (f.sim_delta_ns as f64) / 1_000_000.0,
        paused: f.paused,
        status: f.status.clone(),
    }
}
