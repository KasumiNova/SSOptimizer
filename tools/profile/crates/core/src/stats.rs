use crate::model::{
    MethodId, NO_STACK, Recording, SampleKind, SpanKind, ThreadId, ThreadRole,
};
use serde::{Deserialize, Serialize};
use std::collections::{BTreeMap, HashMap, HashSet};

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum SymbolDisplayMode {
    Raw,
    Named,
    Both,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct ResolvedSymbol {
    pub raw_owner: String,
    pub raw_name: String,
    pub raw_descriptor: String,
    pub display: String,
    pub mapped: bool,
    pub ambiguous: bool,
    pub subsystem: String,
    pub phase_tag: String,
    pub work_type: String,
    pub mod_id: Option<String>,
    pub rule_id: Option<String>,
}

/// 符号解析与语义标记接口：由 `crates/starsector` 提供映射和归类实现，通用模式回退到原始符号。
pub trait SymbolResolver {
    fn resolve(&self, rec: &Recording, method_id: MethodId, mode: SymbolDisplayMode) -> ResolvedSymbol;
}

#[derive(Debug, Default)]
pub struct RawSymbolResolver;

impl SymbolResolver for RawSymbolResolver {
    fn resolve(&self, rec: &Recording, method_id: MethodId, _mode: SymbolDisplayMode) -> ResolvedSymbol {
        let (owner, name, desc) = rec
            .method_parts(method_id)
            .unwrap_or(("<unknown>", "<unknown>", ""));
        let dotted = owner.replace('/', ".");
        ResolvedSymbol {
            raw_owner: owner.to_owned(),
            raw_name: name.to_owned(),
            raw_descriptor: desc.to_owned(),
            display: format!("{dotted}.{name}{desc}"),
            mapped: false,
            ambiguous: false,
            subsystem: "unknown".to_owned(),
            phase_tag: "unknown".to_owned(),
            work_type: "unknown".to_owned(),
            mod_id: None,
            rule_id: None,
        }
    }
}

#[derive(Debug, Clone, Copy)]
pub struct TimeWindow {
    pub start_ns: i64,
    pub end_ns: i64,
}

impl TimeWindow {
    pub fn contains_point(self, t: i64) -> bool {
        t >= self.start_ns && t < self.end_ns
    }

    pub fn contains_span_completely(self, start: i64, end: i64) -> bool {
        start >= self.start_ns && end <= self.end_ns && end > start
    }

    pub fn overlap(self, start: i64, end: i64) -> Option<(i64, i64)> {
        let s = start.max(self.start_ns);
        let e = end.min(self.end_ns);
        if e > s { Some((s, e)) } else { None }
    }

    pub fn duration_ns(self) -> i64 {
        (self.end_ns - self.start_ns).max(0)
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum HotspotMetric {
    SelfWeight,
    InclusiveWeight,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct TargetSymbolFilter {
    pub owner: String,
    pub name: String,
    pub descriptor: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct HotspotRow {
    pub method_id: MethodId,
    pub symbol: String,
    pub weight: u64,
    pub share: f64,
    pub subsystem: String,
    pub mod_id: Option<String>,
    pub mapped: bool,
}

#[derive(Debug, Clone)]
pub struct HotspotResult {
    pub denominator: u64,
    pub stackless_weight: u64,
    pub rows: Vec<HotspotRow>,
}

pub fn compute_hotspots(
    rec: &Recording,
    resolver: &dyn SymbolResolver,
    mode: SymbolDisplayMode,
    window: TimeWindow,
    thread_filter: Option<&HashSet<ThreadId>>,
    event_kind: SampleKind,
    metric: HotspotMetric,
    target: Option<&TargetSymbolFilter>,
) -> HotspotResult {
    let mut denominator: u64 = 0;
    let mut stackless_weight: u64 = 0;
    let mut weights: HashMap<MethodId, u64> = HashMap::new();
    let mut seen_methods: HashSet<MethodId> = HashSet::new();

    for s in &rec.samples {
        if s.kind != event_kind || !window.contains_point(s.time_ns) {
            continue;
        }
        if let Some(tf) = thread_filter {
            if !tf.contains(&s.thread_id) {
                continue;
            }
        }
        denominator = denominator.saturating_add(s.weight);
        if s.stack_id == NO_STACK {
            stackless_weight = stackless_weight.saturating_add(s.weight);
            continue;
        }
        match metric {
            HotspotMetric::SelfWeight => {
                if let Some(node) = rec.stacks.node(s.stack_id) {
                    let entry = weights.entry(node.method).or_insert(0);
                    *entry = entry.saturating_add(s.weight);
                }
            }
            HotspotMetric::InclusiveWeight => {
                seen_methods.clear();
                let mut cur = s.stack_id;
                while let Some(node) = rec.stacks.node(cur) {
                    if seen_methods.insert(node.method) {
                        let entry = weights.entry(node.method).or_insert(0);
                        *entry = entry.saturating_add(s.weight);
                    }
                    cur = node.parent;
                }
            }
        }
    }

    let mut rows: Vec<HotspotRow> = Vec::with_capacity(weights.len());
    for (method_id, weight) in weights {
        let resolved = resolver.resolve(rec, method_id, mode);
        if let Some(t) = target {
            let norm_owner = t.owner.replace('.', "/");
            if resolved.raw_owner != norm_owner
                || resolved.raw_name != t.name
                || (!t.descriptor.is_empty() && resolved.raw_descriptor != t.descriptor)
            {
                continue;
            }
        }
        let share = if denominator > 0 {
            (weight as f64) / (denominator as f64)
        } else {
            0.0
        };
        rows.push(HotspotRow {
            method_id,
            symbol: resolved.display,
            weight,
            share,
            subsystem: resolved.subsystem,
            mod_id: resolved.mod_id,
            mapped: resolved.mapped,
        });
    }

    rows.sort_by(|a, b| {
        b.weight
            .cmp(&a.weight)
            .then_with(|| a.symbol.cmp(&b.symbol))
            .then_with(|| a.method_id.cmp(&b.method_id))
    });

    HotspotResult {
        denominator,
        stackless_weight,
        rows,
    }
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct CallTreeNode {
    pub method_id: MethodId,
    pub symbol: String,
    pub self_weight: u64,
    pub inclusive_weight: u64,
    pub share: f64,
    pub children: Vec<CallTreeNode>,
}

/// 构造正向调用树（root -> callee）或反向调用者树（callee -> caller）。
pub fn build_call_tree(
    rec: &Recording,
    resolver: &dyn SymbolResolver,
    mode: SymbolDisplayMode,
    window: TimeWindow,
    thread_filter: Option<&HashSet<ThreadId>>,
    event_kind: SampleKind,
    root_method: Option<MethodId>,
    reverse_callers: bool,
    max_depth: usize,
    max_children_per_node: usize,
) -> (u64, Vec<CallTreeNode>) {
    #[derive(Default)]
    struct AccNode {
        self_weight: u64,
        inclusive_weight: u64,
        children: HashMap<MethodId, AccNode>,
    }

    let mut denominator: u64 = 0;
    let mut root_map: HashMap<MethodId, AccNode> = HashMap::new();
    let mut path_buf: Vec<MethodId> = Vec::with_capacity(64);
    let depth_cap = max_depth.clamp(1, 8);

    for s in &rec.samples {
        if s.kind != event_kind || !window.contains_point(s.time_ns) {
            continue;
        }
        if let Some(tf) = thread_filter {
            if !tf.contains(&s.thread_id) {
                continue;
            }
        }
        denominator = denominator.saturating_add(s.weight);
        if s.stack_id == NO_STACK {
            continue;
        }
        path_buf.clear();
        let mut cur = s.stack_id;
        while let Some(node) = rec.stacks.node(cur) {
            path_buf.push(node.method);
            cur = node.parent;
        }
        if path_buf.is_empty() {
            continue;
        }
        // path_buf 目前是 [top(self), ..., root(caller)]
        if !reverse_callers {
            path_buf.reverse();
        }
        // 若指定了 root_method，从该节点首次出现处截取子树。
        let (start_idx, slice) = if let Some(target_m) = root_method {
            match path_buf.iter().position(|&m| m == target_m) {
                Some(idx) => (idx, &path_buf[idx..]),
                None => continue,
            }
        } else {
            (0, &path_buf[..])
        };

        let mut cur_map = &mut root_map;
        let walk_len = slice.len().min(depth_cap);
        for (depth, &mid) in slice.iter().take(walk_len).enumerate() {
            let entry = cur_map.entry(mid).or_default();
            entry.inclusive_weight = entry.inclusive_weight.saturating_add(s.weight);
            // 仅栈顶被调方法累加 self_weight：正向树为末位节点，反向调用者树为原始下标 0 节点。
            let is_self_leaf = if reverse_callers {
                start_idx == 0 && depth == 0
            } else {
                depth + 1 == slice.len()
            };
            if is_self_leaf {
                entry.self_weight = entry.self_weight.saturating_add(s.weight);
            }
            cur_map = &mut entry.children;
        }
    }

    fn freeze(
        map: HashMap<MethodId, AccNode>,
        rec: &Recording,
        resolver: &dyn SymbolResolver,
        mode: SymbolDisplayMode,
        denom: u64,
        max_children: usize,
    ) -> Vec<CallTreeNode> {
        let mut items: Vec<(MethodId, AccNode)> = map.into_iter().collect();
        items.sort_by(|a, b| {
            b.1.inclusive_weight
                .cmp(&a.1.inclusive_weight)
                .then_with(|| a.0.cmp(&b.0))
        });
        items.truncate(max_children);
        items
            .into_iter()
            .map(|(mid, acc)| {
                let sym = resolver.resolve(rec, mid, mode);
                let share = if denom > 0 {
                    (acc.inclusive_weight as f64) / (denom as f64)
                } else {
                    0.0
                };
                CallTreeNode {
                    method_id: mid,
                    symbol: sym.display,
                    self_weight: acc.self_weight,
                    inclusive_weight: acc.inclusive_weight,
                    share,
                    children: freeze(acc.children, rec, resolver, mode, denom, max_children),
                }
            })
            .collect()
    }

    let nodes = freeze(root_map, rec, resolver, mode, denominator, max_children_per_node);
    (denominator, nodes)
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct FrameMetrics {
    pub complete_frame_count: usize,
    pub partial_frame_count: usize,
    pub excluded_paused_count: usize,
    pub avg_fps: f64,
    pub avg_frame_ms: f64,
    pub p50_ms: f64,
    pub p95_ms: f64,
    pub p99_ms: f64,
    pub low_1pct_fps: f64,
    pub low_1pct_tail_frames: usize,
    pub low_0_1pct_fps: f64,
    pub low_0_1pct_tail_frames: usize,
    pub combat_sim_speed_pct: Option<f64>,
    pub combat_sim_frames: usize,
}

/// 计算完整游戏帧的 FPS、线性插值分位数、尾部 Low 帧率与权威战斗推进速度。
pub fn compute_frame_metrics(
    rec: &Recording,
    window: TimeWindow,
    include_paused: bool,
) -> Option<FrameMetrics> {
    if rec.frames.is_empty() {
        return None;
    }
    let mut complete_durations_ms: Vec<f64> = Vec::new();
    let mut partial_count = 0usize;
    let mut excluded_paused = 0usize;
    let mut total_wall_ns: i128 = 0;
    let mut combat_sim_ns: i128 = 0;
    let mut combat_wall_ns: i128 = 0;
    let mut combat_sim_frames = 0usize;

    for f in &rec.frames {
        let overlaps = window.overlap(f.start_ns, f.end_ns).is_some();
        if !overlaps {
            continue;
        }
        let complete_in_win =
            window.contains_span_completely(f.start_ns, f.end_ns) && f.status == "COMPLETE";
        if !complete_in_win {
            partial_count += 1;
            continue;
        }
        if f.paused && !include_paused {
            excluded_paused += 1;
            continue;
        }
        let dur_ns = f.end_ns - f.start_ns;
        total_wall_ns += dur_ns as i128;
        complete_durations_ms.push((dur_ns as f64) / 1_000_000.0);

        if !f.paused && f.sim_delta_ns > 0 {
            combat_sim_ns += f.sim_delta_ns as i128;
            combat_wall_ns += dur_ns as i128;
            combat_sim_frames += 1;
        }
    }

    if complete_durations_ms.is_empty() {
        return None;
    }
    complete_durations_ms.sort_by(|a, b| a.total_cmp(b));
    let n = complete_durations_ms.len();
    let sum_ms = (total_wall_ns as f64) / 1_000_000.0;
    let avg_frame_ms = sum_ms / (n as f64);
    let avg_fps = 1000.0 * (n as f64) / sum_ms;
    let p50_ms = percentile_linear(&complete_durations_ms, 0.50);
    let p95_ms = percentile_linear(&complete_durations_ms, 0.95);
    let p99_ms = percentile_linear(&complete_durations_ms, 0.99);
    let (low_1pct_fps, low_1pct_tail_frames) = tail_low_fps(&complete_durations_ms, 0.01);
    let (low_0_1pct_fps, low_0_1pct_tail_frames) = tail_low_fps(&complete_durations_ms, 0.001);

    let combat_sim_speed_pct = if combat_wall_ns > 0 {
        Some(100.0 * (combat_sim_ns as f64) / (combat_wall_ns as f64))
    } else {
        None
    };

    Some(FrameMetrics {
        complete_frame_count: n,
        partial_frame_count: partial_count,
        excluded_paused_count: excluded_paused,
        avg_fps,
        avg_frame_ms,
        p50_ms,
        p95_ms,
        p99_ms,
        low_1pct_fps,
        low_1pct_tail_frames,
        low_0_1pct_fps,
        low_0_1pct_tail_frames,
        combat_sim_speed_pct,
        combat_sim_frames,
    })
}

pub fn percentile_linear(sorted: &[f64], p: f64) -> f64 {
    if sorted.is_empty() {
        return 0.0;
    }
    if sorted.len() == 1 {
        return sorted[0];
    }
    let pos = p.clamp(0.0, 1.0) * ((sorted.len() - 1) as f64);
    let lo = pos.floor() as usize;
    let hi = pos.ceil() as usize;
    let frac = pos - (lo as f64);
    sorted[lo] + (sorted[hi] - sorted[lo]) * frac
}

pub fn tail_low_fps(sorted_asc_ms: &[f64], p: f64) -> (f64, usize) {
    let n = sorted_asc_ms.len();
    if n == 0 {
        return (0.0, 0);
    }
    let tail_count = ((n as f64) * p).ceil().max(1.0) as usize;
    let tail_count = tail_count.min(n);
    let tail_sum_ms: f64 = sorted_asc_ms[n - tail_count..].iter().sum();
    let tail_avg_ms = tail_sum_ms / (tail_count as f64);
    let fps = if tail_avg_ms > 0.0 {
        1000.0 / tail_avg_ms
    } else {
        0.0
    };
    (fps, tail_count)
}

/// 单个等待区间输入（用于互斥切分算法）。
#[derive(Debug, Clone)]
pub struct WaitInterval {
    pub start_ns: i64,
    pub end_ns: i64,
    pub reason: String,
    /// 优先级越大越优先：3 = 显式语义等待（flare2d.Wait / FRAME_LIMIT_SLEEP / stride.Wait），1 = JDK Park/Sleep/Monitor。
    pub priority: u8,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct WaitPartitionResult {
    pub denominator_ns: i64,
    pub total_wait_ns: i64,
    pub unclassified_ns: i64,
    pub by_reason_ns: BTreeMap<String, i64>,
    pub has_conflicts: bool,
}

/// 对单线程等待区间执行边界切分与优先级归属，消除嵌套重叠的重复累加。
pub fn partition_exclusive_waits(window: TimeWindow, intervals: &[WaitInterval]) -> WaitPartitionResult {
    let denom = window.duration_ns();
    if denom <= 0 || intervals.is_empty() {
        return WaitPartitionResult {
            denominator_ns: denom,
            total_wait_ns: 0,
            unclassified_ns: denom,
            by_reason_ns: BTreeMap::new(),
            has_conflicts: false,
        };
    }

    let mut clipped: Vec<(i64, i64, &str, u8)> = Vec::with_capacity(intervals.len());
    let mut coords: Vec<i64> = Vec::with_capacity(intervals.len() * 2);
    for iv in intervals {
        if let Some((s, e)) = window.overlap(iv.start_ns, iv.end_ns) {
            clipped.push((s, e, iv.reason.as_str(), iv.priority));
            coords.push(s);
            coords.push(e);
        }
    }
    if coords.is_empty() {
        return WaitPartitionResult {
            denominator_ns: denom,
            total_wait_ns: 0,
            unclassified_ns: denom,
            by_reason_ns: BTreeMap::new(),
            has_conflicts: false,
        };
    }

    coords.sort_unstable();
    coords.dedup();

    let mut by_reason: BTreeMap<String, i64> = BTreeMap::new();
    let mut total_wait_ns: i64 = 0;
    let mut has_conflicts = false;

    for pair in coords.windows(2) {
        let seg_s = pair[0];
        let seg_e = pair[1];
        if seg_e <= seg_s {
            continue;
        }
        let seg_dur = seg_e - seg_s;

        // 找出覆盖该原子段的所有区间，优先选最高 priority；同 priority 下内层（更短跨度）优先于外层；
        // 若既不互相包含且同 priority 同跨度不同原因，则归为 UNKNOWN_CONFLICT。
        let mut best: Option<(i64, i64, &str, u8)> = None;
        let mut conflict = false;
        for &(s, e, reason, prio) in &clipped {
            if s <= seg_s && e >= seg_e {
                match best {
                    None => best = Some((s, e, reason, prio)),
                    Some((bs, be, breason, bprio)) => {
                        if prio > bprio {
                            best = Some((s, e, reason, prio));
                            conflict = false;
                        } else if prio == bprio {
                            if reason == breason {
                                // 同原因，保留更紧凑区间
                                if (e - s) < (be - bs) {
                                    best = Some((s, e, reason, prio));
                                }
                            } else if s >= bs && e <= be && (s > bs || e < be) {
                                // 严格内层，内层明确原因优先
                                best = Some((s, e, reason, prio));
                                conflict = false;
                            } else if bs >= s && be <= e && (bs > s || be < e) {
                                // 当前更外层，保留已有内层
                            } else {
                                conflict = true;
                            }
                        }
                    }
                }
            }
        }

        if let Some((_, _, reason, _)) = best {
            total_wait_ns += seg_dur;
            let key = if conflict {
                has_conflicts = true;
                "UNKNOWN_CONFLICT"
            } else {
                reason
            };
            *by_reason.entry(key.to_owned()).or_insert(0) += seg_dur;
        }
    }

    WaitPartitionResult {
        denominator_ns: denom,
        total_wait_ns,
        unclassified_ns: (denom - total_wait_ns).max(0),
        by_reason_ns: by_reason,
        has_conflicts,
    }
}

/// 从录制中提取指定线程在选区内的等待区间并计算互斥占比；若无明细但有 `sso.WaitTotal` 则回退按完整帧汇总。
pub fn analyze_thread_waits(
    rec: &Recording,
    window: TimeWindow,
    thread_id: ThreadId,
) -> Option<(WaitPartitionResult, &'static str)> {
    let mut intervals: Vec<WaitInterval> = Vec::new();
    let mut has_explicit = false;
    let mut has_jdk = false;

    for sp in &rec.spans {
        if sp.thread_id != thread_id || window.overlap(sp.start_ns, sp.end_ns).is_none() {
            continue;
        }
        match sp.kind {
            SpanKind::FlareWait => {
                has_explicit = true;
                intervals.push(WaitInterval {
                    start_ns: sp.start_ns,
                    end_ns: sp.end_ns,
                    reason: rec.strings.get(sp.label).to_owned(),
                    priority: 3,
                });
            }
            SpanKind::SsoWork if rec.strings.get(sp.label) == "FRAME_LIMIT_SLEEP" => {
                has_explicit = true;
                intervals.push(WaitInterval {
                    start_ns: sp.start_ns,
                    end_ns: sp.end_ns,
                    reason: "FRAME_LIMIT".to_owned(),
                    priority: 3,
                });
            }
            SpanKind::StrideWait => {
                has_explicit = true;
                intervals.push(WaitInterval {
                    start_ns: sp.start_ns,
                    end_ns: sp.end_ns,
                    reason: format!("STRIDE_{}", rec.strings.get(sp.label)),
                    priority: 3,
                });
            }
            SpanKind::ThreadPark => {
                has_jdk = true;
                intervals.push(WaitInterval {
                    start_ns: sp.start_ns,
                    end_ns: sp.end_ns,
                    reason: "JDK_PARK".to_owned(),
                    priority: 1,
                });
            }
            SpanKind::ThreadSleep => {
                has_jdk = true;
                intervals.push(WaitInterval {
                    start_ns: sp.start_ns,
                    end_ns: sp.end_ns,
                    reason: "JDK_SLEEP".to_owned(),
                    priority: 1,
                });
            }
            SpanKind::JavaMonitorEnter | SpanKind::JavaMonitorWait => {
                has_jdk = true;
                intervals.push(WaitInterval {
                    start_ns: sp.start_ns,
                    end_ns: sp.end_ns,
                    reason: "LOCK_CONTENTION".to_owned(),
                    priority: 1,
                });
            }
            _ => {}
        }
    }

    // 有效线程存活窗口裁剪
    let eff_win = effective_thread_window(rec, window, thread_id);
    if !intervals.is_empty() {
        let source = if has_explicit {
            "measured_spans"
        } else if has_jdk {
            "jdk_threshold_lower_bound"
        } else {
            "measured_spans"
        };
        return Some((partition_exclusive_waits(eff_win, &intervals), source));
    }

    // 无明细区间时，检查是否存在属于该线程且完整落在选区内的 sso.WaitTotal 汇总。
    let java_tid = rec.thread(thread_id).map(|t| t.java_thread_id).unwrap_or(-1);
    let complete_frame_ids: HashSet<i64> = rec
        .frames
        .iter()
        .filter(|f| window.contains_span_completely(f.start_ns, f.end_ns) && f.status == "COMPLETE")
        .map(|f| f.frame_id)
        .collect();
    let mut by_reason: BTreeMap<String, i64> = BTreeMap::new();
    let mut total_wait: i64 = 0;
    for wt in &rec.wait_totals {
        if wt.thread_key != java_tid {
            continue;
        }
        if wt.owner_kind == "FRAME" && !complete_frame_ids.contains(&wt.owner_id) {
            continue;
        }
        if wt.owner_kind != "FRAME" && !window.contains_point(wt.time_ns) {
            continue;
        }
        if wt.exclusive_ns <= 0 {
            continue;
        }
        total_wait = total_wait.saturating_add(wt.exclusive_ns);
        let entry = by_reason.entry(wt.reason.clone()).or_insert(0);
        *entry = entry.saturating_add(wt.exclusive_ns);
    }
    if total_wait > 0 {
        let denom = eff_win.duration_ns();
        return Some((
            WaitPartitionResult {
                denominator_ns: denom,
                total_wait_ns: total_wait,
                unclassified_ns: (denom - total_wait).max(0),
                by_reason_ns: by_reason,
                has_conflicts: false,
            },
            "wait_totals",
        ));
    }
    None
}

pub fn effective_thread_window(rec: &Recording, window: TimeWindow, thread_id: ThreadId) -> TimeWindow {
    let Some(t) = rec.thread(thread_id) else {
        return window;
    };
    let s = t.start_ns.map(|v| v.max(window.start_ns)).unwrap_or(window.start_ns);
    let e = t.end_ns.map(|v| v.min(window.end_ns)).unwrap_or(window.end_ns);
    if e > s {
        TimeWindow { start_ns: s, end_ns: e }
    } else {
        window
    }
}

/// 计算任意区间集合的精确并集总时长（用于 GC 暂停并集等）。
pub fn union_duration_ns(window: TimeWindow, spans: &[(i64, i64)]) -> i64 {
    let mut clipped: Vec<(i64, i64)> = spans
        .iter()
        .filter_map(|&(s, e)| window.overlap(s, e))
        .collect();
    if clipped.is_empty() {
        return 0;
    }
    clipped.sort_unstable();
    let mut total = 0i64;
    let (mut cur_s, mut cur_e) = clipped[0];
    for &(s, e) in &clipped[1..] {
        if s <= cur_e {
            cur_e = cur_e.max(e);
        } else {
            total += cur_e - cur_s;
            cur_s = s;
            cur_e = e;
        }
    }
    total + (cur_e - cur_s)
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct TimelineBucket {
    pub start_ns: String,
    pub end_ns: String,
    pub samples: u64,
    pub gc_pause_ns: String,
    pub max_frame_ms: Option<f64>,
    pub frame_count: u32,
}

pub fn build_timeline(
    rec: &Recording,
    window: TimeWindow,
    buckets: usize,
    thread_filter: Option<&HashSet<ThreadId>>,
) -> Vec<TimelineBucket> {
    let n = buckets.clamp(1, 2000);
    let dur = window.duration_ns().max(1);
    let mut counts = vec![0u64; n];
    let mut gc_ns = vec![0i64; n];
    let mut max_frame = vec![None::<f64>; n];
    let mut f_counts = vec![0u32; n];

    let bucket_of = |t: i64| -> usize {
        let rel = (t - window.start_ns).clamp(0, dur - 1) as u128;
        ((rel * (n as u128)) / (dur as u128)).min((n - 1) as u128) as usize
    };

    for s in &rec.samples {
        if !window.contains_point(s.time_ns) {
            continue;
        }
        if let Some(tf) = thread_filter {
            if !tf.contains(&s.thread_id) {
                continue;
            }
        }
        let idx = bucket_of(s.time_ns);
        counts[idx] = counts[idx].saturating_add(s.weight);
    }

    let mut gc_spans: Vec<(i64, i64)> = Vec::new();
    for sp in &rec.spans {
        if sp.kind == SpanKind::GcPause {
            if let Some((s, e)) = window.overlap(sp.start_ns, sp.end_ns) {
                gc_spans.push((s, e));
            }
        }
    }
    if !gc_spans.is_empty() {
        for i in 0..n {
            let bs = window.start_ns + (((dur as i128) * (i as i128)) / (n as i128)) as i64;
            let be = window.start_ns + (((dur as i128) * ((i + 1) as i128)) / (n as i128)) as i64;
            if be > bs {
                gc_ns[i] = union_duration_ns(TimeWindow { start_ns: bs, end_ns: be }, &gc_spans);
            }
        }
    }

    for f in &rec.frames {
        if let Some((s, _)) = window.overlap(f.start_ns, f.end_ns) {
            let b = bucket_of(s);
            let ms = ((f.end_ns - f.start_ns).max(0) as f64) / 1_000_000.0;
            f_counts[b] += 1;
            max_frame[b] = Some(match max_frame[b] {
                Some(prev) => prev.max(ms),
                None => ms,
            });
        }
    }

    (0..n)
        .map(|i| {
            let bs = window.start_ns + (((dur as i128) * (i as i128)) / (n as i128)) as i64;
            let be = window.start_ns + (((dur as i128) * ((i + 1) as i128)) / (n as i128)) as i64;
            TimelineBucket {
                start_ns: bs.to_string(),
                end_ns: be.to_string(),
                samples: counts[i],
                gc_pause_ns: gc_ns[i].to_string(),
                max_frame_ms: max_frame[i],
                frame_count: f_counts[i],
            }
        })
        .collect()
}

pub fn threads_by_role(rec: &Recording, role: ThreadRole) -> HashSet<ThreadId> {
    rec.threads
        .iter()
        .filter(|t| t.role == role)
        .map(|t| t.id)
        .collect()
}
