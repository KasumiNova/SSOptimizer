use crate::mapping::TinyMapping;
use sso_profile_core::model::{MethodId, Recording};
use sso_profile_core::stats::{ResolvedSymbol, SymbolDisplayMode, SymbolResolver};

/// Starsector 专用符号映射、三维语义标记与基于 `sso.ModCodeSource` 的可信模组归属器。
pub struct StarsectorResolver {
    mapping: Option<TinyMapping>,
    recording_is_named: bool,
}

impl StarsectorResolver {
    pub fn new(mapping: Option<TinyMapping>, recording_is_named: bool) -> Self {
        Self {
            mapping,
            recording_is_named,
        }
    }

    pub fn for_recording(rec: &Recording, mapping: Option<TinyMapping>) -> Self {
        let is_named = rec
            .session
            .as_ref()
            .map(|s| s.namespace.eq_ignore_ascii_case("named"))
            .unwrap_or(false);
        Self::new(mapping, is_named)
    }

    pub fn has_mapping(&self) -> bool {
        self.mapping.is_some()
    }
}

impl SymbolResolver for StarsectorResolver {
    fn resolve(&self, rec: &Recording, method_id: MethodId, mode: SymbolDisplayMode) -> ResolvedSymbol {
        let (raw_owner, raw_name, raw_desc) = rec
            .method_parts(method_id)
            .unwrap_or(("<unknown>", "<unknown>", ""));

        let (mapped_owner, mapped_name, mapped_desc, mapped, ambiguous) = match &self.mapping {
            Some(m) => m.resolve_method(raw_owner, raw_name, raw_desc, self.recording_is_named),
            None => (
                raw_owner.replace('.', "/"),
                raw_name.to_owned(),
                raw_desc.to_owned(),
                false,
                false,
            ),
        };

        let display = TinyMapping::format_display(
            mode,
            raw_owner,
            raw_name,
            raw_desc,
            &mapped_owner,
            &mapped_name,
            &mapped_desc,
            mapped,
        );

        let dotted_owner = mapped_owner.replace('/', ".");
        let (subsystem, phase_tag, work_type, rule_id) = classify_symbol(&dotted_owner, &mapped_name);
        let mod_id = match_trusted_mod_source(rec, &dotted_owner);

        ResolvedSymbol {
            raw_owner: raw_owner.replace('.', "/"),
            raw_name: raw_name.to_owned(),
            raw_descriptor: raw_desc.to_owned(),
            display,
            mapped,
            ambiguous,
            subsystem: subsystem.to_owned(),
            phase_tag: phase_tag.to_owned(),
            work_type: work_type.to_owned(),
            mod_id,
            rule_id: rule_id.map(str::to_owned),
        }
    }
}

