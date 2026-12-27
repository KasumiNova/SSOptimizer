pub mod compare;
pub mod frames_chart;
pub mod mod_index;
pub mod model;
pub mod query;
pub mod signals;
pub mod stats;

#[cfg(test)]
mod tests {
    use crate::model::{FrameRecord, RecordingBuilder, SampleKind, SampleRecord};
    use crate::stats::{
        HotspotMetric, RawSymbolResolver, SymbolDisplayMode, TimeWindow, WaitInterval,
        compute_frame_metrics, compute_hotspots, partition_exclusive_waits, union_duration_ns,
    };

    #[test]
    fn frame_metrics_matches_synthetic_spec_99x10ms_plus_1x110ms() {
        let mut b = RecordingBuilder::new("synth", 0);
        let tid = b.intern_thread(1, 1, "main");
        let mut t = 0i64;
        for i in 1..=100 {
            let dur = if i == 100 { 110_000_000 } else { 10_000_000 };
            let sim = if i == 100 { 0 } else { 10_000_000 };
            b.observe_time(t);
            b.observe_time(t + dur);
            b.frames.push(FrameRecord {
                start_ns: t,
                end_ns: t + dur,
                thread_id: tid,
                frame_id: i,
                phase_id: 1,
                sim_delta_ns: sim,
                paused: false,
                time_scale: 1.0,
                status: "COMPLETE".to_owned(),
            });
            t += dur;
        }
        // 补一个 990ms sim 总量：上面 99 帧每帧 10ms = 990ms，第 100 帧设 1ns 保证计入战斗墙钟 1100ms
        b.frames[99].sim_delta_ns = 0;
        // 为精确验证 990ms / 1100ms = 90%，将 990ms 均匀分配或让所有 100 帧都 sim_delta_ns > 0：
        // 99 帧 * 9.9ms + 1 帧 * 9.9ms = 990ms
        for f in &mut b.frames {
            f.sim_delta_ns = 9_900_000;
        }
        let rec = b.finish();
        let win = TimeWindow { start_ns: 0, end_ns: t };
        let m = compute_frame_metrics(&rec, win, false).expect("metrics");
        assert_eq!(m.complete_frame_count, 100);
        assert!((m.avg_fps - 90.9090909).abs() < 1e-4, "avg_fps={}", m.avg_fps);
        assert!((m.p99_ms - 11.0).abs() < 1e-6, "p99={}", m.p99_ms);
        assert_eq!(m.low_1pct_tail_frames, 1);
        assert!((m.low_1pct_fps - 9.090909).abs() < 1e-4, "1% low={}", m.low_1pct_fps);
        let sim = m.combat_sim_speed_pct.expect("sim speed");
        assert!((sim - 90.0).abs() < 1e-4, "sim={sim}");
    }

    #[test]
    fn wait_partition_matches_nested_backpressure_park_and_frame_limit() {
        let win = TimeWindow {
            start_ns: 0,
            end_ns: 10_000_000,
        };
        let intervals = vec![
            WaitInterval {
                start_ns: 2_000_000,
                end_ns: 7_000_000,
                reason: "BACKPRESSURE".to_owned(),
                priority: 3,
            },
            WaitInterval {
                start_ns: 3_000_000,
                end_ns: 6_000_000,
                reason: "JDK_PARK".to_owned(),
                priority: 1,
            },
            WaitInterval {
                start_ns: 8_000_000,
                end_ns: 9_000_000,
                reason: "FRAME_LIMIT".to_owned(),
                priority: 3,
            },
        ];
        let res = partition_exclusive_waits(win, &intervals);
        assert_eq!(res.denominator_ns, 10_000_000);
        assert_eq!(res.total_wait_ns, 6_000_000);
        assert_eq!(res.unclassified_ns, 4_000_000);
        assert_eq!(res.by_reason_ns.get("BACKPRESSURE"), Some(&5_000_000));
        assert_eq!(res.by_reason_ns.get("FRAME_LIMIT"), Some(&1_000_000));
        assert_eq!(res.by_reason_ns.get("JDK_PARK"), None);
    }

    #[test]
    fn inclusive_hotspot_deduplicates_recursion_in_single_sample() {
        let mut b = RecordingBuilder::new("rec", 0);
        let tid = b.intern_thread(1, 1, "main");
        let m_rec = b.intern_method("", "pkg/Foo", "recurse", "()V");
        let m_leaf = b.intern_method("", "pkg/Foo", "leaf", "()V");
        // Stack: recurse -> recurse -> leaf
        let s1 = b.stacks.intern_node(0, m_rec, 10, 0, 2, false);
        let s2 = b.stacks.intern_node(s1, m_rec, 12, 0, 2, false);
        let s3 = b.stacks.intern_node(s2, m_leaf, 20, 0, 2, false);
        b.observe_time(100);
        b.samples.push(SampleRecord {
            state: 0,
            span_ns: 0,
            time_ns: 100,
            kind: SampleKind::ExecutionSample,
            thread_id: tid,
            stack_id: s3,
            weight: 1,
            chunk_index: 0,
            byte_offset: 0,
        });
        let rec = b.finish();
        let win = TimeWindow { start_ns: 0, end_ns: 1000 };
        let inc = compute_hotspots(
            &rec,
            &RawSymbolResolver,
            SymbolDisplayMode::Raw,
            win,
            None,
            SampleKind::ExecutionSample,
            HotspotMetric::InclusiveWeight,
            None,
        );
        assert_eq!(inc.denominator, 1);
        let rec_row = inc.rows.iter().find(|r| r.method_id == m_rec).expect("recurse row");
        assert_eq!(rec_row.weight, 1, "recursive method must be counted once per sample");
    }

