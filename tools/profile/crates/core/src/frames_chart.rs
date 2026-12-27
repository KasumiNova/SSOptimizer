//! Web 时间轴所需的逐帧测量。与调用树独立，时间窗口不会裁短帧本身的耗时。
use crate::model::{Recording, SpanKind};
use crate::query::{WindowDto, full_recording_window};
use crate::stats::{TimeWindow, union_duration_ns};
use serde::Serialize;
use std::collections::HashMap;

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub struct FramePoint {
    frame_id: String,
    start_ns: String,
    end_ns: String,
    paused: bool,
    status: String,
    sim_delta_ns: i64,
    advance_ns: Option<i64>,
    render_ns: Option<i64>,
}

#[derive(Serialize)]
pub struct FrameChart {
    window: WindowDto,
    frames: Vec<FramePoint>,
    pauses: Vec<WindowDto>,
}

/// 只统计同帧、同线程的 sso.Work。不同阶段独立求并集，未记录的阶段保持缺测。
pub fn frame_chart(rec: &Recording, window: Option<TimeWindow>) -> FrameChart {
    let window = window.unwrap_or_else(|| full_recording_window(rec));
    let mut rows: Vec<_> = rec
        .frames
        .iter()
        .filter(|f| window.overlap(f.start_ns, f.end_ns).is_some())
        .collect();
    rows.sort_unstable_by_key(|f| (f.start_ns, f.frame_id));
    let mut work: HashMap<_, _> = rows
        .iter()
        .map(|f| ((f.frame_id, f.thread_id), [Vec::new(), Vec::new()]))
        .collect();
    let mut pauses = Vec::new();
    for span in &rec.spans {
        match span.kind {
            SpanKind::GcPause => {
                if let Some((start_ns, end_ns)) = window.overlap(span.start_ns, span.end_ns) {
                    pauses.push(WindowDto::from_window(TimeWindow { start_ns, end_ns }));
                }
            }
            SpanKind::SsoWork => {
                if let Some(stages) = work.get_mut(&(span.primary_id, span.thread_id)) {
                    let phase = match rec.strings.get(span.label) {
                        "ADVANCE" => 0,
                        "RENDER" => 1,
                        _ => continue,
                    };
                    stages[phase].push((span.start_ns, span.end_ns));
                }
            }
            _ => {}
        }
    }
    let frames = rows
        .into_iter()
        .map(|f| {
            let frame = TimeWindow {
                start_ns: f.start_ns,
                end_ns: f.end_ns,
            };
            let mut durations = [None, None];
            if let Some(stages) = work.get(&(f.frame_id, f.thread_id)) {
                for (i, spans) in stages.iter().enumerate() {
                    let ns = union_duration_ns(frame, spans);
                    durations[i] = (ns > 0).then_some(ns);
                }
            }
            FramePoint {
                frame_id: f.frame_id.to_string(),
                start_ns: f.start_ns.to_string(),
                end_ns: f.end_ns.to_string(),
                status: f.status.clone(),
                paused: f.paused,
                sim_delta_ns: f.sim_delta_ns,
                advance_ns: durations[0],
                render_ns: durations[1],
            }
        })
        .collect();

    FrameChart {
        window: WindowDto::from_window(window),
        frames,
        pauses,
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::model::{FrameRecord, RecordingBuilder, SpanRecord};

    #[test]
    fn work_is_clipped_deduplicated_and_bound_to_the_frame_thread() {
        let mut b = RecordingBuilder::new("frame chart", 0);
        let main = b.intern_thread(1, 1, "main");
        let render = b.intern_thread(2, 2, "render");
        for frame_id in [3, 1, 2] {
            b.frames.push(FrameRecord {
                frame_id,
                thread_id: main,
                start_ns: frame_id * 100,
                end_ns: frame_id * 100 + 100,
                phase_id: 1,
                sim_delta_ns: 80,
                paused: false,
                time_scale: 1.,
                status: "COMPLETE".into(),
            });
        }
        for (kind, name, thread_id, primary_id, start_ns, end_ns) in [
            (SpanKind::SsoWork, "RENDER", main, 1, 90, 130),
            (SpanKind::SsoWork, "RENDER", main, 1, 120, 140),
            (SpanKind::SsoWork, "ADVANCE", main, 1, 150, 210),
            (SpanKind::SsoWork, "RENDER", render, 1, 140, 190),
            (SpanKind::SsoWork, "ADVANCE", main, 3, 220, 260),
            (SpanKind::GcPause, "", main, 0, 270, 290),
        ] {
            b.spans.push(SpanRecord {
                start_ns,
                end_ns,
                thread_id,
                kind,
                primary_id,
                label: b.strings.intern(name),
                stack_id: 0,
                detail: 0,
                secondary_id: -1,
                count: 1,
                chunk_index: 0,
                byte_offset: 0,
            });
        }
        let chart = frame_chart(
            &b.finish(),
            Some(TimeWindow {
                start_ns: 147,
                end_ns: 280,
            }),
        );
        assert_eq!(chart.frames.len(), 2);
        assert_eq!(chart.frames[0].render_ns, Some(40));
        assert_eq!(chart.frames[0].advance_ns, Some(50));
        assert_eq!(chart.frames[1].advance_ns, None);
        assert_eq!(chart.frames[1].end_ns, "300");
        assert_eq!(chart.pauses[0].end_ns, "280");
    }
}
