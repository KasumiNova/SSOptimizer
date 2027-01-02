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
    fn pool_waits_sum_member_time_and_partition_nested_waits_per_thread() {
        use crate::model::{SpanKind, SpanRecord};
        use crate::query::{Coverage, execute_analyze_waits, execute_summary};
        use std::collections::HashSet;

        let mut b = RecordingBuilder::new("workers", 0);
        let a = b.intern_thread(21, 21, "Stride-1");
        let b_id = b.intern_thread(22, 22, "Stride-2");
        let missing = b.intern_thread(23, 23, "Stride-3");
        let outside = b.intern_thread(24, 24, "Thread-5");
        b.threads[b_id as usize].end_ns = Some(60);
        b.threads[outside as usize].start_ns = Some(110);
        let label = b.strings.intern("BARRIER");
        for (thread_id, kind, start_ns, end_ns) in [
            (a, SpanKind::StrideWait, 10, 50),
            (a, SpanKind::ThreadPark, 20, 40),
            (b_id, SpanKind::ThreadPark, 10, 80),
        ] {
            b.spans.push(SpanRecord {
                start_ns,
                end_ns,
                thread_id,
                kind,
                stack_id: 0,
                label,
                detail: 0,
                primary_id: 0,
                secondary_id: 0,
                count: 1,
                chunk_index: 0,
                byte_offset: 0,
            });
        }
        let rec = b.finish();
        let window = Some(TimeWindow {
            start_ns: 0,
            end_ns: 100,
        });
        let summary = execute_summary("test", "1", &rec, window);
        assert_eq!(
            summary
                .threads
                .iter()
                .filter(|t| t.pool_name.as_deref() == Some("Stride"))
                .count(),
            3
        );
        let ids = HashSet::from([a, b_id, missing, outside]);
        let waits = execute_analyze_waits(&rec, window, Some(&ids));
        assert_eq!(waits.coverage, Coverage::Partial);
        assert_eq!(waits.source.as_deref(), Some("mixed"));
        assert_eq!(waits.denominator_ns, "260");
        assert_eq!(waits.total_wait_ns, "90");
        assert_eq!(waits.unclassified_ns, "170");
        assert_eq!(waits.by_reason_ns["JDK_PARK"], "50");
        assert_eq!(waits.by_reason_ns["STRIDE_BARRIER"], "40");
        let single = execute_analyze_waits(&rec, window, Some(&HashSet::from([a])));
        assert_eq!(single.total_wait_ns, "40");
        assert_eq!(single.coverage, Coverage::Complete);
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

    #[test]
    fn activity_source_scales_execution_merges_waits_and_filters_idle_native_threads() {
        use crate::model::{ActiveSettingRecord, SampleSource, ThreadCpuLoadRecord};
        use crate::stats::build_call_tree;

        let mut b = RecordingBuilder::new("win_activity", 0);
        let main = b.intern_thread(1, 1, "main");
        let awt = b.intern_thread(2, 2, "AWT-Windows");
        let m_tick = b.intern_method("", "com/fs/starfarer/Combat", "advance", "()V");
        let m_park = b.intern_method("", "java/util/concurrent/locks/LockSupport", "park", "()V");
        let m_awt = b.intern_method("", "sun/awt/windows/WToolkit", "eventLoop", "()V");
        let s_tick = b.stacks.intern_node(0, m_tick, 10, 0, 2, false);
        let s_park = b.stacks.intern_node(s_tick, m_park, 20, 0, 2, false);
        let s_awt = b.stacks.intern_node(0, m_awt, -1, 0, 1, false);

        b.active_settings.push(ActiveSettingRecord {
            event_name: "jdk.ExecutionSample".into(),
            setting_name: "period".into(),
            value: "1 ms".into(),
        });
        b.observe_time(0);
        b.observe_time(100_000_000);
        for i in 0..10 {
            b.samples.push(SampleRecord {
                state: 0,
                span_ns: 0,
                time_ns: i * 1_000_000,
                kind: SampleKind::ExecutionSample,
                thread_id: main,
                stack_id: s_tick,
                weight: 1,
                chunk_index: 0,
                byte_offset: 0,
            });
        }
        b.samples.push(SampleRecord {
            state: 0,
            span_ns: 25_000_000,
            time_ns: 20_000_000,
            kind: SampleKind::ThreadPark,
            thread_id: main,
            stack_id: s_park,
            weight: 25_000_000,
            chunk_index: 0,
            byte_offset: 0,
        });
        for i in 0..30 {
            b.samples.push(SampleRecord {
                state: 0,
                span_ns: 0,
                time_ns: i * 1_000_000,
                kind: SampleKind::NativeMethodSample,
                thread_id: awt,
                stack_id: s_awt,
                weight: 1,
                chunk_index: 0,
                byte_offset: 0,
            });
        }
        b.thread_cpu_loads.push(ThreadCpuLoadRecord {
            time_ns: 50_000_000,
            thread_id: awt,
            user: 0.0,
            system: 0.0,
        });
        b.thread_cpu_loads.push(ThreadCpuLoadRecord {
            time_ns: 50_000_000,
            thread_id: main,
            user: 0.4,
            system: 0.05,
        });

        let rec = b.finish();
        assert!(rec.idle_native_threads.contains(&awt));
        assert!(!rec.idle_native_threads.contains(&main));
        assert!(rec.sources.contains(&SampleSource::Activity));

        let win = TimeWindow {
            start_ns: 0,
            end_ns: 100_000_000,
        };
        let hs = compute_hotspots(
            &rec,
            &RawSymbolResolver,
            SymbolDisplayMode::Raw,
            win,
            None,
            SampleSource::Activity,
            HotspotMetric::SelfWeight,
            None,
        );
        // 10 个 1ms 执行样本 = 10_000_000 ns，外加 25_000_000 ns park 等待；AWT-Windows 空闲原生样本被剔除。
        assert_eq!(hs.denominator, 35_000_000);
        let park_row = hs.rows.iter().find(|r| r.method_id == m_park).expect("park row");
        assert_eq!(park_row.weight, 25_000_000);
        assert_eq!(park_row.exec_weight, Some(0));
        assert_eq!(park_row.wait_weight, Some(25_000_000));
        let tick_row = hs.rows.iter().find(|r| r.method_id == m_tick).expect("tick row");
        assert_eq!(tick_row.weight, 10_000_000);
        assert_eq!(tick_row.exec_weight, Some(10_000_000));
        assert_eq!(tick_row.wait_weight, Some(0));
        assert!(hs.rows.iter().all(|r| r.method_id != m_awt));

        let tree = build_call_tree(
            &rec,
            &RawSymbolResolver,
            SymbolDisplayMode::Raw,
            win,
            None,
            SampleSource::Activity,
            None,
            false,
            4,
            20,
        );
        assert_eq!(tree.denominator, 35_000_000);
        assert_eq!(tree.roots.len(), 1);
        assert_eq!(tree.roots[0].exec_weight, Some(10_000_000));
        assert_eq!(tree.roots[0].wait_weight, Some(25_000_000));
    }

    #[test]
    fn scene_peaks_respect_range_and_distinguish_zero_from_missing() {
        let mut b = RecordingBuilder::new("scene", 0);
        for (time_ns, ships, fighters) in [(10, 5, -1), (20, 3, 0), (30, 9, 9)] {
            b.observe_time(time_ns);
            b.scene_stats.push(crate::model::SceneStatsRecord {
                time_ns, frame_id: time_ns, ships, fighters,
                projectiles: -1, missiles: -1, particles: -1,
            });
        }
        let window = TimeWindow { start_ns: 10, end_ns: 30 };
        let result = crate::query::execute_summary("scene", "v1", &b.finish(), Some(window));
        assert_eq!(result.scene_peaks, [("ships".into(), 5), ("fighters".into(), 0)].into());
    }

    #[test]
    fn system_stats_aligns_memory_buckets_and_preserves_missing_dimensions() {
        use crate::model::{
            CpuInfoMetadata, CpuLoadRecord, HeapUsageRecord, PhysicalMemoryRecord,
            ProcessRssRecord,
        };
        use crate::query::{Coverage, execute_system_stats};

        let mut b = RecordingBuilder::new("sys_stats", 0);
        b.cpu_info = Some(CpuInfoMetadata {
            cpu: "x86_64".into(),
            description: "Brand: Intel Core i7-13700H   , Vendor: GenuineIntel\nFamily: 6".into(),
            model: None,
            sockets: 1,
            cores: 14,
            hw_threads: 20,
        });
        b.heap_max_bytes = Some(4_000_000_000);
        b.observe_time(0);
        b.observe_time(3_000_000_000);
        b.cpu_loads.push(CpuLoadRecord {
            time_ns: 1_000_000_000,
            jvm_user: 0.20,
            jvm_system: 0.05,
            machine_total: 0.50,
        });
        b.physical_memories.push(PhysicalMemoryRecord {
            time_ns: 1_050_000_000,
            total_bytes: 16_000_000_000,
            used_bytes: 8_000_000_000,
        });
        b.process_rss.push(ProcessRssRecord {
            time_ns: 1_200_000_000,
            size_bytes: 2_000_000_000,
            peak_bytes: 2_400_000_000,
        });
        b.heap_usages.push(HeapUsageRecord {
            after_gc_id: None,
            time_ns: 1_300_000_000,
            used_bytes: 1_000_000_000,
            committed_bytes: 1_500_000_000,
            max_bytes: 4_000_000_000,
        });
        // 第 2 秒仅提供堆内存，不提供系统 RAM 和 RSS，用于确认缺测不会变成 0%。
        b.heap_usages.push(HeapUsageRecord {
            after_gc_id: None,
            time_ns: 2_100_000_000,
            used_bytes: 2_000_000_000,
            committed_bytes: 2_500_000_000,
            max_bytes: 4_000_000_000,
        });

        let rec = b.finish();
        let resp = execute_system_stats(&rec, None);
        assert_eq!(resp.coverage, Coverage::Complete);
        assert_eq!(
            resp.cpu_info.as_ref().and_then(|c| c.display_model()),
            Some("Intel Core i7-13700H".to_owned())
        );
        assert_eq!(resp.cpu_points.len(), 1);
        assert!((resp.cpu_points[0].machine_pct - 0.50).abs() < 1e-5);
        assert!((resp.cpu_points[0].process_pct - 0.25).abs() < 1e-5);
        assert_eq!(resp.memory_points.len(), 2);
        assert!((resp.memory_points[0].system_pct.unwrap() - 0.50).abs() < 1e-6);
        assert!((resp.memory_points[0].process_pct.unwrap() - 0.125).abs() < 1e-6);
        assert!((resp.memory_points[0].heap_pct.unwrap() - 0.25).abs() < 1e-6);
        assert!(resp.memory_points[1].system_pct.is_none());
        assert!(resp.memory_points[1].process_pct.is_none());
        assert!((resp.memory_points[1].heap_pct.unwrap() - 0.50).abs() < 1e-6);
    }

    #[test]
    fn memory_snapshots_use_latest_observations_and_distinguish_zero_from_missing() {
        use crate::model::{HeapUsageRecord, MemoryPoolRecord};
        use crate::query::{Coverage, execute_system_stats};

        let mut b = RecordingBuilder::new("pools", 0);
        b.observe_time(0);
        b.observe_time(100);
        let name = b.strings.intern("Eden");
        for (time_ns, used_bytes, after_gc_used_bytes) in [(80, 7, 5), (40, 3, 0), (20, 1, -1)] {
            b.memory_pools.push(MemoryPoolRecord {
                name,
                heap: true,
                time_ns,
                used_bytes,
                after_gc_used_bytes,
                max_bytes: -1,
                committed_bytes: 10,
            });
        }
        for (time_ns, after_gc_id, used_bytes) in [(5, Some(1), 4), (33, Some(2), 0), (45, None, 8)] {
            b.gc_heap_summaries.push(HeapUsageRecord {
                time_ns,
                after_gc_id,
                used_bytes,
                committed_bytes: -1,
                max_bytes: -1,
            });
        }
        b.heap_usages.push(HeapUsageRecord {
            time_ns: 52,
            after_gc_id: None,
            used_bytes: 11,
            committed_bytes: 16,
            max_bytes: 32,
        });
        let rec = b.finish();
        let query = |start_ns, end_ns| execute_system_stats(&rec, Some(TimeWindow { start_ns, end_ns }));
        let selected = query(10, 80);
        assert_eq!(selected.memory_snapshots.len(), 2);
        let heap = &selected.memory_snapshots[0];
        assert_eq!(heap.used_bytes, "11");
        assert_eq!(heap.after_gc_id, Some(2));
        assert_eq!(heap.after_gc_used_bytes.as_deref(), Some("0"));
        let eden = &selected.memory_snapshots[1];
        assert_eq!(eden.name.as_deref(), Some("Eden"));
        assert_eq!(eden.used_bytes, "3");
        assert_eq!(eden.after_gc_used_bytes.as_deref(), Some("0"));
        assert!(eden.max_bytes.is_none());
        let pool_only = query(10, 33);
        assert_eq!(pool_only.coverage, Coverage::Partial);
        assert!(pool_only.memory_snapshots[0].after_gc_used_bytes.is_none());
        let before_only = query(45, 52);
        assert!(before_only.memory_snapshots[0].after_gc_used_bytes.is_none());
        assert!(before_only.memory_points[0].heap_committed_bytes.is_none());
        assert_eq!(before_only.memory_points[0].heap_used_bytes.as_deref(), Some("8"));
    }

    #[test]
    fn system_stats_ignores_nan_negative_and_clusters_across_second_boundary() {
        use crate::model::{
            CpuLoadRecord, HeapUsageRecord, PhysicalMemoryRecord, ProcessRssRecord,
        };
        use crate::query::execute_system_stats;

        let mut b = RecordingBuilder::new("sys_edge", 0);
        b.observe_time(0);
        b.observe_time(3_000_000_000);
        // NaN 和负值 CPU 读数应被跳过，不能污染均值或伪造 0%。
        b.cpu_loads.push(CpuLoadRecord {
            time_ns: 500_000_000,
            jvm_user: f32::NAN,
            jvm_system: 0.0,
            machine_total: 0.4,
        });
        b.cpu_loads.push(CpuLoadRecord {
            time_ns: 800_000_000,
            jvm_user: -1.0,
            jvm_system: 0.0,
            machine_total: -1.0,
        });
        b.cpu_loads.push(CpuLoadRecord {
            time_ns: 1_000_000_000,
            jvm_user: 0.3,
            jvm_system: 0.1,
            machine_total: 0.6,
        });
        // 跨越 1.000s 整秒边界（0.998s、1.002s、1.005s）且 used_bytes = -1（缺测）。
        b.physical_memories.push(PhysicalMemoryRecord {
            time_ns: 998_000_000,
            total_bytes: 16_000_000_000,
            used_bytes: -1,
        });
        b.process_rss.push(ProcessRssRecord {
            time_ns: 1_002_000_000,
            size_bytes: 4_000_000_000,
            peak_bytes: 4_000_000_000,
        });
        b.heap_usages.push(HeapUsageRecord {
            after_gc_id: None,
            time_ns: 1_005_000_000,
            used_bytes: 1_000_000_000,
            committed_bytes: 2_000_000_000,
            max_bytes: 4_000_000_000,
        });

        let rec = b.finish();
        let resp = execute_system_stats(&rec, None);
        assert_eq!(resp.cpu_points.len(), 1);
        assert!((resp.summary.avg_machine_cpu_pct.unwrap() - 0.6).abs() < 1e-5);
        // 跨整秒边界的三类事件应聚成 1 个点；used_bytes = -1 必须保持 system_pct 为 None。
        assert_eq!(resp.memory_points.len(), 1);
        assert!(resp.memory_points[0].system_pct.is_none());
        assert!((resp.memory_points[0].process_pct.unwrap() - 0.25).abs() < 1e-6);
        assert!((resp.memory_points[0].heap_pct.unwrap() - 0.25).abs() < 1e-6);
    }

    #[test]
    fn idle_native_filter_preserves_main_io_and_active_multicore_native_workers() {
        use crate::model::{
            ActiveSettingRecord, CpuInfoMetadata, SampleSource, ThreadCpuLoadRecord,
            is_idle_native_sample,
        };

        let mut b = RecordingBuilder::new("multicore_native", 0);
        b.cpu_info = Some(CpuInfoMetadata {
            cpu: "x86_64".into(),
            description: "Brand: AMD Ryzen 9 9950X, Vendor: AuthenticAMD".into(),
            model: None,
            sockets: 1,
            cores: 16,
            hw_threads: 32,
        });
        b.active_settings.push(ActiveSettingRecord {
            event_name: "jdk.ExecutionSample".into(),
            setting_name: "period".into(),
            value: "1 ms".into(),
        });
        let main = b.intern_thread(1, 1, "main");
        let native_worker = b.intern_thread(10, 10, "OpenAL-Audio");
        let m_read = b.intern_method("", "java/io/FileInputStream", "readBytes", "([BII)I");
        let m_mix = b.intern_method("", "org/lwjgl/openal/AL10", "alSourcePlay", "(I)V");
        let s_read = b.stacks.intern_node(0, m_read, -1, 0, 1, false);
        let s_mix = b.stacks.intern_node(0, m_mix, -1, 0, 1, false);

        b.observe_time(0);
        b.observe_time(50_000_000);
        b.samples.push(SampleRecord {
            state: 0,
            span_ns: 0,
            time_ns: 10_000_000,
            kind: SampleKind::NativeMethodSample,
            thread_id: main,
            stack_id: s_read,
            weight: 1,
            chunk_index: 0,
            byte_offset: 0,
        });
        for i in 0..20 {
            b.samples.push(SampleRecord {
                state: 0,
                span_ns: 0,
                time_ns: i * 1_000_000,
                kind: SampleKind::NativeMethodSample,
                thread_id: native_worker,
                stack_id: s_mix,
                weight: 1,
                chunk_index: 0,
                byte_offset: 0,
            });
        }
        // 在 32 线程处理器上，0.004 相当于单核 12.8% 占用，不应被误判为空闲线程。
        for t in [10_000_000, 20_000_000] {
            b.thread_cpu_loads.push(ThreadCpuLoadRecord {
                time_ns: t,
                thread_id: native_worker,
                user: 0.004,
                system: 0.0,
            });
        }

        let rec = b.finish();
        assert!(!rec.idle_native_threads.contains(&native_worker));
        assert!(
            !is_idle_native_sample(&rec, &rec.samples[0]),
            "main thread FileInputStream.readBytes must not be filtered out"
        );
        assert!(
            SampleSource::Activity.matches_sample(&rec, &rec.samples[0])
                || rec.samples[0].kind == SampleKind::NativeMethodSample
        );
    }

    #[test]
    fn render_stats_summarizes_replay_present_and_shared_context_timings() {
        use crate::model::{
            AuxGlSyncEventRecord, FlarePresentTimingRecord, FlareReplayTimingRecord,
            SharedContextEventRecord,
        };
        use crate::query::{Coverage, execute_render_stats, recording_capabilities};

        let mut b = RecordingBuilder::new("render_timings", 0);
        let render = b.intern_thread(10, 10, "SSOptimizer-Render");
        let aux = b.intern_thread(20, 20, "BoxUtil-Rendering");
        b.observe_time(0);
        b.observe_time(20_000_000);
        b.replay_timings.push(FlareReplayTimingRecord {
            start_ns: 1_000_000,
            end_ns: 3_000_000,
            submission_id: 1,
            slice_index: 0,
            queue_delay_ns: -500,
            lock_wait_ns: 200_000,
            tail_overhead_ns: 100_000,
        });
        b.replay_timings.push(FlareReplayTimingRecord {
            start_ns: 5_000_000,
            end_ns: 8_000_000,
            submission_id: 2,
            slice_index: 0,
            queue_delay_ns: 4_000_000,
            lock_wait_ns: 300_000,
            tail_overhead_ns: 500_000,
        });
        b.present_timings.push(FlarePresentTimingRecord {
            start_ns: 2_000_000,
            end_ns: 2_900_000,
            submission_id: 1,
            swap_buffers_ns: 600_000,
            pump_events_ns: 150_000,
        });
        b.present_timings.push(FlarePresentTimingRecord {
            start_ns: 6_000_000,
            end_ns: 6_800_000,
            submission_id: 2,
            swap_buffers_ns: -1,
            pump_events_ns: 250_000,
        });
        b.shared_context_events.push(SharedContextEventRecord {
            start_ns: 500_000,
            end_ns: 900_000,
            thread_id: aux,
            java_thread_id: 20,
            thread_name: "BoxUtil-Rendering".into(),
            action: "CREATE".into(),
            shared_lock_active: false,
            outcome: "OK".into(),
        });
        b.aux_gl_sync_events.push(AuxGlSyncEventRecord {
            start_ns: 4_000_000,
            end_ns: 5_500_000,
            thread_id: render,
            java_thread_id: 20,
            thread_name: "BoxUtil-Rendering".into(),
            operation: "glClientWaitSync".into(),
            duration_ns: 1_500_000,
            lock_wait_ns: 250_000,
            outcome: "OK".into(),
        });

        let rec = b.finish();
        assert_eq!(recording_capabilities(&rec).render_stats, Coverage::Complete);
        let resp = execute_render_stats(&rec, None);
        assert_eq!(resp.coverage, Coverage::Complete);
        let replay = resp.replay_timing.expect("replayTiming");
        assert_eq!(replay.slices, 2);
        assert!((replay.avg_queue_delay_ms - 2.0).abs() < 1e-6);
        assert!((replay.p99_queue_delay_ms - 4.0).abs() < 1e-6);
        assert!((replay.total_lock_wait_ms - 0.5).abs() < 1e-6);
        assert!((replay.max_tail_overhead_ms - 0.5).abs() < 1e-6);

        let present = resp.present_timing.expect("presentTiming");
        assert_eq!(present.presents, 2);
        assert!((present.avg_swap_buffers_ms.unwrap() - 0.6).abs() < 1e-6);
        assert!((present.avg_pump_events_ms.unwrap() - 0.2).abs() < 1e-6);

        let shared = resp.shared_context.expect("sharedContext");
        assert_eq!(shared.lifecycle_events, 1);
        assert_eq!(shared.by_action.get("CREATE"), Some(&1));
        assert_eq!(shared.slow_aux_sync_count, 1);
        assert_eq!(shared.by_operation.get("glClientWaitSync"), Some(&1));
        assert!((shared.total_aux_sync_ms - 1.5).abs() < 1e-6);
        assert!((shared.total_aux_lock_wait_ms - 0.25).abs() < 1e-6);
    }
}