    #[test]
    fn gc_pause_union_merges_overlapping_spans() {
        let win = TimeWindow { start_ns: 0, end_ns: 100 };
        let total = union_duration_ns(win, &[(10, 30), (20, 45), (60, 120)]);
        // [10,45) = 35, [60,100) = 40 => 75
        assert_eq!(total, 75);
    }

    #[test]
    fn equal_span_different_reason_same_priority_marks_unknown_conflict() {
        let win = TimeWindow { start_ns: 0, end_ns: 10 };
        let res = partition_exclusive_waits(
            win,
            &[
                WaitInterval { start_ns: 2, end_ns: 6, reason: "BACKPRESSURE".to_owned(), priority: 3 },
                WaitInterval { start_ns: 2, end_ns: 6, reason: "GPU_FENCE".to_owned(), priority: 3 },
            ],
        );
        assert!(res.has_conflicts);
        assert_eq!(res.by_reason_ns.get("UNKNOWN_CONFLICT"), Some(&4));
    }

    #[test]
    fn reverse_callers_only_assigns_self_weight_to_stack_top() {
        let mut b = RecordingBuilder::new("rev", 0);
        let tid = b.intern_thread(1, 1, "main");
        let m_root = b.intern_method("", "pkg/A", "root", "()V");
        let m_leaf = b.intern_method("", "pkg/A", "leaf", "()V");
        let s1 = b.stacks.intern_node(0, m_root, 1, 0, 2, false);
        let s2 = b.stacks.intern_node(s1, m_leaf, 2, 0, 2, false);
        b.observe_time(50);
        b.samples.push(SampleRecord {
            state: 0,
            span_ns: 0,
            time_ns: 50,
            kind: SampleKind::ExecutionSample,
            thread_id: tid,
            stack_id: s2,
            weight: 10,
            chunk_index: 0,
            byte_offset: 0,
        });
        let rec = b.finish();
        let roots = crate::stats::build_call_tree(
            &rec,
            &RawSymbolResolver,
            SymbolDisplayMode::Raw,
            TimeWindow { start_ns: 0, end_ns: 100 },
            None,
            SampleKind::ExecutionSample,
            None,
            true,
            4,
            20,
        ).roots;
        assert_eq!(roots.len(), 1);
        assert_eq!(roots[0].method_id, m_leaf);
        assert_eq!(roots[0].self_weight, 10);
        assert_eq!(roots[0].children.len(), 1);
        assert_eq!(roots[0].children[0].method_id, m_root);
        assert_eq!(roots[0].children[0].self_weight, 0);
        assert!(!roots[0].children[0].has_more);
        let shallow = crate::stats::build_call_tree(
            &rec, &RawSymbolResolver, SymbolDisplayMode::Raw, TimeWindow { start_ns: 0, end_ns: 100 }, None,
            SampleKind::ExecutionSample, None, true, 1, 20,
        ).roots;
        assert!(shallow[0].has_more);
    }

    #[test]
    fn timeline_preserves_sample_units_and_aligns_windows() {
        use crate::query::{WindowDto, full_recording_window};
        use crate::stats::build_timeline;
        let mut b = RecordingBuilder::new("phases", 0);
        b.observe_time(-175_000_000);
        b.observe_time(9);
        let tid = b.intern_thread(1, 1, "main");
        for (time_ns, kind, weight) in [
            (1, SampleKind::ExecutionSample, 1),
            (3, SampleKind::NativeMethodSample, 1),
            (4, SampleKind::ObjectAllocationSample, 8192),
        ] {
            b.samples.push(SampleRecord {
                state: 0,
                span_ns: 0,
                time_ns,
                kind,
                thread_id: tid,
                stack_id: 0,
                weight,
                chunk_index: 0,
                byte_offset: 0,
            });
        }
        for (frame_id, start_ns, end_ns, paused) in [(1, 0, 4, false), (2, 4, 6, true), (3, 6, 15, false)] {
            b.frames.push(FrameRecord {
                start_ns, end_ns, thread_id: tid, frame_id, phase_id: 1, sim_delta_ns: 2,
                paused, time_scale: 1.0, status: "COMPLETE".into(),
            });
        }
        let rec = b.finish();
        let win = WindowDto::from_window(full_recording_window(&rec)).parse().unwrap();
        assert_eq!((win.start_ns, win.end_ns), (0, 10));
        let rows = build_timeline(&rec, win, 3, None, rec.default_source());
        assert_eq!(rows[0].end_ns, "3");
        assert_eq!(rows[0].java_samples, 1);
        assert_eq!(rows[1].sample_count, 2);
        assert_eq!(rows[1].native_samples, 1);
        assert_eq!(rows[1].allocation_bytes, 8192);
        assert_eq!(rows[0].sim_speed_pct, Some(50.0));
        assert_eq!(rows[0].avg_fps, rows[0].low_fps);
        assert!(rows[1].avg_fps.is_none());
        assert!(rows[2].avg_fps.is_none());
    }

