//! 浏览器入门录制。只合成输入事件，使用与导入 JFR 相同的索引、分类与统计。
use sso_profile_core::mod_index::ModClasses;
use sso_profile_core::model::{
    FlareStatsRecord, FrameRecord, MemoryStatsRecord, PhaseRecord, Recording, RecordingBuilder,
    SampleKind, SampleRecord, SpanKind, SpanRecord, StrideBatchSummaryRecord, SubmissionRecord,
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
    let parallel = path(
        0,
        "github/kasuminova/stride/StrideSchedulerImpl",
        "drainSlot",
    );
    let weapons = path(parallel, "com/fs/starfarer/combat/ai/WeaponAI", "advance");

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
            span(
                0,
                SpanKind::GcPause,
                t,
                t + 1_000_000 + i64::from(random(6000000)),
                "GC",
                1,
            );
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
        }
        t = end;
    }
    b.observe_time(t);
    for (name, count) in [
        ("sso.Frame", b.frames.len()),
        ("flare2d.Stats", b.flare_stats.len()),
        ("sso.MemoryStats", b.memory_stats.len()),
        ("flare2d.Submission", b.submissions.len()),
        ("sso.Phase", b.phases.len()),
        ("stride.BatchSummary", b.stride_summaries.len()),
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
