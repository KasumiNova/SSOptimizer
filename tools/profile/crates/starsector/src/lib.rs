pub mod classify;
pub mod critical_path;
pub mod mapping;

pub use classify::StarsectorResolver;
pub use critical_path::{InspectFrameResponse, inspect_frame};
pub use mapping::{
    MappingError, TinyMapping, is_invalid_jvm_member_name, sanitize_jvm_member_name,
};

#[cfg(test)]
mod tests {
    use crate::critical_path::inspect_frame;
    use crate::mapping::{TinyMapping, is_invalid_jvm_member_name, sanitize_jvm_member_name};
    use sso_profile_core::model::{
        FrameRecord, NO_STACK, RecordingBuilder, SpanKind, SpanRecord, SubmissionRecord,
    };

    #[test]
    fn sanitize_matches_java_jvm_member_names_rules() {
        assert!(!is_invalid_jvm_member_name("<init>", true));
        assert!(!is_invalid_jvm_member_name("<clinit>", true));
        assert!(is_invalid_jvm_member_name("int.super", true));
        assert!(is_invalid_jvm_member_name("a/b", false));
        let sanitized = sanitize_jvm_member_name("int.super", true);
        assert!(sanitized.starts_with("$sso$"));
        assert_eq!(sanitized.len(), 5 + 64);
        assert_eq!(sanitize_jvm_member_name("normalName", true), "normalName");
    }

    #[test]
    fn tiny_v2_remaps_class_method_descriptor_and_sanitized_alias() {
        let sample = "tiny\t2\t0\tobf\tnamed\n\
c\tcom/fs/graphics/A/class\tcom/fs/graphics/font/FontGlyph\n\
\tm\t()I\tÓ00000\tgetId\n\
\tm\t(Lcom/fs/graphics/A/class;)V\tint.super\tcopyFrom\n";
        let m = TinyMapping::parse_tiny_v2(sample).expect("parse tiny v2");
        let (owner, name, desc, did_map, amb) =
            m.resolve_method("com/fs/graphics/A/class", "Ó00000", "()I", false);
        assert!(did_map);
        assert!(!amb);
        assert_eq!(owner, "com/fs/graphics/font/FontGlyph");
        assert_eq!(name, "getId");
        assert_eq!(desc, "()I");

        let sanitized_name = sanitize_jvm_member_name("int.super", true);
        let (_, name2, desc2, did_map2, _) = m.resolve_method(
            "com/fs/graphics/A/class",
            &sanitized_name,
            "(Lcom/fs/graphics/A/class;)V",
            false,
        );
        assert!(did_map2);
        assert_eq!(name2, "copyFrom");
        assert_eq!(desc2, "(Lcom/fs/graphics/font/FontGlyph;)V");
    }

    #[test]
    fn inspect_frame_matches_cross_frame_backpressure_and_unexplained_gap() {
        // 帧 41 提交 100；帧 42 先分段提交 101，再帧尾提交 102，主线程在 11–15 ms 等待 100；
        // 渲染线程 12–14 ms 回放 100，14–15 ms Present；11–12 ms 无证据保持 unexplained。
        let mut b = RecordingBuilder::new("synth", 0);
        let main_t = b.intern_thread(1, 1, "main");
        let render_t = b.intern_thread(2, 2, "SSOptimizer-Render");
        b.frames.push(FrameRecord {
            start_ns: 0,
            end_ns: 10_000_000,
            thread_id: main_t,
            frame_id: 41,
            phase_id: 1,
            sim_delta_ns: 10_000_000,
            paused: false,
            time_scale: 1.0,
            status: "COMPLETE".to_owned(),
        });
        b.frames.push(FrameRecord {
            start_ns: 10_000_000,
            end_ns: 16_000_000,
            thread_id: main_t,
            frame_id: 42,
            phase_id: 1,
            sim_delta_ns: 6_000_000,
            paused: false,
            time_scale: 1.0,
            status: "COMPLETE".to_owned(),
        });
        b.submissions.push(SubmissionRecord {
            time_ns: 9_000_000,
            queue_id: 1,
            submission_id: 100,
            frame_id: 41,
            kind: "FRAME_END".to_owned(),
            tracked: true,
            depth: 1,
            status: "ENQUEUED".to_owned(),
        });
        b.submissions.push(SubmissionRecord {
            time_ns: 10_500_000,
            queue_id: 1,
            submission_id: 101,
            frame_id: 42,
            kind: "SEGMENT".to_owned(),
            tracked: false,
            depth: 2,
            status: "ENQUEUED".to_owned(),
        });
        b.submissions.push(SubmissionRecord {
            time_ns: 11_000_000,
            queue_id: 1,
            submission_id: 102,
            frame_id: 42,
            kind: "FRAME_END".to_owned(),
            tracked: true,
            depth: 3,
            status: "ENQUEUED".to_owned(),
        });
        let backpressure_lbl = b.strings.intern("BACKPRESSURE");
        let target_det = b.strings.intern("SUBMISSION:SATISFIED");
        b.spans.push(SpanRecord {
            start_ns: 11_000_000,
            end_ns: 15_000_000,
            thread_id: main_t,
            kind: SpanKind::FlareWait,
            stack_id: NO_STACK,
            label: backpressure_lbl,
            detail: target_det,
            primary_id: 42,
            secondary_id: 100,
            count: 1,
            chunk_index: 0,
            byte_offset: 0,
        });
        let completed_lbl = b.strings.intern("COMPLETED");
        let empty = b.strings.intern("");
        b.spans.push(SpanRecord {
            start_ns: 12_000_000,
            end_ns: 14_000_000,
            thread_id: render_t,
            kind: SpanKind::FlareReplay,
            stack_id: NO_STACK,
            label: completed_lbl,
            detail: empty,
            primary_id: 100,
            secondary_id: 1,
            count: 0,
            chunk_index: 0,
            byte_offset: 0,
        });
        let present_act = b.strings.intern("PRESENT_NORMAL");
        let ok_lbl = b.strings.intern("OK");
        b.spans.push(SpanRecord {
            start_ns: 14_000_000,
            end_ns: 15_000_000,
            thread_id: render_t,
            kind: SpanKind::FlarePresent,
            stack_id: NO_STACK,
            label: present_act,
            detail: ok_lbl,
            primary_id: 100,
            secondary_id: -1,
            count: 1,
            chunk_index: 0,
            byte_offset: 0,
        });

        let rec = b.finish();
        let resp = inspect_frame(&rec, 42, 1);
        assert_eq!(resp.waits.len(), 1);
        let w = &resp.waits[0];
        assert_eq!(w.target_id.as_deref(), Some("100"));
        assert_eq!(w.target_source_frame_id.as_deref(), Some("41"));
        assert_eq!(w.target_overlap_ns, "3000000");
        assert_eq!(w.unexplained_ns, "1000000");
        assert_eq!(resp.submissions.len(), 2);
        assert_eq!(resp.referenced_submissions.len(), 1);
        assert_eq!(resp.referenced_submissions[0].submission_id, "100");
    }
}