    #[test]
    fn worker_stats_prefers_summaries_and_marks_threshold_filtered_spans() {
        use crate::model::{
            ActiveSettingRecord, SpanKind, SpanRecord, StrideBatchSummaryRecord,
        };
        use crate::query::{Coverage, execute_worker_stats};

        let mut b = RecordingBuilder::new("stride_summary", 0);
        let tid = b.intern_thread(1, 1, "main");
        let tag_ai = b.strings.intern("combat.ai");
        let tag_pack = b.strings.intern("render.particle.pack");
        b.observe_time(0);
        b.observe_time(10_000_000);
        b.active_settings.push(ActiveSettingRecord {
            event_name: "stride.Batch".into(),
            setting_name: "threshold".into(),
            value: "250 us".into(),
        });
        b.stride_summaries.push(StrideBatchSummaryRecord {
            time_ns: 1_000_000,
            thread_id: tid,
            scheduler_id: 1,
            frame_id: 1,
            tag: tag_ai,
            batch_count: 2,
            total_tasks: 40,
            total_duration_ns: 320_000,
            max_duration_ns: 200_000,
            small_batch_count: 0,
        });
        b.stride_summaries.push(StrideBatchSummaryRecord {
            time_ns: 1_000_000,
            thread_id: tid,
            scheduler_id: 1,
            frame_id: 1,
            tag: tag_pack,
            batch_count: 10,
            total_tasks: 30,
            total_duration_ns: 500_000,
            max_duration_ns: 300_000,
            small_batch_count: 7,
        });
        b.spans.push(SpanRecord {
            start_ns: 500_000,
            end_ns: 800_000,
            thread_id: tid,
            kind: SpanKind::StrideBatch,
            stack_id: 0,
            label: tag_pack,
            detail: 0,
            primary_id: 1,
            secondary_id: -1,
            count: 8,
            chunk_index: 0,
            byte_offset: 0,
        });
        let rec = b.finish();
        let resp = execute_worker_stats(&rec, None);
        assert_eq!(resp.coverage, Coverage::Complete);
        assert_eq!(resp.data_source, "summary");
        assert_eq!(resp.batch_count, 12);
        assert_eq!(resp.total_tasks, 70);
        assert_eq!(resp.small_batch_count, 7);
        assert_eq!(resp.slow_batch_count, 1);
        assert_eq!(resp.slow_batch_threshold_ns, Some(250_000));
        assert_eq!(resp.by_tag.len(), 2);
        assert_eq!(resp.by_tag[0].tag, "render.particle.pack");
        assert_eq!(resp.by_tag[0].slow_batch_count, 1);
        assert_eq!(resp.by_tag[1].tag, "combat.ai");

        // 无 summary 但有非零阈值时，降级为 Partial + THRESHOLD_FILTERED。
        let mut b2 = RecordingBuilder::new("stride_threshold_only", 0);
        let tid2 = b2.intern_thread(1, 1, "main");
        let tag2 = b2.strings.intern("combat.ai");
        b2.observe_time(0);
        b2.observe_time(10_000_000);
        b2.active_settings.push(ActiveSettingRecord {
            event_name: "stride.Batch".into(),
            setting_name: "threshold".into(),
            value: "250 us".into(),
        });
        b2.spans.push(SpanRecord {
            start_ns: 1_000_000,
            end_ns: 1_400_000,
            thread_id: tid2,
            kind: SpanKind::StrideBatch,
            stack_id: 0,
            label: tag2,
            detail: 0,
            primary_id: 1,
            secondary_id: -1,
            count: 3,
            chunk_index: 0,
            byte_offset: 0,
        });
        let rec2 = b2.finish();
        let resp2 = execute_worker_stats(&rec2, None);
        assert_eq!(resp2.coverage, Coverage::Partial);
        assert_eq!(resp2.data_source, "batch_spans");
        assert!(resp2.limitations.iter().any(|l| l == "THRESHOLD_FILTERED"));
        assert_eq!(resp2.small_batch_count, 1);
    }
}
