use crate::model::{
    MethodId, NO_STACK, Recording, SampleKind, SampleRecord, SampleSource, SpanKind, StackId,
    ThreadId, ThreadRecord, ThreadRole,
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
    pub mod_name: Option<String>,
    pub rule_id: Option<String>,
}

/// 符号解析与语义标记接口：由 `crates/starsector` 提供映射和归类实现，通用模式回退到原始符号。
pub trait SymbolResolver {
    fn resolve(
        &self,
        rec: &Recording,
        method_id: MethodId,
        mode: SymbolDisplayMode,
    ) -> ResolvedSymbol;
}

#[derive(Debug, Default)]
pub struct RawSymbolResolver;

impl SymbolResolver for RawSymbolResolver {
    fn resolve(
        &self,
        rec: &Recording,
        method_id: MethodId,
        _mode: SymbolDisplayMode,
    ) -> ResolvedSymbol {
        let (owner, name, desc) =
            rec.method_parts(method_id)
                .unwrap_or(("<unknown>", "<unknown>", ""));
        let owner_mod = rec.method_mod(method_id);
        ResolvedSymbol {
            raw_owner: owner.to_owned(),
            raw_name: name.to_owned(),
            raw_descriptor: desc.to_owned(),
            display: rec.method_raw_symbol(method_id),
            mapped: false,
            ambiguous: false,
            subsystem: "unknown".to_owned(),
            phase_tag: "unknown".to_owned(),
            work_type: "unknown".to_owned(),
            mod_id: owner_mod.map(|(id, _)| id.to_owned()),
            mod_name: owner_mod.map(|(_, name)| name.to_owned()),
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
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub exec_weight: Option<u64>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub wait_weight: Option<u64>,
    pub share: f64,
    pub subsystem: String,
    pub mod_id: Option<String>,
    pub mod_name: Option<String>,
    pub mapped: bool,
}

#[derive(Debug, Clone)]
pub struct HotspotResult {
    pub denominator: u64,
    pub stackless_weight: u64,
    pub rows: Vec<HotspotRow>,
}

/// 在一次扫描中按共享栈或「线程组、栈」合并权重，并拆分执行与等待两部分。
pub(crate) fn selected_stacks_split<K: Eq + std::hash::Hash>(
    rec: &Recording,
    source: SampleSource,
    window: TimeWindow,
    threads: Option<&HashSet<ThreadId>>,
    mut key: impl FnMut(&SampleRecord) -> Option<K>,
) -> (u64, HashMap<K, (u64, u64)>) {
    let mut weights = HashMap::<K, (u64, u64)>::new();
    let mut denominator = 0u64;
    let scale = source.scale(rec);
    for s in &rec.samples {
        if source.matches_sample(rec, s) && threads.is_none_or(|ids| ids.contains(&s.thread_id)) {
            let value = s.in_window(window).saturating_mul(scale(s));
            if value == 0 {
                continue;
            }
            denominator = denominator.saturating_add(value);
            if let Some(k) = key(s) {
                let entry = weights.entry(k).or_default();
                if s.kind.is_jvm_wait() {
                    entry.1 = entry.1.saturating_add(value);
                } else {
                    entry.0 = entry.0.saturating_add(value);
                }
            }
        }
    }
    (denominator, weights)
}

/// 在一次扫描中按共享栈或「线程组、栈」合并权重。分支和归属只影响聚合键，不改变选区分母。
pub(crate) fn selected_stacks<K: Eq + std::hash::Hash>(
    rec: &Recording,
    source: SampleSource,
    window: TimeWindow,
    threads: Option<&HashSet<ThreadId>>,
    key: impl FnMut(&SampleRecord) -> Option<K>,
) -> (u64, HashMap<K, u64>) {
    let (denominator, split) = selected_stacks_split(rec, source, window, threads, key);
    let merged = split
        .into_iter()
        .map(|(k, (exec, wait))| (k, exec.saturating_add(wait)))
        .collect();
    (denominator, merged)
}

pub fn compute_hotspots(
    rec: &Recording,
    resolver: &dyn SymbolResolver,
    mode: SymbolDisplayMode,
    window: TimeWindow,
    thread_filter: Option<&HashSet<ThreadId>>,
    event_kind: impl Into<SampleSource>,
    metric: HotspotMetric,
    target: Option<&TargetSymbolFilter>,
) -> HotspotResult {
    let source = event_kind.into();
    let is_activity = source == SampleSource::Activity;
    let (denominator, mut stacks) =
        selected_stacks_split(rec, source, window, thread_filter, |s| Some(s.stack_id));
    let stackless = stacks.remove(&NO_STACK).unwrap_or_default();
    let stackless_weight = stackless.0.saturating_add(stackless.1);
    let mut weights: HashMap<MethodId, (u64, u64)> = HashMap::new();
    let mut seen_methods: HashSet<MethodId> = HashSet::new();

    for (stack_id, (exec_w, wait_w)) in stacks {
        match metric {
            HotspotMetric::SelfWeight => {
                if let Some(node) = rec.stacks.node(stack_id) {
                    let entry = weights.entry(node.method).or_default();
                    entry.0 = entry.0.saturating_add(exec_w);
                    entry.1 = entry.1.saturating_add(wait_w);
                }
            }
            HotspotMetric::InclusiveWeight => {
                seen_methods.clear();
                let mut cur = stack_id;
                while let Some(node) = rec.stacks.node(cur) {
                    if seen_methods.insert(node.method) {
                        let entry = weights.entry(node.method).or_default();
                        entry.0 = entry.0.saturating_add(exec_w);
                        entry.1 = entry.1.saturating_add(wait_w);
                    }
                    cur = node.parent;
                }
            }
        }
    }

    let mut rows: Vec<HotspotRow> = Vec::with_capacity(weights.len());
    for (method_id, (exec_w, wait_w)) in weights {
        let weight = exec_w.saturating_add(wait_w);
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
            exec_weight: is_activity.then_some(exec_w),
            wait_weight: is_activity.then_some(wait_w),
            share,
            subsystem: resolved.subsystem,
            mod_id: resolved.mod_id,
            mod_name: resolved.mod_name,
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
    #[serde(rename = "frameType")]
    pub frame_type: Option<String>,
    #[serde(rename = "traceTarget")]
    pub trace_target: Option<String>,
    pub method_id: MethodId,
    pub symbol: String,
    pub subsystem: String,
    pub mod_id: Option<String>,
    pub mod_name: Option<String>,
    pub self_weight: u64,
    pub inclusive_weight: u64,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub exec_weight: Option<u64>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub wait_weight: Option<u64>,
    pub share: f64,
    pub has_more: bool,
    pub children: Vec<CallTreeNode>,
}

/// 线程不属于方法表，独立于正向、反向树的栈帧层级。
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct ThreadRoot {
    #[serde(rename = "threadIds")]
    pub thread_ids: Vec<String>,
    pub symbol: String,
    pub inclusive_weight: u64,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub exec_weight: Option<u64>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub wait_weight: Option<u64>,
    pub share: f64,
    pub has_more: bool,
    pub children: Vec<CallTreeNode>,
}

pub struct TreePage {
    pub denominator: u64,
    pub roots: Vec<CallTreeNode>,
    pub thread_roots: Option<Vec<ThreadRoot>>,
    pub next_offset: Option<usize>,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum ThreadGrouping {
    Pool,
    Thread,
}

/// 只移除已知工作线程的序号。Thread-N、脚本预热和字体扫描的编号不表示池成员。
fn pool_name(thread: &ThreadRecord) -> Option<&str> {
    if matches!(thread.role, ThreadRole::Main | ThreadRole::Render) {
        return None;
    }
    let numbered = |s: &str| !s.is_empty() && s.bytes().all(|c| c.is_ascii_digit());
    let (stem, index) = thread.name.rsplit_once('-')?;
    if !numbered(index) {
        return None;
    }
    match stem {
        // StrideSchedulerImpl 允许调用者指定调度器名称，保留完整前缀以区分各池。
        _ if stem.ends_with("-Worker") => Some(stem),
        "Stride"
        | "SSOptimizer-ImagePreload"
        | "SSOptimizer-SoundLoad"
        | "SSOptimizer-TexCompress" => Some(stem),
        _ => {
            if let Some(pool) = stem.strip_suffix("-thread") {
                return pool
                    .strip_prefix("pool-")
                    .is_some_and(numbered)
                    .then_some(pool);
            }
            let pool = stem.strip_suffix("-worker")?;
            (pool == "ForkJoinPool.commonPool"
                || pool.strip_prefix("ForkJoinPool-").is_some_and(numbered))
            .then_some(pool)
        }
    }
}

pub const MAX_TREE_DEPTH: usize = 64;
/// 对每次返回的 JSON 限制节点数。按分支权重分配，较冷的路径由调用者按需续查。
const TREE_NODES: usize = 8192;
/// 显式方法根本身占一个节点。
pub const MAX_TREE_CHILDREN: usize = TREE_NODES - 1;

#[derive(Debug, Clone, Copy)]
pub enum AttributionGroup {
    Subsystems,
    Mods,
}

#[derive(Debug, Clone)]
pub struct AttributionFilter {
    pub kind: AttributionGroup,
    pub key: String,
    pub metric: HotspotMetric,
}

#[derive(Debug, Default, Clone)]
pub struct CallTreeFilter {
    /// 沿查询方向连续匹配的路径，末项作为返回子树的根。空路径选择整棵树。
    pub root_path: Vec<MethodId>,
    /// 从查询方向的栈首匹配。反向树的 Self 热点也使用该规则。
    pub exact_path: bool,
    pub attribution: Option<AttributionFilter>,
    pub thread_grouping: Option<ThreadGrouping>,
    /// 分组节点的线程集合。与外层选区取交集，续查时保留外层选区分母。
    pub branch_thread_ids: Option<HashSet<ThreadId>>,
    /// 指定偏移时对顶层方法（有方法根时为其直接子项）分页，否则逐层取前 N 项。
    pub offset: Option<usize>,
}

impl From<Option<MethodId>> for CallTreeFilter {
    fn from(method: Option<MethodId>) -> Self {
        Self {
            root_path: method.into_iter().collect(),
            ..Self::default()
        }
    }
}

impl CallTreeFilter {
    fn root_index(&self, path: &[MethodId]) -> Option<usize> {
        let len = self.root_path.len();
        if len == 0 {
            return Some(0);
        }
        let index = if self.exact_path {
            0
        } else {
            // 递归调用时只能沿上次定位的首个根续查，不能跳过中间分支再匹配同名方法。
            path.iter().position(|&mid| mid == self.root_path[0])?
        };
        path[index..]
            .starts_with(&self.root_path)
            .then_some(index + len - 1)
    }
}

struct WeightedPath {
    methods: Box<[MethodId]>,
    weight: u64,
    exec_weight: u64,
    wait_weight: u64,
    /// 真实栈顶在显示路径中的位置。截断或反向重定根后可以不在显示范围内。
    self_index: Option<usize>,
    deeper: bool,
}

#[derive(Default)]
struct ThreadBranch<'a> {
    name: &'a str,
    ids: Vec<ThreadId>,
    weight: u64,
    exec_weight: u64,
    wait_weight: u64,
    paths: Vec<WeightedPath>,
}

/// 相同方法前缀在排序后连续。只对实际返回的节点解析符号，避免反向树为每条路径建立全量哈希树。
struct TreeBuilder<'a> {
    rec: &'a Recording,
    resolver: &'a dyn SymbolResolver,
    mode: SymbolDisplayMode,
    denominator: u64,
    is_activity: bool,
    limit: usize,
    page_depth: Option<usize>,
    offset: Option<usize>,
    next_offset: Option<usize>,
}

impl TreeBuilder<'_> {
    fn page<T>(&mut self, rows: &mut Vec<T>, budget: usize) {
        let start = self.offset.unwrap_or_default().min(rows.len());
        let end = (start + self.limit.min(budget)).min(rows.len());
        self.next_offset = (end < rows.len()).then_some(end);
        rows.truncate(end);
        rows.drain(..start);
    }

    fn level(&mut self, paths: &[WeightedPath], depth: usize, budget: usize) -> Vec<CallTreeNode> {
        if budget == 0 {
            return Vec::new();
        }
        let mut branches = Vec::new();
        for group in paths.chunk_by(|a, b| a.methods.get(depth) == b.methods.get(depth)) {
            let Some(&mid) = group[0].methods.get(depth) else {
                continue;
            };
            let mut inclusive_weight = 0u64;
            let mut self_weight = 0u64;
            let mut exec_weight = 0u64;
            let mut wait_weight = 0u64;
            let mut deeper = false;
            for path in group {
                inclusive_weight = inclusive_weight.saturating_add(path.weight);
                exec_weight = exec_weight.saturating_add(path.exec_weight);
                wait_weight = wait_weight.saturating_add(path.wait_weight);
                if path.self_index == Some(depth) {
                    self_weight = self_weight.saturating_add(path.weight);
                }
                deeper |= path.methods.len() > depth + 1 || path.deeper;
            }
            branches.push((
                mid,
                group,
                inclusive_weight,
                self_weight,
                exec_weight,
                wait_weight,
                deeper,
            ));
        }
        // 只有当前查询的目标层可以分页。更深的子项整组返回或由前端携带完整路径续查。
        branches.sort_unstable_by(|a, b| b.2.cmp(&a.2).then_with(|| a.0.cmp(&b.0)));
        if self.offset.is_some() && self.page_depth == Some(depth) {
            self.page(&mut branches, budget);
        } else {
            if self.offset.is_none() {
                branches.truncate(self.limit);
            }
            if branches.len() > budget.min(self.limit) {
                return Vec::new();
            }
        }
        let available = budget - branches.len();
        let weight_sum: u128 = branches.iter().filter(|b| b.6).map(|b| b.2 as u128).sum();
        branches
            .into_iter()
            .map(
                |(mid, group, inclusive_weight, self_weight, exec_weight, wait_weight, deeper)| {
                    let children = if deeper && weight_sum > 0 {
                        let share = available as u128 * inclusive_weight as u128 / weight_sum;
                        self.level(group, depth + 1, share as usize)
                    } else {
                        Vec::new()
                    };
                    let sym = self.resolver.resolve(self.rec, mid, self.mode);
                    CallTreeNode {
                        frame_type: self
                            .rec
                            .methods
                            .get(mid as usize)
                            .and_then(|m| m.frame_type)
                            .map(str::to_owned),
                        trace_target: self.rec.trace_target(mid),
                        method_id: mid,
                        symbol: sym.display,
                        subsystem: sym.subsystem,
                        mod_id: sym.mod_id,
                        mod_name: sym.mod_name,
                        self_weight,
                        inclusive_weight,
                        exec_weight: self.is_activity.then_some(exec_weight),
                        wait_weight: self.is_activity.then_some(wait_weight),
                        share: inclusive_weight as f64 / self.denominator.max(1) as f64,
                        has_more: deeper && children.is_empty(),
                        children,
                    }
                },
            )
            .collect()
    }
}

/// 构造正向调用树（root -> callee）或反向调用者树（callee -> caller）。
/// 返回完整选区权重、当前页方法树以及下一页的偏移。方法根和归属条件不改变分母。
#[allow(clippy::too_many_arguments)]
pub fn build_call_tree(
    rec: &Recording,
    resolver: &dyn SymbolResolver,
    mode: SymbolDisplayMode,
    window: TimeWindow,
    thread_filter: Option<&HashSet<ThreadId>>,
    event_kind: impl Into<SampleSource>,
    filter: impl Into<CallTreeFilter>,
    reverse_callers: bool,
    max_depth: usize,
    max_children_per_node: usize,
) -> TreePage {
    let filter = filter.into();
    let depth_cap = max_depth.clamp(1, MAX_TREE_DEPTH);
    let mut groups = Vec::<ThreadBranch>::new();
    let mut assignments = Vec::new();
    if let Some(grouping) = filter.thread_grouping {
        let mut pools = HashMap::new();
        for thread in &rec.threads {
            let pool = (grouping == ThreadGrouping::Pool)
                .then(|| pool_name(thread))
                .flatten();
            let index = match pool {
                Some(name) => *pools.entry((thread.role, name)).or_insert(groups.len()),
                None => groups.len(),
            };
            if index == groups.len() {
                groups.push(ThreadBranch {
                    name: pool.unwrap_or(&thread.name),
                    ..Default::default()
                });
            }
            assignments.push((index, false));
        }
    } else {
        groups.push(ThreadBranch::default());
    }

    let read_path = |mut stack: StackId, path: &mut Vec<MethodId>| {
        path.clear();
        while let Some(node) = rec.stacks.node(stack) {
            path.push(node.method);
            stack = node.parent;
        }
        if !reverse_callers {
            path.reverse();
        }
    };
    let mut path = Vec::with_capacity(64);
    // 只有命中筛选条件的线程才能参与组装池。每条原始栈只计算一次归属和根位置。
    let mut membership = HashMap::new();
    let mut selected_roots = HashMap::new();
    let filtered = !filter.root_path.is_empty() || filter.attribution.is_some();
    let source = event_kind.into();
    let is_activity = source == SampleSource::Activity;
    let (denominator, stacks) =
        selected_stacks_split(rec, source, window, thread_filter, |s| {
            if filter
                .branch_thread_ids
                .as_ref()
                .is_some_and(|ids| !ids.contains(&s.thread_id))
            {
                return None;
            }
            let root = if filtered {
                let root = selected_roots.entry(s.stack_id).or_insert_with(|| {
                    read_path(s.stack_id, &mut path);
                    if let Some(group) = &filter.attribution {
                        let methods = match group.metric {
                            HotspotMetric::InclusiveWeight => &path[..],
                            HotspotMetric::SelfWeight if reverse_callers => {
                                std::slice::from_ref(path.first()?)
                            }
                            HotspotMetric::SelfWeight => std::slice::from_ref(path.last()?),
                        };
                        if !methods.iter().any(|&mid| {
                            *membership.entry(mid).or_insert_with(|| {
                                let symbol = resolver.resolve(rec, mid, mode);
                                match group.kind {
                                    AttributionGroup::Subsystems => symbol.subsystem == group.key,
                                    AttributionGroup::Mods => {
                                        symbol.mod_id.as_deref().unwrap_or("unattributed")
                                            == group.key
                                    }
                                }
                            })
                        }) {
                            return None;
                        }
                    }
                    filter.root_index(&path)
                });
                (*root)?
            } else {
                0
            };
            let index = if filter.thread_grouping.is_some() {
                let (index, active) = &mut assignments[s.thread_id as usize];
                *active = true;
                *index
            } else {
                0
            };
            Some((index, s.stack_id, root))
        });
    for (id, (index, active)) in assignments.into_iter().enumerate() {
        if active {
            groups[index].ids.push(id as ThreadId);
        }
    }
    for ((index, stack_id, root), (exec_weight, wait_weight)) in stacks {
        let weight = exec_weight.saturating_add(wait_weight);
        let group = &mut groups[index];
        group.weight = group.weight.saturating_add(weight);
        group.exec_weight = group.exec_weight.saturating_add(exec_weight);
        group.wait_weight = group.wait_weight.saturating_add(wait_weight);
        if stack_id == NO_STACK {
            continue;
        }
        read_path(stack_id, &mut path);
        let slice = &path[root..];
        let self_index = if reverse_callers {
            (root == 0).then_some(0)
        } else {
            Some(slice.len() - 1)
        };
        group.paths.push(WeightedPath {
            methods: slice[..slice.len().min(depth_cap)].into(),
            weight,
            exec_weight,
            wait_weight,
            self_index,
            deeper: slice.len() > depth_cap,
        });
    }
    let mut builder = TreeBuilder {
        rec,
        resolver,
        mode,
        denominator,
        is_activity,
        limit: max_children_per_node.clamp(
            1,
            if filter.offset.is_some() {
                MAX_TREE_CHILDREN
            } else {
                200
            },
        ),
        page_depth: filter
            .thread_grouping
            .is_none()
            .then_some(usize::from(!filter.root_path.is_empty())),
        offset: filter.offset,
        next_offset: None,
    };
    if filter.thread_grouping.is_none() {
        let paths = &mut groups[0].paths;
        paths.sort_unstable_by(|a, b| a.methods.cmp(&b.methods));
        let roots = builder.level(paths, 0, TREE_NODES);
        return TreePage {
            denominator,
            roots,
            thread_roots: None,
            next_offset: builder.next_offset,
        };
    }

    groups.retain(|group| !group.ids.is_empty());
    groups.sort_unstable_by(|a, b| {
        b.weight
            .cmp(&a.weight)
            .then_with(|| a.ids[0].cmp(&b.ids[0]))
    });
    builder.page(&mut groups, TREE_NODES);
    // 聚焦方法时，尽量让每个命中的线程直接显示该方法，避免冷分支需要再次请求同一个根。
    let reserve_root = usize::from(!filter.root_path.is_empty() && groups.len() <= TREE_NODES / 2);
    let available = TREE_NODES - groups.len() * (1 + reserve_root);
    let total: u128 = groups
        .iter()
        .filter(|g| !g.paths.is_empty())
        .map(|g| g.weight as u128)
        .sum();
    let mut threads = Vec::with_capacity(groups.len());
    for mut group in groups {
        let children = if group.paths.is_empty() {
            Vec::new()
        } else {
            let budget =
                reserve_root + (available as u128 * group.weight as u128 / total.max(1)) as usize;
            group
                .paths
                .sort_unstable_by(|a, b| a.methods.cmp(&b.methods));
            builder.level(&group.paths, 0, budget)
        };
        let symbol = match group.ids.as_slice() {
            [id] => rec.threads[*id as usize].name.clone(),
            _ => group.name.to_owned(),
        };
        threads.push(ThreadRoot {
            thread_ids: group.ids.into_iter().map(|id| format!("t{id}")).collect(),
            symbol,
            inclusive_weight: group.weight,
            exec_weight: is_activity.then_some(group.exec_weight),
            wait_weight: is_activity.then_some(group.wait_weight),
            share: group.weight as f64 / denominator.max(1) as f64,
            has_more: !group.paths.is_empty() && children.is_empty(),
            children,
        });
    }
    TreePage {
        denominator,
        roots: Vec::new(),
        thread_roots: Some(threads),
        next_offset: builder.next_offset,
    }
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
pub fn partition_exclusive_waits(
    window: TimeWindow,
    intervals: &[WaitInterval],
) -> WaitPartitionResult {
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
                intervals.push(WaitInterval {
                    start_ns: sp.start_ns,
                    end_ns: sp.end_ns,
                    reason: "JDK_PARK".to_owned(),
                    priority: 1,
                });
            }
            SpanKind::ThreadSleep => {
                intervals.push(WaitInterval {
                    start_ns: sp.start_ns,
                    end_ns: sp.end_ns,
                    reason: "JDK_SLEEP".to_owned(),
                    priority: 1,
                });
            }
            SpanKind::JavaMonitorEnter | SpanKind::JavaMonitorWait | SpanKind::NativeLock => {
                intervals.push(WaitInterval {
                    start_ns: sp.start_ns,
                    end_ns: sp.end_ns,
                    reason: match sp.kind {
                        SpanKind::NativeLock => "NATIVE_LOCK",
                        SpanKind::JavaMonitorWait => "MONITOR_WAIT",
                        _ => "LOCK_CONTENTION",
                    }
                    .to_owned(),
                    priority: 1,
                });
            }
            _ => {}
        }
    }

    // 有效线程存活窗口裁剪
    let eff_win = effective_thread_window(rec, window, thread_id);
    if has_explicit {
        return Some((
            partition_exclusive_waits(eff_win, &intervals),
            "measured_spans",
        ));
    }

    // 帧汇总没有可供去重的起止时刻，不能与阈值过滤后的底层等待直接相加。
    let java_tid = rec
        .thread(thread_id)
        .map(|t| t.java_thread_id)
        .unwrap_or(-1);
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
    (!intervals.is_empty()).then(|| {
        (
            partition_exclusive_waits(eff_win, &intervals),
            "jdk_threshold_lower_bound",
        )
    })
}

