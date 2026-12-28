use crate::model::{Recording, SampleSource, ThreadId};
use crate::stats::{
    HotspotMetric, HotspotRow, SymbolDisplayMode, SymbolResolver, TimeWindow, compute_hotspots,
};
use serde::{Deserialize, Serialize};
use std::collections::{BTreeMap, HashSet};

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum Comparability {
    Comparable,
    Conditional,
    Incomparable,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct DiffRow {
    pub key: String,
    pub before_mod_id: Option<String>,
    pub before_mod_name: Option<String>,
    pub after_mod_id: Option<String>,
    pub after_mod_name: Option<String>,
    pub before_weight: String,
    pub after_weight: String,
    pub before_share: f64,
    pub after_share: f64,
    pub delta_pct_points: f64,
    pub relative_change: Option<f64>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct CompareResult {
    pub comparability: Comparability,
    pub environment_differences: Vec<String>,
    pub before_denominator: String,
    pub after_denominator: String,
    pub unit: String,
    pub rows: Vec<DiffRow>,
}

pub fn assess_comparability(before: &Recording, after: &Recording) -> (Comparability, Vec<String>) {
    let mut diffs = Vec::new();
    let mut hard_mismatch = false;

    match (&before.session, &after.session) {
        (Some(bs), Some(as_)) => {
            if bs.profile_event != as_.profile_event {
                diffs.push(format!(
                    "profile_event mismatch: before={}, after={}",
                    bs.profile_event, as_.profile_event
                ));
                hard_mismatch = true;
            }
            if bs.game_build != as_.game_build {
                diffs.push(format!(
                    "game_build mismatch: before={}, after={}",
                    bs.game_build, as_.game_build
                ));
            }
            if bs.interval_ms != as_.interval_ms {
                diffs.push(format!(
                    "sampling interval mismatch: before={}ms, after={}ms",
                    bs.interval_ms, as_.interval_ms
                ));
            }
        }
        _ => {
            diffs.push("missing sso.Session metadata on one or both recordings".to_owned());
        }
    }

    match (&before.environment, &after.environment) {
        (Some(be), Some(ae)) => {
            if be.gl_renderer != ae.gl_renderer {
                diffs.push(format!(
                    "GPU renderer differs: before='{}', after='{}'",
                    be.gl_renderer, ae.gl_renderer
                ));
            }
            if be.flare_tier != ae.flare_tier {
                diffs.push(format!(
                    "Flare2D tier differs: before={}, after={}",
                    be.flare_tier, ae.flare_tier
                ));
            }
            if be.width_px != ae.width_px || be.height_px != ae.height_px {
                diffs.push(format!(
                    "resolution differs: before={}x{}, after={}x{}",
                    be.width_px, be.height_px, ae.width_px, ae.height_px
                ));
            }
            if be.vsync != ae.vsync || be.max_fps != ae.max_fps {
                diffs.push(format!(
                    "frame cap differs: before=(vsync={},fps={}), after=(vsync={},fps={})",
                    be.vsync, be.max_fps, ae.vsync, ae.max_fps
                ));
            }
            if be.mod_list_sha256 != ae.mod_list_sha256 {
                diffs.push(format!(
                    "enabled mod list differs: before={} mods, after={} mods",
                    be.mod_count, ae.mod_count
                ));
            }
        }
        _ => {
            diffs.push("missing sso.Environment metadata on one or both recordings".to_owned());
        }
    }

    let before_cpu = before
        .cpu_info
        .as_ref()
        .and_then(|c| c.display_model())
        .or_else(|| before.environment.as_ref().and_then(|e| e.cpu_model.clone()));
    let after_cpu = after
        .cpu_info
        .as_ref()
        .and_then(|c| c.display_model())
        .or_else(|| after.environment.as_ref().and_then(|e| e.cpu_model.clone()));
    if let (Some(bc), Some(ac)) = (before_cpu, after_cpu) {
        if bc != ac {
            diffs.push(format!("CPU model differs: before='{bc}', after='{ac}'"));
        }
    }

    let status = if hard_mismatch {
        Comparability::Incomparable
    } else if diffs.is_empty() {
        Comparability::Comparable
    } else {
        Comparability::Conditional
    };
    (status, diffs)
}

#[allow(clippy::too_many_arguments)]
pub fn compare_hotspots(
    before: &Recording,
    after: &Recording,
    before_resolver: &dyn SymbolResolver,
    after_resolver: &dyn SymbolResolver,
    mode: SymbolDisplayMode,
    before_win: TimeWindow,
    after_win: TimeWindow,
    before_threads: Option<&HashSet<ThreadId>>,
    after_threads: Option<&HashSet<ThreadId>>,
    event_kind: impl Into<SampleSource>,
    metric: HotspotMetric,
    group_by_subsystem: bool,
    limit: usize,
) -> CompareResult {
    let event_kind = event_kind.into();
    let (mut comparability, mut env_diffs) = assess_comparability(before, after);
    if event_kind.interval(before) != event_kind.interval(after)
        || event_kind.engine(before) != event_kind.engine(after)
    {
        env_diffs.push(format!(
            "{} sampling engine or period differs: {:?}/{:?} ns vs {:?}/{:?} ns",
            event_kind.event_name(),
            event_kind.engine(before),
            event_kind.interval(before),
            event_kind.engine(after),
            event_kind.interval(after)
        ));
        if comparability == Comparability::Comparable {
            comparability = Comparability::Conditional;
        }
    }
    if event_kind.unit(before) != event_kind.unit(after)
        || (event_kind == SampleSource::Event(crate::model::SampleKind::Hardware)
            && before.sampling.iter().find_map(|s| s.counter.as_ref())
                != after.sampling.iter().find_map(|s| s.counter.as_ref()))
        || [before, after].iter().any(|r| {
            if event_kind == SampleSource::Activity {
                !r.sources.contains(&SampleSource::Activity)
            } else {
                !r.samples.iter().any(|s| event_kind.matches_sample(r, s))
            }
        })
    {
        comparability = Comparability::Incomparable;
        env_diffs.push(format!(
            "different or missing measurement source: {}",
            event_kind.event_name()
        ));
    }
    let b_res = compute_hotspots(
        before,
        before_resolver,
        mode,
        before_win,
        before_threads,
        event_kind,
        metric,
        None,
    );
    let a_res = compute_hotspots(
        after,
        after_resolver,
        mode,
        after_win,
        after_threads,
        event_kind,
        metric,
        None,
    );

    // 同符号可能折叠多个方法。冲突时不标记归属，前后两份录制各自独立判断。
    let by_key = |rows: Vec<HotspotRow>| {
        let mut map = BTreeMap::new();
        for row in rows {
            let (key, owner) = if group_by_subsystem {
                (row.subsystem, None)
            } else {
                (row.symbol, row.mod_id.zip(row.mod_name))
            };
            let (weight, existing) = map.entry(key).or_insert_with(|| (0u64, owner.clone()));
            *weight = weight.saturating_add(row.weight);
            if *existing != owner {
                *existing = None;
            }
        }
        map
    };
    let mut b_map = by_key(b_res.rows);
    let mut a_map = by_key(a_res.rows);

    let mut keys: Vec<String> = b_map
        .keys()
        .chain(a_map.keys())
        .cloned()
        .collect::<HashSet<_>>()
        .into_iter()
        .collect();
    keys.sort();

    let mut rows: Vec<DiffRow> = keys
        .into_iter()
        .map(|k| {
            let (bw, before_owner) = b_map.remove(&k).unwrap_or_default();
            let (aw, after_owner) = a_map.remove(&k).unwrap_or_default();
            let (before_mod_id, before_mod_name) = before_owner.unzip();
            let (after_mod_id, after_mod_name) = after_owner.unzip();
            let bs = if b_res.denominator > 0 {
                (bw as f64) / (b_res.denominator as f64)
            } else {
                0.0
            };
            let as_ = if a_res.denominator > 0 {
                (aw as f64) / (a_res.denominator as f64)
            } else {
                0.0
            };
            let delta_pp = (as_ - bs) * 100.0;
            let rel = if bs > 0.0 {
                Some((as_ - bs) / bs)
            } else {
                None
            };
            DiffRow {
                key: k,
                before_mod_id,
                before_mod_name,
                after_mod_id,
                after_mod_name,
                before_weight: bw.to_string(),
                after_weight: aw.to_string(),
                before_share: bs,
                after_share: as_,
                delta_pct_points: delta_pp,
                relative_change: rel,
            }
        })
        .collect();

    rows.sort_by(|a, b| {
        b.delta_pct_points
            .abs()
            .total_cmp(&a.delta_pct_points.abs())
            .then_with(|| a.key.cmp(&b.key))
    });
    rows.truncate(limit.clamp(1, 200));

    CompareResult {
        comparability,
        environment_differences: env_diffs,
        before_denominator: b_res.denominator.to_string(),
        after_denominator: a_res.denominator.to_string(),
        unit: event_kind.unit(before).to_owned(),
        rows,
    }
}