fn classify_symbol(
    owner: &str,
    method: &str,
) -> (&'static str, &'static str, &'static str, Option<&'static str>) {
    // 1. 精确方法规则优先
    if owner == "com.fs.starfarer.combat.CombatEngine" && (method == "advance" || method == "advanceInner") {
        return ("combat_sim", "advance", "logic", Some("rule.combat.engine_advance"));
    }
    if owner == "com.fs.starfarer.combat.CombatEngine" && method.starts_with("render") {
        return ("combat_render", "render", "record", Some("rule.combat.engine_render"));
    }
    if owner.ends_with("ParticleBatchGl") && method == "encodeSegment" {
        return ("particles", "render", "encode", Some("rule.render.particle_encode"));
    }
    if owner.ends_with("VertexStream") && method == "replayBody" {
        return ("flare2d_legacy_replay", "replay", "legacy_replay", Some("rule.glbridge.vertex_stream_replay"));
    }
    if owner.ends_with("StreamingRingBufferImpl") && (method == "write" || method == "upload") {
        return ("flare2d_streaming", "replay", "buffer_upload", Some("rule.flare2d.ring_write"));
    }
    if owner.ends_with("GL32C") && method == "glFenceSync" {
        return ("opengl_sync", "replay", "fence_create", Some("rule.gl.fence_sync"));
    }
    if owner.ends_with("StrideSchedulerImpl") && method == "waitForCompletion" {
        return ("stride_scheduler", "parallel", "join_wait", Some("rule.stride.join_wait"));
    }
    if owner.ends_with("StrideSchedulerImpl") && (method == "drainSlot" || method == "executeClaimed") {
        return ("stride_scheduler", "parallel", "worker_exec", Some("rule.stride.worker_exec"));
    }

    // 2. 子系统包前缀归类
    if owner.starts_with("github.kasuminova.flare2d.bridge.opengl.") {
        return ("flare2d_glbridge", "render", "bridge", Some("rule.pkg.glbridge"));
    }
    if owner.starts_with("github.kasuminova.flare2d.") {
        return ("flare2d_core", "replay", "modern_render", Some("rule.pkg.flare2d"));
    }
    if owner.starts_with("github.kasuminova.stride.") {
        return ("stride_scheduler", "parallel", "schedule", Some("rule.pkg.stride"));
    }
    if owner.starts_with("github.kasuminova.ssoptimizer.common.font.") {
        return ("font_render", "render", "text", Some("rule.pkg.sso_font"));
    }
    if owner.starts_with("github.kasuminova.ssoptimizer.common.render.particle.")
        || owner.starts_with("com.fs.graphics.particle.")
    {
        return ("particles", "render", "particle", Some("rule.pkg.particles"));
    }
    if owner.starts_with("github.kasuminova.ssoptimizer.common.render.") {
        return ("sso_render", "render", "optimize", Some("rule.pkg.sso_render"));
    }
    if owner.starts_with("github.kasuminova.ssoptimizer.common.combat.")
        || owner.starts_with("com.fs.starfarer.combat.ai.")
    {
        return ("combat_ai", "advance", "ai", Some("rule.pkg.combat_ai"));
    }
    if owner.starts_with("com.fs.starfarer.combat.") {
        return ("combat_sim", "advance", "logic", Some("rule.pkg.combat"));
    }
    if owner.starts_with("com.fs.starfarer.campaign.") {
        return ("campaign", "advance", "campaign", Some("rule.pkg.campaign"));
    }
    if owner.starts_with("github.kasuminova.ssoptimizer.common.save.")
        || owner.starts_with("com.thoughtworks.xstream.")
    {
        return ("save_load", "io", "serialization", Some("rule.pkg.save"));
    }
    if owner.starts_with("github.kasuminova.ssoptimizer.common.loading.")
        || owner.starts_with("com.fs.starfarer.loading.")
    {
        return ("loading", "startup", "resource_load", Some("rule.pkg.loading"));
    }
    if owner.starts_with("org.lwjgl.") {
        return ("opengl_driver", "replay", "native_gl", Some("rule.pkg.lwjgl"));
    }
    if owner.starts_with("java.") || owner.starts_with("jdk.") || owner.starts_with("sun.") {
        return ("jdk_runtime", "runtime", "jdk", Some("rule.pkg.jdk"));
    }
    ("unknown", "unknown", "unknown", None)
}

/// 仅依据录制内可信 `sso.ModCodeSource` 前缀进行模组归属，绝不凭猜测归责。
fn match_trusted_mod_source(rec: &Recording, dotted_owner: &str) -> Option<String> {
    if rec.mod_sources.is_empty() {
        return None;
    }
    let mut best: Option<(&str, usize)> = None;
    for src in &rec.mod_sources {
        for prefix in &src.package_prefixes {
            let matched = dotted_owner == prefix
                || (dotted_owner.starts_with(prefix.as_str())
                    && dotted_owner.as_bytes().get(prefix.len()) == Some(&b'.'));
            if matched {
                let len = prefix.len();
                if best.is_none_or(|(_, bl)| len > bl) {
                    best = Some((src.mod_id.as_str(), len));
                }
            }
        }
    }
    best.map(|(id, _)| id.to_owned())
}