pub fn effective_thread_window(
    rec: &Recording,
    window: TimeWindow,
    thread_id: ThreadId,
) -> TimeWindow {
    let Some(t) = rec.thread(thread_id) else {
        return window;
    };
    let s = t
        .start_ns
        .map(|v| v.max(window.start_ns))
        .unwrap_or(window.start_ns);
    let e = t
        .end_ns
        .map(|v| v.min(window.end_ns))
        .unwrap_or(window.end_ns);
    if e > s {
        TimeWindow {
            start_ns: s,
            end_ns: e,
        }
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
    pub weight: u64,
    pub sample_count: u64,
    pub java_samples: u64,
    pub native_samples: u64,
    pub allocation_bytes: u64,
    pub avg_fps: Option<f64>,
    pub low_fps: Option<f64>,
    pub p99_frame_ms: Option<f64>,
    pub sim_speed_pct: Option<f64>,
    pub gc_pause_ns: String,
    pub max_frame_ms: Option<f64>,
    pub frame_count: u32,
}

pub fn build_timeline(
    rec: &Recording,
    window: TimeWindow,
    buckets: usize,
    thread_filter: Option<&HashSet<ThreadId>>,
    source: SampleSource,
) -> Vec<TimelineBucket> {
    let n = buckets.clamp(1, 2000);
    let dur = window.duration_ns().max(1);
    let mut counts = vec![0u64; n];
    let mut weights = vec![0u64; n];
    let mut java = vec![0u64; n];
    let mut native = vec![0u64; n];
    let mut allocations = vec![0u64; n];
    let allocation_kind = if rec
        .sources
        .contains(&SampleSource::Event(SampleKind::ObjectAllocationSample))
    {
        SampleKind::ObjectAllocationSample
    } else {
        SampleKind::Tlab
    };
    let mut durations = vec![Vec::new(); n];
    let mut sim = vec![(0i128, 0i128); n];
    let mut gc_ns = vec![0i64; n];
    let mut max_frame = vec![None::<f64>; n];
    let mut f_counts = vec![0u32; n];

    let bucket_of = |t: i64| -> usize {
        let rel = (t - window.start_ns).clamp(0, dur - 1) as u128;
        // 返回的左右边界按向下取整计算。事件恰好落在边界时应进入右桶。
        (((rel + 1) * n as u128 - 1) / dur as u128) as usize
    };

    let boundary = |i: usize| window.start_ns + (dur as i128 * i as i128 / n as i128) as i64;
    let scale = source.scale(rec);
    for s in &rec.samples {
        if thread_filter.is_some_and(|ids| !ids.contains(&s.thread_id)) {
            continue;
        }
        let idx = bucket_of(s.time_ns);
        if window.contains_point(s.time_ns) {
            counts[idx] += 1;
            match s.kind {
                SampleKind::ExecutionSample => java[idx] += 1,
                SampleKind::NativeMethodSample => native[idx] += 1,
                kind if kind == allocation_kind => {
                    allocations[idx] = allocations[idx].saturating_add(s.weight)
                }
                _ => {}
            }
        }
        if !source.matches_sample(rec, s) || s.in_window(window) == 0 {
            continue;
        }
        let last = bucket_of(s.time_ns.saturating_add(s.span_ns));
        let factor = scale(s);
        for (i, weight) in weights.iter_mut().enumerate().take(last + 1).skip(idx) {
            let part = s.in_window(TimeWindow {
                start_ns: boundary(i),
                end_ns: boundary(i + 1),
            });
            *weight = weight.saturating_add(part.saturating_mul(factor));
        }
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
        for (i, pause) in gc_ns.iter_mut().enumerate() {
            let bs = boundary(i);
            let be = boundary(i + 1);
            if be > bs {
                *pause = union_duration_ns(
                    TimeWindow {
                        start_ns: bs,
                        end_ns: be,
                    },
                    &gc_spans,
                );
            }
        }
    }

    for f in &rec.frames {
        if let Some((s, _)) = window.overlap(f.start_ns, f.end_ns) {
            let b = bucket_of(s);
            let ms = ((f.end_ns - f.start_ns).max(0) as f64) / 1_000_000.0;
            // 趋势以帧起点归桶，避免跨桶帧被重复计数。边缘残帧不参与 FPS。
            if window.contains_span_completely(f.start_ns, f.end_ns)
                && f.status == "COMPLETE"
                && !f.paused
            {
                durations[b].push(ms);
                if f.sim_delta_ns > 0 {
                    sim[b].0 += f.sim_delta_ns as i128;
                    sim[b].1 += (f.end_ns - f.start_ns) as i128;
                }
            }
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
            let frames = &mut durations[i];
            frames.sort_unstable_by(f64::total_cmp);
            TimelineBucket {
                start_ns: bs.to_string(),
                end_ns: be.to_string(),
                weight: weights[i],
                sample_count: counts[i],
                java_samples: java[i],
                native_samples: native[i],
                allocation_bytes: allocations[i],
                avg_fps: (!frames.is_empty())
                    .then(|| 1000. * frames.len() as f64 / frames.iter().sum::<f64>()),
                p99_frame_ms: (!frames.is_empty()).then(|| percentile_linear(frames, 0.99)),
                low_fps: (!frames.is_empty()).then(|| tail_low_fps(frames, 0.01).0),
                sim_speed_pct: (sim[i].1 > 0).then(|| 100. * sim[i].0 as f64 / sim[i].1 as f64),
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

#[cfg(test)]
mod tree_tests {
    use super::*;
    use crate::model::{RecordingBuilder, SampleRecord};
    use crate::query::{execute_attribution, execute_compare};
    use HotspotMetric::{InclusiveWeight, SelfWeight};
    use SampleKind::{ExecutionSample, NativeMethodSample, ObjectAllocationSample};

    const WINDOW: TimeWindow = TimeWindow {
        start_ns: 0,
        end_ns: 100,
    };
    const MODE: SymbolDisplayMode = SymbolDisplayMode::Raw;

    fn sample(stack_id: StackId, kind: SampleKind, weight: u64) -> SampleRecord {
        SampleRecord {
            state: 0,
            span_ns: 0,
            time_ns: 10,
            thread_id: 0,
            stack_id,
            kind,
            weight,
            chunk_index: 0,
            byte_offset: 0,
        }
    }

    #[test]
    fn wall_batches_and_duration_events_conserve_weight_across_buckets() {
        let mut b = RecordingBuilder::new("wall", 0);
        b.sampling.push(crate::model::SamplingConfig {
            wall_ns: Some(10),
            has_wall: true,
            ..Default::default()
        });
        // 实际命中 10、20、30、40、50，20 和 40 都恰好落在分桶边界。
        b.samples.push(SampleRecord {
            span_ns: 40,
            ..sample(0, SampleKind::Wall, 5)
        });
        b.samples.push(SampleRecord {
            span_ns: 40,
            ..sample(0, SampleKind::ThreadPark, 40)
        });
        let rec = b.finish();
        let weights = |source| {
            build_timeline(&rec, WINDOW, 5, None, source)
                .into_iter()
                .map(|b| b.weight)
                .collect::<Vec<_>>()
        };
        assert_eq!(weights(SampleKind::Wall.into()), [10, 20, 20, 0, 0]);
        assert_eq!(weights(SampleSource::Waits), [10, 20, 10, 0, 0]);
        let win = TimeWindow {
            start_ns: 20,
            end_ns: 50,
        };
        assert_eq!(
            selected_stacks(&rec, SampleKind::Wall.into(), win, None, |_| Some(())).0,
            30
        );
        assert_eq!(
            selected_stacks(&rec, SampleSource::Waits, win, None, |_| Some(())).0,
            30
        );
    }

    #[test]
    fn cpu_period_is_per_chunk_and_unknown_rates_only_allow_relative_weights() {
        use crate::model::{ActiveSettingRecord, SamplingConfig};
        let config = |engine: &str, period: &str| {
            let mut config = SamplingConfig::from_settings(
                &[
                    ("jdk.ActiveRecording", "engine", engine),
                    ("jdk.ActiveRecording", "event", "cpu"),
                    ("jdk.ExecutionSample", "interval", period),
                ]
                .map(|(e, k, v)| ActiveSettingRecord {
                    event_name: e.into(),
                    setting_name: k.into(),
                    value: v.into(),
                }),
            );
            assert_eq!(config.execution, Some(SampleKind::Cpu));
            config.has_cpu = true;
            config
        };
        let mut b = RecordingBuilder::new("joint", 0);
        b.sampling.extend([
            SamplingConfig::default(),
            config("perf_events", "500000"),
            config("ctimer", "2000000"),
        ]);
        let tid = b.intern_thread(1, 1, "main");
        b.samples.push(sample(0, ExecutionSample, 1));
        b.samples.push(sample(0, NativeMethodSample, 1));
        for chunk_index in 1..=2 {
            b.samples.push(SampleRecord {
                chunk_index,
                thread_id: tid,
                ..sample(0, SampleKind::Cpu, 1)
            });
        }
        let mut rec = b.finish();
        let cpu = rec.default_source();
        assert_eq!(cpu.unit(&rec), "ns");
        assert_eq!(cpu.interval(&rec), None);
        let total =
            |rec: &Recording, source| selected_stacks(rec, source, WINDOW, None, |_| Some(())).0;
        assert_eq!(total(&rec, cpu), 2_500_000);
        assert_eq!(total(&rec, SampleSource::Execution), 2);
        let summary = crate::query::execute_summary("a", "v1", &rec, Some(WINDOW));
        assert_eq!(
            summary.threads[0].activity.cpu_ns.as_deref(),
            Some("2500000")
        );
        assert_eq!(summary.threads[0].activity.wall_ns, None);
        rec.sampling[1] = config("ctimer", "100000");
        assert_eq!(cpu.unit(&rec), "samples");
        assert_eq!(total(&rec, cpu), 2);
    }

    #[test]
    fn trace_includes_partial_time_but_percentiles_use_only_complete_calls() {
        let mut b = RecordingBuilder::new("trace", 0);
        let method = b.intern_method("", "pkg/Engine", "update", "(F)V");
        let init = b.intern_method("", "pkg/Engine", "<init>", "()V");
        let stack = b.stacks.intern_node(0, method, 10, 0, 2, false);
        for (time_ns, span_ns) in [(10, 5), (20, 12), (90, 50)] {
            b.samples.push(SampleRecord {
                time_ns,
                span_ns,
                ..sample(stack, SampleKind::Trace, span_ns as u64)
            });
        }
        let rec = b.finish();
        assert_eq!(rec.trace_target(init), None);
        let hits = crate::query::execute_hotspots(
            "a",
            "v1",
            &rec,
            &RawSymbolResolver,
            MODE,
            Some(WINDOW),
            None,
            SampleKind::Trace,
            SelfWeight,
            None,
            0,
            10,
        );
        assert_eq!(hits.rows[0].weight, "27");
        assert_eq!(
            hits.rows[0].trace_target.as_deref(),
            Some("pkg.Engine.update(F)V")
        );
        let trace = hits.rows[0].trace.as_ref().unwrap();
        assert_eq!(trace.calls, 2);
        assert_eq!(trace.p95_ns, "12");
        assert_eq!(trace.p99_ns, "12");
    }

    struct Resolver;

    impl SymbolResolver for Resolver {
        fn resolve(
            &self,
            rec: &Recording,
            mid: MethodId,
            mode: SymbolDisplayMode,
        ) -> ResolvedSymbol {
            let mut symbol = RawSymbolResolver.resolve(rec, mid, mode);
            if symbol.raw_owner == "pkg/Mod" {
                symbol.mod_id = Some("test-mod".into());
                symbol.subsystem = "combat".into();
            }
            symbol
        }
    }

    #[test]
    fn mixed_execution_preserves_weights_and_original_attribution_across_drilldown() {
        let mut b = RecordingBuilder::new("mixed", 0);
        let main = b.intern_method("", "pkg/Game", "start", "()V");
        let run = b.intern_method("", "pkg/Mod", "run", "()V");
        let stub = b.intern_method("", "", "itable stub", "()L;");
        let a = b.stacks.intern_node(0, main, 1, 0, 2, false);
        let b1 = b.stacks.intern_node(a, run, 2, 0, 2, false);
        let c = b.stacks.intern_node(b1, stub, -1, 0, 3, false);
        b.samples.extend([
            sample(b1, ExecutionSample, 2),
            sample(c, ExecutionSample, 1),
            sample(c, NativeMethodSample, 4),
            sample(a, NativeMethodSample, 2),
            sample(NO_STACK, NativeMethodSample, 1),
            sample(c, ObjectAllocationSample, 8192),
            SampleRecord {
                time_ns: 100,
                ..sample(c, ExecutionSample, 10)
            },
            SampleRecord {
                thread_id: 1,
                ..sample(c, NativeMethodSample, 10)
            },
        ]);
        let rec = b.finish();
        let threads = HashSet::from([0]);
        let tf = Some(&threads);
        let source = SampleSource::Execution;
        let tree = |filter: CallTreeFilter, reverse| {
            let page = build_call_tree(
                &rec, &Resolver, MODE, WINDOW, tf, source, filter, reverse, 48, 200,
            );
            assert_eq!(page.denominator, 10);
            page.roots
        };
        let roots = tree(CallTreeFilter::default(), false);
        let leaf = &roots[0].children[0].children[0];
        assert_eq!(roots[0].inclusive_weight, 9);
        assert_eq!(leaf.symbol, "itable stub");
        assert_eq!(leaf.self_weight, 5);
        assert_eq!(leaf.share, 0.5);
        assert_eq!(Resolver.resolve(&rec, stub, MODE).raw_descriptor, "()L;");
        let hot = compute_hotspots(&rec, &Resolver, MODE, WINDOW, tf, source, SelfWeight, None);
        assert_eq!((hot.denominator, hot.stackless_weight), (10, 1));
        assert_eq!(hot.rows[0].share, leaf.share);
        let comparison = execute_compare(
            &rec,
            &rec,
            &Resolver,
            &Resolver,
            MODE,
            Some(WINDOW),
            Some(WINDOW),
            tf,
            tf,
            source,
            SelfWeight,
            false,
            10,
        );
        let row = comparison
            .rows
            .iter()
            .find(|r| r.key == leaf.symbol)
            .unwrap();
        assert_eq!((row.before_share, row.after_share), (0.5, 0.5));

        for (metric, expected) in [(SelfWeight, 2), (InclusiveWeight, 7)] {
            let buckets =
                execute_attribution(&rec, &Resolver, MODE, Some(WINDOW), tf, source, metric);
            for (kind, key, rows) in [
                (AttributionGroup::Mods, "test-mod", &buckets.mods),
                (AttributionGroup::Subsystems, "combat", &buckets.subsystems),
            ] {
                let bucket = rows.iter().find(|b| b.key == key).unwrap();
                let filter = CallTreeFilter {
                    root_path: vec![main, run],
                    exact_path: true,
                    attribution: Some(AttributionFilter {
                        kind,
                        key: key.into(),
                        metric,
                    }),
                    offset: Some(0),
                    ..Default::default()
                };
                let roots = tree(filter, false);
                assert_eq!(roots[0].inclusive_weight, expected);
                assert_eq!(roots[0].share, bucket.share);
            }
            let callers = tree(
                CallTreeFilter {
                    root_path: vec![run],
                    exact_path: metric == SelfWeight,
                    ..Default::default()
                },
                true,
            );
            assert_eq!(callers[0].inclusive_weight, expected);
            assert_eq!(callers[0].self_weight, 2);
            assert_eq!(callers[0].children[0].method_id, main);
            assert_eq!(callers[0].children[0].self_weight, 0);
        }
    }

    #[test]
    fn worker_pool_names_respect_pool_number_and_role() {
        let mut b = RecordingBuilder::new("pools", 0);
        let method = b.intern_method("", "pkg/Game", "run", "()V");
        let stack = b.stacks.intern_node(0, method, 1, 0, 2, false);
        let names = [
            ("SSOptimizer-Shared-Worker", "SSOptimizer-Shared-Worker"),
            ("Stride", "Stride"),
            ("Physics-Worker", "Physics-Worker"),
            ("Physics-2-Worker", "Physics-2-Worker"),
            ("SSOptimizer-ImagePreload", "SSOptimizer-ImagePreload"),
            ("SSOptimizer-SoundLoad", "SSOptimizer-SoundLoad"),
            ("SSOptimizer-TexCompress", "SSOptimizer-TexCompress"),
            ("pool-1-thread", "pool-1"),
            ("pool-2-thread", "pool-2"),
            ("ForkJoinPool-1-worker", "ForkJoinPool-1"),
            ("ForkJoinPool-2-worker", "ForkJoinPool-2"),
            ("ForkJoinPool.commonPool-worker", "ForkJoinPool.commonPool"),
        ];
        let mut record = |name: &str, role| {
            let id = b.threads.len() as i64 + 10;
            let tid = b.intern_thread(id, id, name);
            if let Some(role) = role {
                b.threads[tid as usize].role = role;
            }
            b.samples.push(SampleRecord {
                thread_id: tid,
                ..sample(stack, ExecutionSample, 1)
            });
        };
        for (stem, _) in names {
            record(&format!("{stem}-0"), None);
            record(&format!("{stem}-1"), None);
        }
        let separate = [
            "SSOptimizer-TexCompress-Prep",
            "SSOptimizer-ScriptWarmup-1",
            "SSOptimizer-ScriptWarmup-2",
            "SSOptimizer-FontScan-1",
            "SSOptimizer-FontScan-2",
            "Thread-1",
            "Thread-2",
            "main",
            "SSOptimizer-Render",
            "pool-a-thread-1",
            "pool-a-thread-2",
        ];
        for name in separate {
            record(name, None);
        }
        record("Stride-2", Some(ThreadRole::Other));
        record("Stride-3", Some(ThreadRole::Main));
        record("Stride-4", Some(ThreadRole::Render));
        let rec = b.finish();
        let filter = CallTreeFilter {
            thread_grouping: Some(ThreadGrouping::Pool),
            ..Default::default()
        };
        let page = build_call_tree(
            &rec,
            &Resolver,
            MODE,
            WINDOW,
            None,
            SampleSource::Execution,
            filter,
            false,
            10,
            100,
        );
        let groups = page.thread_roots.unwrap();
        assert_eq!(groups.len(), names.len() + separate.len() + 3);
        for (row, (_, expected)) in groups.iter().zip(names) {
            assert_eq!(row.symbol, expected);
            assert_eq!(row.thread_ids.len(), 2);
            assert_eq!(row.children[0].inclusive_weight, 2);
        }
        assert!(
            groups[names.len()..]
                .iter()
                .all(|r| r.thread_ids.len() == 1)
        );
    }

    #[test]
    fn grouped_paths_preserve_the_window_denominator_and_thread_intersection() {
        let mut b = RecordingBuilder::new("mixed groups", 0);
        let w1 = b.intern_thread(3, 3, "Stride-1");
        let w2 = b.intern_thread(4, 4, "Stride-2");
        let main = b.intern_thread(1, 1, "main");
        let run = b.intern_method("", "pkg/Game", "run", "()V");
        let work = b.intern_method("", "pkg/Mod", "tick", "()V");
        let outer = b.stacks.intern_node(0, run, 1, 0, 2, false);
        let inner = b.stacks.intern_node(outer, work, 2, 0, 2, false);
        for (thread_id, stack, kind, weight) in [
            (w1, inner, ExecutionSample, 2),
            (w1, NO_STACK, NativeMethodSample, 1),
            (w2, outer, NativeMethodSample, 3),
            (main, inner, NativeMethodSample, 2),
            (0, NO_STACK, ExecutionSample, 2),
            (w1, inner, ObjectAllocationSample, 1024),
            (w2, inner, ObjectAllocationSample, 3072),
        ] {
            b.samples.push(SampleRecord {
                thread_id,
                ..sample(stack, kind, weight)
            });
        }
        let rec = b.finish();
        let filter = CallTreeFilter {
            thread_grouping: Some(ThreadGrouping::Pool),
            offset: Some(0),
            ..Default::default()
        };
        let query = |filter, reverse| {
            build_call_tree(
                &rec,
                &Resolver,
                MODE,
                WINDOW,
                None,
                SampleSource::Execution,
                filter,
                reverse,
                8,
                100,
            )
        };
        let page = query(filter.clone(), false);
        let rows = page.thread_roots.unwrap();
        assert_eq!(page.denominator, 10);
        assert_eq!((rows[0].symbol.as_str(), rows[0].share), ("Stride", 0.6));
        assert_eq!(rows[0].children[0].inclusive_weight, 5);
        assert_eq!(rows[1].thread_ids, ["t0"]);
        assert!(!rows[1].has_more && rows[1].children.is_empty());
        for reverse in [false, true] {
            let page = query(
                CallTreeFilter {
                    root_path: if reverse {
                        vec![work, run]
                    } else {
                        vec![run, work]
                    },
                    exact_path: true,
                    ..filter.clone()
                },
                reverse,
            );
            let rows = page.thread_roots.unwrap();
            assert_eq!(rows.len(), 2);
            assert_eq!(rows[0].symbol, "Stride-1");
            assert_eq!(rows[0].thread_ids, ["t1"]);
            assert_eq!(rows[0].share, 0.2);
            assert_eq!(
                rows[0].children[0].method_id,
                if reverse { run } else { work }
            );
            assert_eq!(rows[0].children[0].self_weight, if reverse { 0 } else { 2 });
            let grouped = query(
                CallTreeFilter {
                    attribution: Some(AttributionFilter {
                        kind: AttributionGroup::Mods,
                        key: "test-mod".into(),
                        metric: SelfWeight,
                    }),
                    ..filter.clone()
                },
                reverse,
            );
            assert_eq!(grouped.thread_roots.unwrap()[0].thread_ids, ["t1"]);
        }
        let bytes = build_call_tree(
            &rec,
            &Resolver,
            MODE,
            WINDOW,
            None,
            ObjectAllocationSample,
            filter,
            false,
            8,
            100,
        );
        assert_eq!(bytes.denominator, 4096);
        assert_eq!(
            bytes.thread_roots.unwrap()[0].children[0].inclusive_weight,
            4096
        );
        let branch = CallTreeFilter {
            branch_thread_ids: Some(HashSet::from([w1, main])),
            root_path: vec![run, work],
            exact_path: true,
            ..Default::default()
        };
        let selected = HashSet::from([w1, w2]);
        let page = build_call_tree(
            &rec,
            &Resolver,
            MODE,
            WINDOW,
            Some(&selected),
            SampleSource::Execution,
            branch,
            false,
            8,
            100,
        );
        assert_eq!(page.denominator, 6);
        assert_eq!(page.roots[0].share, 2. / 6.);
        assert!(page.thread_roots.is_none());
    }

    #[test]
    fn thread_roots_share_one_node_budget_and_defer_wide_method_lists() {
        let mut b = RecordingBuilder::new("many threads", 0);
        let method = b.intern_method("", "pkg/Game", "call", "()V");
        let mut stack = NO_STACK;
        for _ in 0..MAX_TREE_DEPTH {
            stack = b.stacks.intern_node(stack, method, 1, 0, 2, false);
        }
        for i in 1..=256 {
            let thread_id = b.intern_thread(i, i, &format!("Thread-{i}"));
            b.samples.push(SampleRecord {
                thread_id,
                ..sample(stack, ExecutionSample, 1)
            });
        }
        let rec = b.finish();
        let filter = CallTreeFilter {
            thread_grouping: Some(ThreadGrouping::Thread),
            offset: Some(0),
            ..Default::default()
        };
        let page = build_call_tree(
            &rec,
            &Resolver,
            MODE,
            WINDOW,
            None,
            SampleSource::Execution,
            filter,
            true,
            64,
            1024,
        );
        let rows = page.thread_roots.unwrap();
        let mut nodes = rows.len();
        for row in rows {
            let mut children = &row.children;
            while let Some(child) = children.first() {
                nodes += 1;
                assert_eq!(child.has_more, child.children.is_empty());
                children = &child.children;
            }
        }
        assert_eq!(nodes, TREE_NODES);

        let mut uneven = rec;
        uneven.samples[0].weight = 1_000_000;
        let focus = CallTreeFilter {
            root_path: vec![method],
            thread_grouping: Some(ThreadGrouping::Thread),
            offset: Some(0),
            ..Default::default()
        };
        let page = build_call_tree(
            &uneven,
            &Resolver,
            MODE,
            WINDOW,
            None,
            SampleSource::Execution,
            focus,
            false,
            64,
            1024,
        );
        let rows = page.thread_roots.unwrap();
        assert!(
            rows.iter()
                .all(|row| row.children.len() == 1 && row.children[0].method_id == method)
        );
        assert!(rows[1].children[0].has_more);
    }

    #[test]
    fn wide_trees_page_roots_and_deferred_siblings_without_losing_weight() {
        let mut b = RecordingBuilder::new("wide", 0);
        let root = b.intern_method("", "pkg/Game", "dispatch", "()V");
        let parent = b.stacks.intern_node(NO_STACK, root, 1, 0, 2, false);
        for i in 0..TREE_NODES + 3 {
            let method = b.intern_method("", "pkg/Game", &format!("call{i}"), "()V");
            let stack = b.stacks.intern_node(parent, method, 2, 0, 2, false);
            b.samples.push(sample(stack, ExecutionSample, 1));
        }
        let rec = b.finish();
        let query = |root_path, offset, reverse| {
            build_call_tree(
                &rec,
                &Resolver,
                MODE,
                WINDOW,
                None,
                SampleSource::Execution,
                CallTreeFilter {
                    root_path,
                    offset: Some(offset),
                    exact_path: true,
                    ..Default::default()
                },
                reverse,
                48,
                MAX_TREE_CHILDREN,
            )
        };
        let TreePage {
            denominator: total,
            roots: first,
            next_offset: cursor,
            ..
        } = query(vec![], 0, false);
        assert!(first[0].has_more && first[0].children.is_empty());
        assert_eq!(cursor, None);
        for reverse in [false, true] {
            let mut seen = HashSet::new();
            let mut offset = 0;
            loop {
                let path = if reverse { vec![] } else { vec![root] };
                let TreePage {
                    denominator: denom,
                    roots,
                    next_offset: next,
                    ..
                } = query(path, offset, reverse);
                assert_eq!(denom, total);
                let page = if reverse { &roots } else { &roots[0].children };
                for row in page {
                    assert_eq!(row.inclusive_weight, 1);
                    assert!(seen.insert(row.method_id));
                }
                let Some(next) = next else { break };
                assert_eq!(next, MAX_TREE_CHILDREN);
                offset = next;
            }
            assert_eq!(seen.len(), total as usize);
        }
    }

    #[test]
    fn recursion_and_deferred_depth_respect_the_original_branch() {
        let mut b = RecordingBuilder::new("recursive", 0);
        let a = b.intern_method("", "pkg/A", "run", "()V");
        let leaf = b.intern_method("", "pkg/A", "leaf", "()V");
        let mut stack = NO_STACK;
        for _ in 0..MAX_TREE_DEPTH + 1 {
            stack = b.stacks.intern_node(stack, a, 1, 0, 2, false);
        }
        let stack = b.stacks.intern_node(stack, leaf, 1, 0, 2, false);
        b.samples.push(sample(stack, ExecutionSample, 1));
        let rec = b.finish();
        let query = |root_path, exact_path| {
            build_call_tree(
                &rec,
                &Resolver,
                MODE,
                WINDOW,
                None,
                SampleSource::Execution,
                CallTreeFilter {
                    root_path,
                    exact_path,
                    ..Default::default()
                },
                false,
                MAX_TREE_DEPTH,
                200,
            )
            .roots
        };
        let initial = query(vec![], true);
        let mut last = &initial[0];
        for _ in 1..MAX_TREE_DEPTH {
            last = &last.children[0];
        }
        assert!(last.has_more && last.children.is_empty());
        assert_eq!(last.self_weight, 0);
        let tail = query(vec![a; MAX_TREE_DEPTH], true);
        assert_eq!(tail[0].children[0].children[0].method_id, leaf);
        assert_eq!(tail[0].children[0].children[0].self_weight, 1);
        assert!(query(vec![a, leaf], false).is_empty());
        assert!(query(vec![leaf], true).is_empty());
        assert_eq!(query(vec![leaf], false)[0].share, 1.);
    }
}
