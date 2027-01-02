//! 浏览器入门录制。只合成输入事件，使用与导入 JFR 相同的索引、分类与统计。
use sso_profile_core::mod_index::ModClasses;
use sso_profile_core::model::{
    ActiveSettingRecord, CpuInfoMetadata, CpuLoadRecord, FlareStatsRecord, FrameRecord,
    HeapUsageRecord, MemoryPoolRecord, MemoryStatsRecord, PhaseRecord, PhysicalMemoryRecord, ProcessRssRecord,
    Recording, RecordingBuilder, SampleKind, SampleRecord, SpanKind, SpanRecord,
    StrideBatchSummaryRecord, SubmissionRecord,
};

pub fn combat() -> Recording {
    let mut b = RecordingBuilder::new("Combat simulation", 0);
    let main = b.intern_thread(1, 1, "main");
    let render = b.intern_thread(2, 2, "SSOptimizer-Render");
    let workers = [
        b.intern_thread(3, 3, "Stride-1"),
        b.intern_thread(4, 4, "Stride-2"),
    ];
    let mut path = |parent, owner: &str, name: &str| {
        let method = b.intern_method("", owner, name, "()V");
        b.stacks.intern_node(parent, method, -1, -1, 0, false)
    };
    let root = path(0, "com/fs/starfarer/StarfarerLauncher", "main");
    let loop_id = path(root, "com/fs/starfarer/AppDriver", "run");
    let tick = path(loop_id, "com/fs/starfarer/combat/CombatEngine", "advance");
    let fleet = path(tick, "com/fs/starfarer/combat/ai/FleetAI", "advance");
    let target = path(fleet, "com/fs/starfarer/combat/ai/ShipAI", "selectTarget");
    // 同一包中同时有游戏类和模组类，仅清单明确列出的类获得模组标签。
    const MOD_AI: &str = "com/fs/starfarer/combat/ai/VanguardAI";
    let move_ship = path(fleet, MOD_AI, "computeVelocity");
    let grid = path(tick, "com/fs/starfarer/combat/CollisionGrid", "query");
    let hit = path(grid, "com/fs/starfarer/combat/CollisionUtils", "intersect");
    let paint = path(loop_id, "com/fs/starfarer/combat/CombatEngine", "render");
    let sprites = path(
        paint,
        "github/kasuminova/ssoptimizer/common/render/SpriteBatch",
        "flush",
    );
    let particles = path(paint, "com/fs/graphics/particle/ParticleEngine", "render");
    let replay = path(0, "github/kasuminova/flare2d/RenderQueueImpl", "run");
    let stream = path(
        replay,
        "github/kasuminova/flare2d/StreamingRingBufferImpl",
        "upload",
    );
    let draw = path(
        replay,
        "github/kasuminova/flare2d/bridge/opengl/VertexStream",
        "replayBody",
    );
    let sync = path(replay, "org/lwjgl/opengl/GL32C", "glFenceSync");
    let wait_park = path(
        paint,
        "java/util/concurrent/locks/LockSupport",
        "parkNanos",
    );
    let parallel = path(
        0,
        "github/kasuminova/stride/StrideSchedulerImpl",
        "drainSlot",
    );
    let weapons = path(parallel, "com/fs/starfarer/combat/ai/WeaponAI", "advance");

    b.cpu_info = Some(CpuInfoMetadata {
        cpu: "x86_64".into(),
        description: "Brand: AMD Ryzen 7 7800X3D 8-Core Processor, Vendor: AuthenticAMD".into(),
        model: None,
        sockets: 1,
        cores: 8,
        hw_threads: 16,
    });
    b.environment = Some(sso_profile_core::model::EnvironmentMetadata {
        session_id: 1, os_name: "Linux".into(), os_arch: "amd64".into(), cpu_cores: 16, cpu_model: None,
        java_version: "25".into(), jvm_options: Some(vec!["-Xmx8g".into(), "-XX:+UseG1GC".into()]),
        gl_vendor: "AMD".into(), gl_renderer: "Radeon RX 7800 XT".into(), gl_version: "4.6".into(),
        flare_tier: "TIER1".into(), driver_profile: Some("AMD".into()),
        shared_context_lock_active: Some(false), process_affinity_mask: Some("0xFFFF".into()),
        affinity_cores: Some(16), process_priority: Some("nice=0".into()), eco_qos: None,
        main_thread_priority: Some("nice=0,java=5".into()),
        render_thread_priority: Some("nice=0,java=5".into()),
        width_px: 2560, height_px: 1440, ui_scale: 1.0, vsync: false,
        max_fps: 160, sso_flags_digest: String::new(), mod_count: 1, mod_list_sha256: String::new(),
        mods_summary: "demo_vanguard@1.0".into(),
    });
    b.upsert_mod_source(sso_profile_core::model::ModCodeSourceRecord {
        mod_id: "demo_vanguard".into(), mod_name: "Vanguard Tactics".into(), mod_version: "1.0".into(),
        jar_name: "vanguard.jar".into(), package_prefixes: Vec::new(),
    });
    let heap_max = 8 * 1024 * 1024 * 1024;
    b.heap_max_bytes = Some(heap_max);
    b.active_settings.push(ActiveSettingRecord {
        event_name: "jdk.ExecutionSample".into(),
        setting_name: "period".into(),
        value: "1 ms".into(),
    });

    let mut seed = 289u32;
    let mut random = |n: u32| {
        seed = seed.wrapping_mul(1664525).wrapping_add(1013904223);
        (seed >> 8) % n
    };
    let mut t = 0;
    b.observe_time(t);
    b.phases.push(PhaseRecord {
        time_ns: t,
        phase_id: 1,
        parent_phase_id: -1,
        kind: "COMBAT".into(),
        boundary: "BEGIN".into(),
    });
    let old_gen = 2_300_000_000;
    let survivor = 100_000_000;
    for frame_id in 1..=9000 {
        let worker = workers[(frame_id - 1) as usize % workers.len()];
        let phase = frame_id as f64;
        let pressure = (phase / 435.).sin() + 0.56 * (phase / 117.).sin();
        let spike = if random(113) == 0 {
            7000 + random(26000)
        } else {
            0
        };
        let dt = 1000 * (10500 + (pressure * 2050.) as i64 + i64::from(random(4200) + spike));
        let end = t + dt;
        b.frames.push(FrameRecord {
            start_ns: t,
            end_ns: end,
            thread_id: main,
            frame_id,
            phase_id: 1,
            sim_delta_ns: dt.min(16_666_667),
            paused: false,
            time_scale: 1.,
            status: "COMPLETE".into(),
        });
        let count = (9. + 3. * (phase / 263.).cos() + 1.5 * (phase / 51.).sin()) as i64
            + i64::from(random(6));
        for i in 0..count {
            let (thread_id, stack_id, kind) = match random(100) {
                0..=19 => (main, target, SampleKind::ExecutionSample),
                20..=31 => (main, move_ship, SampleKind::ExecutionSample),
                32..=44 => (main, hit, SampleKind::ExecutionSample),
                45..=49 => (main, tick, SampleKind::ExecutionSample),
                50..=62 => (main, sprites, SampleKind::ExecutionSample),
                63..=70 => (main, particles, SampleKind::ExecutionSample),
                71..=79 => (render, draw, SampleKind::ExecutionSample),
                80..=85 => (render, stream, SampleKind::ExecutionSample),
                86..=90 => (render, sync, SampleKind::NativeMethodSample),
                91..=92 => (main, particles, SampleKind::ObjectAllocationSample),
                _ => (worker, weapons, SampleKind::ExecutionSample),
            };
            b.samples.push(SampleRecord {
                state: 0,
                span_ns: 0,
                time_ns: t + dt * i / count,
                thread_id,
                stack_id,
                kind,
                weight: if kind == SampleKind::ObjectAllocationSample {
                    4096
                } else {
                    1
                },
                chunk_index: 0,
                byte_offset: 0,
            });
            *b.event_type_counts
                .entry(kind.event_name().into())
                .or_default() += 1;
        }
        let tag_ai = b.strings.intern("combat.ai");
        let tag_entity = b.strings.intern("render.entity.mixed");
        let tag_pack = b.strings.intern("render.particle.pack");
        let mut span = |thread_id, kind, start_ns, end_ns, label: &str, count| {
            let label = b.strings.intern(label);
            b.spans.push(SpanRecord {
                start_ns,
                end_ns,
                kind,
                thread_id,
                label,
                count,
                primary_id: frame_id,
                secondary_id: -1,
                detail: 0,
                stack_id: 0,
                chunk_index: 0,
                byte_offset: 0,
            });
        };
        let split = t + dt * 6 / 10;
        span(main, SpanKind::SsoWork, t, split, "ADVANCE", 1);
        span(main, SpanKind::SsoWork, split, end - dt / 10, "RENDER", 1);
        b.stride_summaries.push(StrideBatchSummaryRecord {
            time_ns: end,
            thread_id: main,
            scheduler_id: 1,
            frame_id,
            tag: tag_ai,
            batch_count: 1,
            total_tasks: 48,
            total_duration_ns: (split - t) / 2,
            max_duration_ns: (split - t) / 2,
            small_batch_count: 0,
        });
        b.stride_summaries.push(StrideBatchSummaryRecord {
            time_ns: end,
            thread_id: main,
            scheduler_id: 1,
            frame_id,
            tag: tag_entity,
            batch_count: 2,
            total_tasks: 18,
            total_duration_ns: (end - split) / 3,
            max_duration_ns: (end - split) / 4,
            small_batch_count: 0,
        });
        b.stride_summaries.push(StrideBatchSummaryRecord {
            time_ns: end,
            thread_id: main,
            scheduler_id: 1,
            frame_id,
            tag: tag_pack,
            batch_count: 6,
            total_tasks: 22,
            total_duration_ns: 240_000,
            max_duration_ns: 80_000,
            small_batch_count: 4,
        });
        if split - t >= 250_000 {
            span(main, SpanKind::StrideBatch, t, split, "combat.ai", 48);
        }
        span(main, SpanKind::StrideSlice, t, split, "CALLER", 15);
        span(worker, SpanKind::StrideSlice, t, split, "WORKER", 33);
        span(
            main,
            SpanKind::StrideWait,
            split - dt / 15,
            split,
            "JOIN",
            1,
        );
        span(
            main,
            SpanKind::FlareWait,
            end - dt / 10,
            end,
            "FRAME_LIMIT",
            1,
        );
        span(render, SpanKind::FlareWait, t, t + dt / 4, "QUEUE_EMPTY", 1);
        span(
            render,
            SpanKind::FlareReplay,
            t + dt / 4,
            end,
            "COMPLETE",
            0,
        );
        if frame_id % 487 == 0 {
            let gc_end = t + 1_000_000 + i64::from(random(6000000));
            span(0, SpanKind::GcPause, t, gc_end, "GC", 1);
            b.gc_heap_summaries.push(HeapUsageRecord {
                time_ns: gc_end,
                after_gc_id: Some((frame_id / 487) as u32),
                used_bytes: old_gen + survivor,
                committed_bytes: 4_800_000_000,
                max_bytes: heap_max,
            });
        }
        b.submissions.push(SubmissionRecord {
            time_ns: t,
            queue_id: 1,
            submission_id: frame_id,
            frame_id,
            kind: "FRAME".into(),
            tracked: true,
            depth: 1,
            status: "COMPLETE".into(),
        });
        b.flare_stats.push(FlareStatsRecord {
            time_ns: t,
            submission_id: frame_id,
            draws: 630 + random(270) as i32,
            batches: 95,
            breaks_by_reason: "TEXTURE=65,BLEND=29".into(),
            uploaded_bytes: 131072,
            wraps: 0,
            fences_created: 1,
            fence_wait_ns: 0,
            state_changes: 128,
            blocking_calls: 0,
            top_blocking_site: String::new(),
            top_blocking_pname: String::new(),
        });
        if frame_id % 60 == 0 {
            b.memory_stats.push(MemoryStatsRecord {
                time_ns: t,
                frame_id,
                direct_used_bytes: 268435456 + i64::from(random(10485760)),
                direct_count: 128,
                ring_allocated_bytes: 16777216,
                ring_peak_bytes: 12582912,
                tex_resident_bytes: 805306368,
            });
            let wave = (phase / 500.0).sin() * 0.08 + (phase / 190.0).cos() * 0.04;
            let jvm_user = (0.28 + wave).clamp(0.08, 0.72) as f32;
            let jvm_system = (0.04 + wave.abs() * 0.2).clamp(0.01, 0.15) as f32;
            let machine_total = (jvm_user + jvm_system + 0.12 + (random(40) as f32) * 0.002).clamp(0.1, 0.96);
            b.cpu_loads.push(CpuLoadRecord {
                time_ns: t,
                jvm_user,
                jvm_system,
                machine_total,
            });
            let total_ram: i64 = 32 * 1024 * 1024 * 1024;
            let eden = frame_id % 487 * 3_400_000 + i64::from(random(60_000_000));
            let heap_used = old_gen + survivor + eden;
            let heap_committed = 4_800_000_000;
            for (name, heap, used, committed, max, after_gc) in [
                ("G1 Eden Space", true, eden, 1_800_000_000, -1, 0),
                ("G1 Survivor Space", true, survivor, 120_000_000, -1, survivor),
                ("G1 Old Gen", true, old_gen, 2_880_000_000, heap_max, old_gen),
                ("", false, 358_000_000, 398_000_000, -1, -1),
                ("Metaspace", false, 242_000_000, 260_000_000, -1, -1),
                ("Compressed Class Space", false, 32_000_000, 38_000_000, 1 << 30, -1),
                ("Code Cache", false, 84_000_000, 100_000_000, 256 << 20, -1),
            ] {
                b.memory_pools.push(MemoryPoolRecord {
                    time_ns: t,
                    name: b.strings.intern(name),
                    heap,
                    used_bytes: used,
                    committed_bytes: committed,
                    max_bytes: max,
                    after_gc_used_bytes: if frame_id >= 487 { after_gc } else { -1 },
                });
            }
            let proc_rss: i64 = heap_committed + 1_350_000_000 + i64::from(random(40_000_000));
            let sys_used: i64 = proc_rss + 9_200_000_000 + i64::from(random(120_000_000));
            b.physical_memories.push(PhysicalMemoryRecord {
                time_ns: t,
                total_bytes: total_ram,
                used_bytes: sys_used,
            });
            b.process_rss.push(ProcessRssRecord {
                time_ns: t,
                size_bytes: proc_rss,
                peak_bytes: proc_rss + 128_000_000,
            });
            b.heap_usages.push(HeapUsageRecord {
                after_gc_id: None,
                time_ns: t,
                used_bytes: heap_used,
                committed_bytes: heap_committed,
                max_bytes: heap_max,
            });
        }
        if frame_id % 8 == 0 {
            let park_ns = (dt / 10).max(500_000) as u64;
            b.samples.push(SampleRecord {
                state: 0,
                span_ns: park_ns as i64,
                time_ns: end - park_ns as i64,
                thread_id: main,
                stack_id: wait_park,
                kind: SampleKind::ThreadPark,
                weight: park_ns,
                chunk_index: 0,
                byte_offset: 0,
            });
            *b.event_type_counts
                .entry(SampleKind::ThreadPark.event_name().into())
                .or_default() += 1;
        }
        t = end;
    }
    b.observe_time(t);
    for (name, count) in [
        ("sso.Frame", b.frames.len()),
        ("flare2d.Stats", b.flare_stats.len()),
        ("sso.MemoryStats", b.memory_stats.len()),
        ("sso.MemoryPool", b.memory_pools.len()),
        ("jdk.GCHeapSummary", b.gc_heap_summaries.len()),
        ("flare2d.Submission", b.submissions.len()),
        ("sso.Phase", b.phases.len()),
        ("stride.BatchSummary", b.stride_summaries.len()),
        ("jdk.CPUInformation", 1),
        ("jdk.CPULoad", b.cpu_loads.len()),
        ("jdk.PhysicalMemory", b.physical_memories.len()),
        ("jdk.ResidentSetSize", b.process_rss.len()),
        ("jdk.GCHeapMemoryUsage", b.heap_usages.len()),
    ] {
        b.event_type_counts.insert(name.into(), count as u64);
    }
    for s in &b.spans {
        let name = match s.kind {
            SpanKind::SsoWork => "sso.Work",
            SpanKind::GcPause => "jdk.GCPhasePause",
            SpanKind::StrideSlice => "stride.Slice",
            SpanKind::StrideBatch => "stride.Batch",
            SpanKind::StrideWait => "stride.Wait",
            SpanKind::FlareWait => "flare2d.Wait",
            SpanKind::FlareReplay => "flare2d.Replay",
            _ => unreachable!(),
        };
        *b.event_type_counts.entry(name.into()).or_default() += 1;
    }
    let mut rec = b.finish();
    rec.apply_mod_index(vec![ModClasses {
        id: "demo_vanguard".into(),
        name: "Vanguard Tactics".into(),
        classes: vec![MOD_AI.into()],
    }])
    .expect("the built-in combat example must have a valid class index");
    rec
}
