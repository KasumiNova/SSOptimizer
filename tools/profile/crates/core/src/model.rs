use serde::{Deserialize, Serialize};
use std::collections::{BTreeMap, HashMap, HashSet};

pub type StringId = u32;
pub type ThreadId = u32;
pub type MethodId = u32;
pub type StackId = u32;

pub const NO_STACK: StackId = 0;
pub const MISSING_ID: i64 = -1;

/// 字符串驻留表：同一字符串在整份录制内只存一份 UTF-8 副本。
#[derive(Debug, Default, Clone)]
pub struct StringPool {
    values: Vec<String>,
    index: HashMap<String, StringId>,
}

impl StringPool {
    pub fn new() -> Self {
        let mut pool = Self::default();
        pool.intern("");
        pool
    }

    pub fn intern(&mut self, s: &str) -> StringId {
        if let Some(&id) = self.index.get(s) {
            return id;
        }
        let id = self.values.len() as StringId;
        let owned = s.to_owned();
        self.values.push(owned.clone());
        self.index.insert(owned, id);
        id
    }

    pub fn get(&self, id: StringId) -> &str {
        self.values.get(id as usize).map(|s| s.as_str()).unwrap_or("")
    }

    pub fn len(&self) -> usize {
        self.values.len()
    }

    pub fn is_empty(&self) -> bool {
        self.values.is_empty()
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum ThreadRole {
    Main,
    Render,
    SharedWorker,
    Jvm,
    Other,
}

#[derive(Debug, Clone)]
pub struct ThreadRecord {
    pub id: ThreadId,
    pub java_thread_id: i64,
    pub os_thread_id: i64,
    pub name: String,
    pub name_history: Vec<String>,
    pub role: ThreadRole,
    pub role_basis: &'static str,
    pub pool_name: Option<String>,
    pub pool_basis: &'static str,
    pub start_ns: Option<i64>,
    pub end_ns: Option<i64>,
    pub first_seen_ns: Option<i64>,
    pub last_seen_ns: Option<i64>,
}

#[derive(Debug, Clone, PartialEq, Eq, Hash)]
pub struct MethodKey {
    pub loader_domain: StringId,
    pub owner: StringId,
    pub name: StringId,
    pub descriptor: StringId,
}

#[derive(Debug, Clone)]
pub struct MethodRecord {
    pub id: MethodId,
    pub frame_type: Option<&'static str>,
    pub loader_domain: StringId,
    pub owner: StringId,
    pub name: StringId,
    pub descriptor: StringId,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
pub struct StackNodeKey {
    pub parent: StackId,
    pub method: MethodId,
    pub line_number: i32,
    pub bci: i32,
    pub frame_type: u8,
}

/// 共享前缀调用栈节点：`parent` 指向调用者（caller），样本引用的节点即栈顶被调方法（self），
/// `parent == NO_STACK` 表示调用链最外层根节点。
#[derive(Debug, Clone, Copy)]
pub struct StackNode {
    pub parent: StackId,
    pub method: MethodId,
    pub line_number: i32,
    pub bci: i32,
    pub frame_type: u8,
    pub truncated: bool,
}

#[derive(Debug, Default, Clone)]
pub struct StackTree {
    /// 下标 0 保留给 NO_STACK。
    nodes: Vec<StackNode>,
    intern: HashMap<StackNodeKey, StackId>,
}

impl StackTree {
    pub fn new() -> Self {
        Self {
            nodes: vec![StackNode {
                parent: NO_STACK,
                method: 0,
                line_number: -1,
                bci: -1,
                frame_type: 0,
                truncated: false,
            }],
            intern: HashMap::new(),
        }
    }

    pub fn intern_node(
        &mut self,
        parent: StackId,
        method: MethodId,
        line_number: i32,
        bci: i32,
        frame_type: u8,
        truncated: bool,
    ) -> StackId {
        let key = StackNodeKey {
            parent,
            method,
            line_number,
            bci,
            frame_type,
        };
        if let Some(&id) = self.intern.get(&key) {
            if truncated {
                self.nodes[id as usize].truncated = true;
            }
            return id;
        }
        let id = self.nodes.len() as StackId;
        self.nodes.push(StackNode {
            parent,
            method,
            line_number,
            bci,
            frame_type,
            truncated,
        });
        self.intern.insert(key, id);
        id
    }

    pub fn node(&self, id: StackId) -> Option<&StackNode> {
        if id == NO_STACK {
            return None;
        }
        self.nodes.get(id as usize)
    }

    pub fn len(&self) -> usize {
        self.nodes.len().saturating_sub(1)
    }

    pub fn is_empty(&self) -> bool {
        self.len() == 0
    }
}

pub use crate::signals::{SampleKind, SampleRecord, SampleSource, SamplingConfig};

#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum SpanKind {
    NativeLock,
    ThreadPark,
    ThreadSleep,
    JavaMonitorEnter,
    JavaMonitorWait,
    GcCycle,
    GcPause,
    Safepoint,
    Compilation,
    SsoWork,
    SsoLoadStage,
    SsoSaveStage,
    FlareReplay,
    FlarePresent,
    FlareWait,
    StrideBatch,
    StrideSlice,
    StrideWait,
}

#[derive(Debug, Clone)]
pub struct SpanRecord {
    pub start_ns: i64,
    pub end_ns: i64,
    pub thread_id: ThreadId,
    pub kind: SpanKind,
    pub stack_id: StackId,
    pub label: StringId,
    pub detail: StringId,
    pub primary_id: i64,
    pub secondary_id: i64,
    pub count: i32,
    pub chunk_index: u32,
    pub byte_offset: u32,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct SessionMetadata {
    pub session_id: i64,
    pub schema_version: i32,
    pub build: String,
    pub game_build: String,
    pub namespace: String,
    pub preset: String,
    pub profile_event: String,
    pub interval_ms: i32,
    pub enabled_groups: String,
    pub thresholds: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct CpuInfoMetadata {
    pub cpu: String,
    pub description: String,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub model: Option<String>,
    pub sockets: i32,
    pub cores: i32,
    pub hw_threads: i32,
}

impl CpuInfoMetadata {
    pub fn display_model(&self) -> Option<String> {
        if let Some(m) = self.model.as_deref().map(str::trim).filter(|s| !s.is_empty()) {
            return Some(m.to_owned());
        }
        let first_line = self
            .description
            .lines()
            .map(str::trim)
            .find(|line| !line.is_empty());
        if let Some(line) = first_line {
            let without_prefix = line
                .strip_prefix("Brand:")
                .or_else(|| line.strip_prefix("brand:"))
                .unwrap_or(line);
            let without_vendor = without_prefix
                .split_once(", Vendor:")
                .or_else(|| without_prefix.split_once(", vendor:"))
                .map(|(head, _)| head)
                .unwrap_or(without_prefix);
            let collapsed = without_vendor
                .split_whitespace()
                .collect::<Vec<_>>()
                .join(" ");
            if !collapsed.is_empty() {
                return Some(collapsed);
            }
        }
        let cpu = self.cpu.split_whitespace().collect::<Vec<_>>().join(" ");
        (!cpu.is_empty()).then_some(cpu)
    }
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct EnvironmentMetadata {
    pub session_id: i64,
    pub os_name: String,
    pub os_arch: String,
    pub cpu_cores: i32,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub cpu_model: Option<String>,
    pub java_version: String,
    /// None 表示旧录制没有该字段，空列表表示没有符合采集规则的参数。
    #[serde(default)]
    pub jvm_options: Option<Vec<String>>,
    pub gl_vendor: String,
    pub gl_renderer: String,
    pub gl_version: String,
    pub flare_tier: String,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub driver_profile: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub shared_context_lock_active: Option<bool>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub process_affinity_mask: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub affinity_cores: Option<i32>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub process_priority: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub eco_qos: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub main_thread_priority: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub render_thread_priority: Option<String>,
    pub width_px: i32,
    pub height_px: i32,
    pub ui_scale: f32,
    pub vsync: bool,
    pub max_fps: i32,
    pub sso_flags_digest: String,
    pub mod_count: i32,
    pub mod_list_sha256: String,
    pub mods_summary: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct ModCodeSourceRecord {
    pub mod_id: String,
    pub mod_name: String,
    pub mod_version: String,
    pub jar_name: String,
    pub package_prefixes: Vec<String>,
}

#[derive(Debug, Clone)]
pub struct PhaseRecord {
    pub time_ns: i64,
    pub phase_id: i64,
    pub parent_phase_id: i64,
    pub kind: String,
    pub boundary: String,
}

#[derive(Debug, Clone)]
pub struct FrameRecord {
    pub start_ns: i64,
    pub end_ns: i64,
    pub thread_id: ThreadId,
    pub frame_id: i64,
    pub phase_id: i64,
    pub sim_delta_ns: i64,
    pub paused: bool,
    pub time_scale: f32,
    pub status: String,
}

#[derive(Debug, Clone)]
pub struct SubmissionRecord {
    pub time_ns: i64,
    pub queue_id: i32,
    pub submission_id: i64,
    pub frame_id: i64,
    pub kind: String,
    pub tracked: bool,
    pub depth: i32,
    pub status: String,
}

#[derive(Debug, Clone)]
pub struct FlareStatsRecord {
    pub time_ns: i64,
    pub submission_id: i64,
    pub draws: i32,
    pub batches: i32,
    pub breaks_by_reason: String,
    pub uploaded_bytes: i64,
    pub wraps: i32,
    pub fences_created: i32,
    pub fence_wait_ns: i64,
    pub state_changes: i32,
    pub blocking_calls: i32,
    pub top_blocking_site: String,
    pub top_blocking_pname: String,
}

#[derive(Debug, Clone)]
pub struct FlareReplayTimingRecord {
    pub start_ns: i64,
    pub end_ns: i64,
    pub submission_id: i64,
    pub slice_index: i32,
    pub queue_delay_ns: i64,
    pub lock_wait_ns: i64,
    pub tail_overhead_ns: i64,
}

#[derive(Debug, Clone)]
pub struct FlarePresentTimingRecord {
    pub start_ns: i64,
    pub end_ns: i64,
    pub submission_id: i64,
    pub swap_buffers_ns: i64,
    pub pump_events_ns: i64,
}

#[derive(Debug, Clone)]
pub struct SharedContextEventRecord {
    pub start_ns: i64,
    pub end_ns: i64,
    pub thread_id: ThreadId,
    pub java_thread_id: i64,
    pub thread_name: String,
    pub action: String,
    pub shared_lock_active: bool,
    pub outcome: String,
}

#[derive(Debug, Clone)]
pub struct AuxGlSyncEventRecord {
    pub start_ns: i64,
    pub end_ns: i64,
    pub thread_id: ThreadId,
    pub java_thread_id: i64,
    pub thread_name: String,
    pub operation: String,
    pub duration_ns: i64,
    pub lock_wait_ns: i64,
    pub outcome: String,
}

#[derive(Debug, Clone)]
pub struct WaitTotalRecord {
    pub time_ns: i64,
    pub owner_kind: String,
    pub owner_id: i64,
    pub thread_key: i64,
    pub reason: String,
    pub exclusive_ns: i64,
    pub count: i32,
}

#[derive(Debug, Clone)]
pub struct SceneStatsRecord {
    pub time_ns: i64,
    pub frame_id: i64,
    pub ships: i32,
    pub fighters: i32,
    pub projectiles: i32,
    pub missiles: i32,
    pub particles: i32,
}

#[derive(Debug, Clone)]
pub struct MemoryStatsRecord {
    pub time_ns: i64,
    pub frame_id: i64,
    pub direct_used_bytes: i64,
    pub direct_count: i64,
    pub ring_allocated_bytes: i64,
    pub ring_peak_bytes: i64,
    pub tex_resident_bytes: i64,
}

#[derive(Debug, Clone)]
pub struct TexturePrepStatsRecord {
    pub time_ns: i64,
    pub phase_id: i64,
    pub trigger: String,
    pub budget_bytes: i64,
    pub peak_ready_bytes: i64,
    pub current_ready_bytes: i64,
    pub prepared_deferred: i32,
    pub prepared_ready: i32,
    pub prepared_ready_bytes: i64,
    pub dropped_before_decode: i32,
    pub dropped_before_decode_bytes: i64,
    pub dropped_after_decode: i32,
    pub dropped_after_decode_bytes: i64,
    pub consumed_ready_hit: i32,
    pub consumed_ready_bytes: i64,
    pub consumed_deferred: i32,
    pub consumed_redecode_eager: i32,
    pub consumed_redecode_compressed: i32,
    pub foreground_claimed: i32,
    pub unconsumed_cleared: i32,
    pub unconsumed_cleared_bytes: i64,
    pub top_dropped_prefixes: String,
    pub top_redecoded_prefixes: String,
    pub top_unconsumed_prefixes: String,
}

#[derive(Debug, Clone)]
pub struct StrideBatchSummaryRecord {
    pub time_ns: i64,
    pub thread_id: ThreadId,
    pub scheduler_id: i32,
    pub frame_id: i64,
    pub tag: StringId,
    pub batch_count: i32,
    pub total_tasks: i64,
    pub total_duration_ns: i64,
    pub max_duration_ns: i64,
    pub small_batch_count: i32,
}

#[derive(Debug, Clone)]
pub struct CpuLoadRecord {
    pub time_ns: i64,
    pub jvm_user: f32,
    pub jvm_system: f32,
    pub machine_total: f32,
}

#[derive(Debug, Clone)]
pub struct ThreadCpuLoadRecord {
    pub time_ns: i64,
    pub thread_id: ThreadId,
    pub user: f32,
    pub system: f32,
}

#[derive(Debug, Clone)]
pub struct PhysicalMemoryRecord {
    pub time_ns: i64,
    pub total_bytes: i64,
    pub used_bytes: i64,
}

#[derive(Debug, Clone)]
pub struct ProcessRssRecord {
    pub time_ns: i64,
    pub size_bytes: i64,
    pub peak_bytes: i64,
}

#[derive(Debug, Clone)]
pub struct MemoryPoolRecord {
    pub time_ns: i64,
    pub name: StringId,
    pub heap: bool,
    pub used_bytes: i64,
    pub committed_bytes: i64,
    pub max_bytes: i64,
    pub after_gc_used_bytes: i64,
}

#[derive(Debug, Clone)]
pub struct HeapUsageRecord {
    pub after_gc_id: Option<u32>,
    pub time_ns: i64,
    pub used_bytes: i64,
    pub committed_bytes: i64,
    pub max_bytes: i64,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct ActiveSettingRecord {
    pub event_name: String,
    pub setting_name: String,
    pub value: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct ChunkMeta {
    pub index: u32,
    pub byte_offset: u64,
    pub byte_len: u64,
    pub start_epoch_nanos: i64,
    pub duration_nanos: i64,
    pub start_ticks: i64,
    pub ticks_per_second: i64,
    pub complete: bool,
}

#[derive(Debug, Default, Clone, Serialize, Deserialize)]
pub struct QualitySignals {
    pub data_loss_events: u64,
    pub data_loss_bytes: u64,
    pub truncated_stacks: u64,
    pub stackless_samples: u64,
    pub negative_duration_events: u64,
    pub incomplete_chunks: u32,
    pub trailing_bytes: u64,
}

#[derive(Debug, Clone)]
pub struct Recording {
    pub source_label: String,
    pub file_bytes: u64,
    pub origin_epoch_nanos: i64,
    pub min_time_ns: i64,
    pub max_time_ns: i64,
    pub chunks: Vec<ChunkMeta>,
    pub event_type_counts: BTreeMap<String, u64>,
    pub active_settings: Vec<ActiveSettingRecord>,
    pub session: Option<SessionMetadata>,
    pub environment: Option<EnvironmentMetadata>,
    pub cpu_info: Option<CpuInfoMetadata>,
    pub heap_max_bytes: Option<i64>,
    pub mod_sources: Vec<ModCodeSourceRecord>,
    pub mod_index: crate::mod_index::ModIndex,
    pub strings: StringPool,
    pub threads: Vec<ThreadRecord>,
    pub methods: Vec<MethodRecord>,
    pub stacks: StackTree,
    pub sources: Vec<SampleSource>,
    pub sampling: Vec<SamplingConfig>,
    pub samples: Vec<SampleRecord>,
    pub spans: Vec<SpanRecord>,
    pub phases: Vec<PhaseRecord>,
    pub frames: Vec<FrameRecord>,
    pub submissions: Vec<SubmissionRecord>,
    pub flare_stats: Vec<FlareStatsRecord>,
    pub replay_timings: Vec<FlareReplayTimingRecord>,
    pub present_timings: Vec<FlarePresentTimingRecord>,
    pub shared_context_events: Vec<SharedContextEventRecord>,
    pub aux_gl_sync_events: Vec<AuxGlSyncEventRecord>,
    pub wait_totals: Vec<WaitTotalRecord>,
    pub stride_summaries: Vec<StrideBatchSummaryRecord>,
    pub scene_stats: Vec<SceneStatsRecord>,
    pub memory_stats: Vec<MemoryStatsRecord>,
    pub texture_prep_stats: Vec<TexturePrepStatsRecord>,
    pub cpu_loads: Vec<CpuLoadRecord>,
    pub thread_cpu_loads: Vec<ThreadCpuLoadRecord>,
    pub physical_memories: Vec<PhysicalMemoryRecord>,
    pub process_rss: Vec<ProcessRssRecord>,
    pub memory_pools: Vec<MemoryPoolRecord>,
    pub heap_usages: Vec<HeapUsageRecord>,
    pub gc_heap_summaries: Vec<HeapUsageRecord>,
    pub idle_native_threads: HashSet<ThreadId>,
    pub quality: QualitySignals,
}

impl Recording {
    pub fn duration_ns(&self) -> i64 {
        if self.max_time_ns > self.min_time_ns {
            self.max_time_ns - self.min_time_ns
        } else {
            0
        }
    }

    /// 追踪 API 需要实际加载的二进制类名与 JVM 描述符，不能使用重映射后的展示名。
    pub fn trace_target(&self, id: MethodId) -> Option<String> {
        let (owner, name, desc) = self.method_parts(id)?;
        if owner.is_empty()
            || owner.starts_with('/')
            || owner.ends_with('/')
            || owner.contains("//")
            || owner.contains([';', '[', ')', '('])
            || name.is_empty()
            || name.contains(['.', '/', ';', '[', '(', ')', '<', '>'])
            || !desc.starts_with('(')
            || !desc.contains(')')
            || desc.contains('.')
            || self.methods[id as usize].frame_type.is_some()
            || [owner, name, desc].iter().any(|s| {
                s.chars()
                    .any(|c| c.is_whitespace() || c.is_control() || ",:*?=%".contains(c))
            })
        {
            return None;
        }
        Some(format!("{}.{name}{desc}", owner.replace('/', ".")))
    }

    pub fn method_raw_symbol(&self, method_id: MethodId) -> String {
        let Some((owner, name, desc)) = self.method_parts(method_id) else {
            return "<unknown>".to_owned();
        };
        if owner.is_empty() && !name.is_empty() {
            return name.to_owned();
        }
        format!("{}.{name}{desc}", owner.replace('/', "."))
    }

    pub fn method_parts(&self, method_id: MethodId) -> Option<(&str, &str, &str)> {
        let m = self.methods.get(method_id as usize)?;
        Some((
            self.strings.get(m.owner),
            self.strings.get(m.name),
            self.strings.get(m.descriptor),
        ))
    }

    pub fn thread(&self, id: ThreadId) -> Option<&ThreadRecord> {
        self.threads.get(id as usize)
    }

    pub fn find_thread_by_java_id(&self, java_tid: i64) -> Option<ThreadId> {
        self.threads
            .iter()
            .find(|t| t.java_thread_id == java_tid)
            .map(|t| t.id)
    }
}

/// 流式构建不可变 `Recording` 的内部构建器。
pub struct RecordingBuilder {
    pub source_label: String,
    pub file_bytes: u64,
    pub origin_epoch_nanos: Option<i64>,
    pub min_time_ns: i64,
    pub max_time_ns: i64,
    pub chunks: Vec<ChunkMeta>,
    pub event_type_counts: BTreeMap<String, u64>,
    pub active_settings: Vec<ActiveSettingRecord>,
    pub session: Option<SessionMetadata>,
    pub environment: Option<EnvironmentMetadata>,
    pub cpu_info: Option<CpuInfoMetadata>,
    pub heap_max_bytes: Option<i64>,
    mod_source_seen: HashMap<String, usize>,
    pub mod_sources: Vec<ModCodeSourceRecord>,
    pub strings: StringPool,
    pub threads: Vec<ThreadRecord>,
    thread_by_java_id: HashMap<i64, ThreadId>,
    thread_by_os_id: HashMap<i64, ThreadId>,
    thread_pool_claims: HashMap<i64, (String, String)>,
    pub methods: Vec<MethodRecord>,
    method_index: HashMap<MethodKey, MethodId>,
    pub stacks: StackTree,
    pub sampling: Vec<SamplingConfig>,
    pub samples: Vec<SampleRecord>,
    pub spans: Vec<SpanRecord>,
    pub phases: Vec<PhaseRecord>,
    pub frames: Vec<FrameRecord>,
    pub submissions: Vec<SubmissionRecord>,
    pub flare_stats: Vec<FlareStatsRecord>,
    pub replay_timings: Vec<FlareReplayTimingRecord>,
    pub present_timings: Vec<FlarePresentTimingRecord>,
    pub shared_context_events: Vec<SharedContextEventRecord>,
    pub aux_gl_sync_events: Vec<AuxGlSyncEventRecord>,
    pub wait_totals: Vec<WaitTotalRecord>,
    pub stride_summaries: Vec<StrideBatchSummaryRecord>,
    pub scene_stats: Vec<SceneStatsRecord>,
    pub memory_stats: Vec<MemoryStatsRecord>,
    pub texture_prep_stats: Vec<TexturePrepStatsRecord>,
    pub cpu_loads: Vec<CpuLoadRecord>,
    pub thread_cpu_loads: Vec<ThreadCpuLoadRecord>,
    pub physical_memories: Vec<PhysicalMemoryRecord>,
    pub process_rss: Vec<ProcessRssRecord>,
    pub memory_pools: Vec<MemoryPoolRecord>,
    pub heap_usages: Vec<HeapUsageRecord>,
    pub gc_heap_summaries: Vec<HeapUsageRecord>,
    pub quality: QualitySignals,
}

impl RecordingBuilder {
    pub fn new(source_label: impl Into<String>, file_bytes: u64) -> Self {
        let mut strings = StringPool::new();
        let unknown_owner = strings.intern("<unknown>");
        let unknown_name = strings.intern("<unknown>");
        let unknown_desc = strings.intern("");
        let unknown_loader = strings.intern("");
        let mut method_index = HashMap::new();
        let key0 = MethodKey {
            loader_domain: unknown_loader,
            owner: unknown_owner,
            name: unknown_name,
            descriptor: unknown_desc,
        };
        method_index.insert(key0, 0);
        let methods = vec![MethodRecord {
            frame_type: None,
            id: 0,
            loader_domain: unknown_loader,
            owner: unknown_owner,
            name: unknown_name,
            descriptor: unknown_desc,
        }];
        // 下标 0 保留为未知线程
        let threads = vec![ThreadRecord {
            id: 0,
            java_thread_id: -1,
            os_thread_id: -1,
            name: "<unknown>".to_owned(),
            name_history: Vec::new(),
            role: ThreadRole::Other,
            role_basis: "default",
            pool_name: None,
            pool_basis: "none",
            start_ns: None,
            end_ns: None,
            first_seen_ns: None,
            last_seen_ns: None,
        }];
        Self {
            source_label: source_label.into(),
            file_bytes,
            origin_epoch_nanos: None,
            min_time_ns: i64::MAX,
            max_time_ns: i64::MIN,
            chunks: Vec::new(),
            event_type_counts: BTreeMap::new(),
            active_settings: Vec::new(),
            session: None,
            environment: None,
            cpu_info: None,
            heap_max_bytes: None,
            mod_source_seen: HashMap::new(),
            mod_sources: Vec::new(),
            strings,
            threads,
            thread_by_java_id: HashMap::new(),
            thread_by_os_id: HashMap::new(),
            thread_pool_claims: HashMap::new(),
            methods,
            method_index,
            stacks: StackTree::new(),
            sampling: Vec::new(),
            samples: Vec::new(),
            spans: Vec::new(),
            phases: Vec::new(),
            frames: Vec::new(),
            submissions: Vec::new(),
            flare_stats: Vec::new(),
            replay_timings: Vec::new(),
            present_timings: Vec::new(),
            shared_context_events: Vec::new(),
            aux_gl_sync_events: Vec::new(),
            wait_totals: Vec::new(),
            stride_summaries: Vec::new(),
            scene_stats: Vec::new(),
            memory_stats: Vec::new(),
            texture_prep_stats: Vec::new(),
            cpu_loads: Vec::new(),
            thread_cpu_loads: Vec::new(),
            physical_memories: Vec::new(),
            process_rss: Vec::new(),
            memory_pools: Vec::new(),
            heap_usages: Vec::new(),
            gc_heap_summaries: Vec::new(),
            quality: QualitySignals::default(),
        }
    }

    pub fn observe_time(&mut self, time_ns: i64) {
        if time_ns < self.min_time_ns {
            self.min_time_ns = time_ns;
        }
        if time_ns > self.max_time_ns {
            self.max_time_ns = time_ns;
        }
    }

    pub fn intern_thread(&mut self, java_tid: i64, os_tid: i64, name: &str) -> ThreadId {
        if java_tid > 0 {
            if let Some(&id) = self.thread_by_java_id.get(&java_tid) {
                self.update_thread_name(id, name);
                return id;
            }
        } else if os_tid > 0 {
            if let Some(&id) = self.thread_by_os_id.get(&os_tid) {
                self.update_thread_name(id, name);
                return id;
            }
        } else if name.is_empty() {
            return 0;
        }

        let id = self.threads.len() as ThreadId;
        let (role, role_basis) = classify_thread_role(name, java_tid);
        self.threads.push(ThreadRecord {
            id,
            java_thread_id: java_tid,
            os_thread_id: os_tid,
            name: name.to_owned(),
            name_history: if name.is_empty() {
                Vec::new()
            } else {
                vec![name.to_owned()]
            },
            role,
            role_basis,
            pool_name: None,
            pool_basis: "none",
            start_ns: None,
            end_ns: None,
            first_seen_ns: None,
            last_seen_ns: None,
        });
        if java_tid > 0 {
            self.thread_by_java_id.insert(java_tid, id);
        }
        if os_tid > 0 {
            self.thread_by_os_id.insert(os_tid, id);
        }
        id
    }

    fn update_thread_name(&mut self, id: ThreadId, name: &str) {
        if name.is_empty() {
            return;
        }
        if let Some(t) = self.threads.get_mut(id as usize) {
            if t.name.is_empty() {
                t.name = name.to_owned();
                let (role, basis) = classify_thread_role(name, t.java_thread_id);
                t.role = role;
                t.role_basis = basis;
            } else if t.name != name && !t.name_history.iter().any(|n| n == name) {
                t.name_history.push(name.to_owned());
            }
        }
    }

    pub fn record_thread_pool(&mut self, java_tid: i64, thread_name: &str, pool_name: &str, role: &str) {
        if java_tid <= 0 || pool_name.is_empty() {
            return;
        }
        self.intern_thread(java_tid, -1, thread_name);
        self.thread_pool_claims
            .insert(java_tid, (pool_name.to_owned(), role.to_owned()));
    }

    pub fn observe_thread_time(&mut self, id: ThreadId, time_ns: i64) {
        if let Some(t) = self.threads.get_mut(id as usize) {
            t.first_seen_ns = Some(match t.first_seen_ns {
                Some(v) => v.min(time_ns),
                None => time_ns,
            });
            t.last_seen_ns = Some(match t.last_seen_ns {
                Some(v) => v.max(time_ns),
                None => time_ns,
            });
        }
    }

    pub fn intern_method(
        &mut self,
        loader_domain: &str,
        owner: &str,
        name: &str,
        descriptor: &str,
    ) -> MethodId {
        let key = MethodKey {
            loader_domain: self.strings.intern(loader_domain),
            owner: self.strings.intern(owner),
            name: self.strings.intern(name),
            descriptor: self.strings.intern(descriptor),
        };
        if let Some(&id) = self.method_index.get(&key) {
            return id;
        }
        let id = self.methods.len() as MethodId;
        self.methods.push(MethodRecord {
            frame_type: None,
            id,
            loader_domain: key.loader_domain,
            owner: key.owner,
            name: key.name,
            descriptor: key.descriptor,
        });
        self.method_index.insert(key, id);
        id
    }

    pub fn upsert_mod_source(&mut self, rec: ModCodeSourceRecord) {
        if let Some(&idx) = self.mod_source_seen.get(&rec.mod_id) {
            self.mod_sources[idx] = rec;
        } else {
            let idx = self.mod_sources.len();
            self.mod_source_seen.insert(rec.mod_id.clone(), idx);
            self.mod_sources.push(rec);
        }
    }

    pub fn finish(mut self) -> Recording {
        for node in &self.stacks.nodes {
            if let Some(method) = self.methods.get_mut(node.method as usize) {
                let name = self.strings.get(method.name);
                method.frame_type = match node.frame_type {
                    4 | 6
                        if self.strings.get(method.owner).is_empty()
                            && (name.ends_with(" stub") || name.starts_with("StubRoutines::")) =>
                    {
                        Some("stub")
                    }
                    4 => Some("native"),
                    6 => Some("cpp"),
                    7 => Some("kernel"),
                    _ => method.frame_type,
                };
            }
        }
        if self.sampling.is_empty() && !self.active_settings.is_empty() {
            self.sampling
                .push(SamplingConfig::from_settings(&self.active_settings));
        }
        let mut sources = SampleSource::available_for(
            &self.samples,
            &self.sampling,
            self.session.as_ref(),
        );
        // 专项采集优先展示目标信号，附带的诊断事件仍可独立查询。
        if let Some(session) = &self.session {
            let preferred = match session.profile_event.as_str() {
                "wall" => "profiler.WallClockSample",
                "live" => "profiler.LiveObject",
                "lock" => "jdk.JavaMonitorEnter",
                "nativelock" => "profiler.NativeLock",
                "trace" => "jdk.MethodTrace",
                "nativemem" => "profiler.Malloc",
                "hardware" => "hardware",
                _ => "",
            };
            sources.sort_by_key(|s| s.event_name() != preferred);
        }
        self.samples
            .sort_by_key(|s| (s.time_ns, s.chunk_index, s.byte_offset));
        self.spans
            .sort_by_key(|s| (s.start_ns, s.end_ns, s.chunk_index, s.byte_offset));
        self.frames.sort_by_key(|f| (f.start_ns, f.frame_id));
        self.submissions.sort_by_key(|s| (s.time_ns, s.submission_id));
        self.flare_stats.sort_by_key(|s| (s.time_ns, s.submission_id));
        self.replay_timings
            .sort_by_key(|r| (r.start_ns, r.submission_id, r.slice_index));
        self.present_timings
            .sort_by_key(|p| (p.start_ns, p.submission_id));
        self.shared_context_events
            .sort_by_key(|e| (e.start_ns, e.java_thread_id));
        self.aux_gl_sync_events
            .sort_by_key(|e| (e.start_ns, e.java_thread_id));
        self.wait_totals.sort_by_key(|w| (w.time_ns, w.owner_id));
        self.stride_summaries.sort_by_key(|s| (s.time_ns, s.frame_id, s.tag));
        self.phases.sort_by_key(|p| (p.time_ns, p.phase_id));
        self.scene_stats.sort_by_key(|s| (s.time_ns, s.frame_id));
        self.memory_stats.sort_by_key(|m| (m.time_ns, m.frame_id));
        self.texture_prep_stats.sort_by_key(|t| t.time_ns);
        self.cpu_loads.sort_by_key(|c| c.time_ns);
        self.thread_cpu_loads.sort_by_key(|c| (c.time_ns, c.thread_id));
        self.physical_memories.sort_by_key(|m| m.time_ns);
        self.process_rss.sort_by_key(|m| m.time_ns);
        self.memory_pools.sort_by_key(|m| m.time_ns);
        self.heap_usages.sort_by_key(|m| m.time_ns);
        self.gc_heap_summaries.sort_by_key(|m| m.time_ns);

        if let Some(cpu_info) = self.cpu_info.as_mut() {
            if cpu_info.model.is_none() {
                cpu_info.model = cpu_info.display_model();
            }
        }
        if let (Some(env), Some(cpu_info)) = (self.environment.as_mut(), self.cpu_info.as_ref()) {
            if env.cpu_model.is_none() {
                env.cpu_model = cpu_info.display_model();
            }
        }

        // 若有 sso.Frame 记录且归属真实线程（非占位线程 0），将该线程确认为主线程角色。
        if let Some(first_frame) = self.frames.iter().find(|f| f.thread_id != 0) {
            if let Some(t) = self.threads.get_mut(first_frame.thread_id as usize) {
                t.role = ThreadRole::Main;
                t.role_basis = "sso.Frame";
            }
        }

        resolve_thread_pools(
            &mut self.threads,
            &self.thread_pool_claims,
            &self.samples,
            &self.spans,
            &self.stacks,
            &self.methods,
            &self.strings,
        );

        let hw_threads = self
            .cpu_info
            .as_ref()
            .map(|c| c.hw_threads.max(c.cores))
            .filter(|&n| n > 0)
            .or_else(|| self.environment.as_ref().map(|e| e.cpu_cores).filter(|&n| n > 0))
            .unwrap_or(1);
        let idle_native_threads = detect_idle_native_threads(
            &self.threads,
            &self.samples,
            &self.thread_cpu_loads,
            &self.stacks,
            &self.methods,
            &self.strings,
            hw_threads,
        );

        let (min_ns, max_ns) = if self.min_time_ns <= self.max_time_ns {
            (self.min_time_ns, self.max_time_ns)
        } else {
            (0, 0)
        };

        Recording {
            source_label: self.source_label,
            file_bytes: self.file_bytes,
            origin_epoch_nanos: self.origin_epoch_nanos.unwrap_or(0),
            min_time_ns: min_ns,
            max_time_ns: max_ns,
            chunks: self.chunks,
            event_type_counts: self.event_type_counts,
            active_settings: self.active_settings,
            session: self.session,
            environment: self.environment,
            cpu_info: self.cpu_info,
            heap_max_bytes: self.heap_max_bytes,
            mod_sources: self.mod_sources,
            mod_index: crate::mod_index::ModIndex::default(),
            strings: self.strings,
            threads: self.threads,
            methods: self.methods,
            stacks: self.stacks,
            sources,
            sampling: self.sampling,
            samples: self.samples,
            spans: self.spans,
            phases: self.phases,
            frames: self.frames,
            submissions: self.submissions,
            flare_stats: self.flare_stats,
            replay_timings: self.replay_timings,
            present_timings: self.present_timings,
            shared_context_events: self.shared_context_events,
            aux_gl_sync_events: self.aux_gl_sync_events,
            wait_totals: self.wait_totals,
            stride_summaries: self.stride_summaries,
            scene_stats: self.scene_stats,
            memory_stats: self.memory_stats,
            texture_prep_stats: self.texture_prep_stats,
            cpu_loads: self.cpu_loads,
            thread_cpu_loads: self.thread_cpu_loads,
            physical_memories: self.physical_memories,
            process_rss: self.process_rss,
            memory_pools: self.memory_pools,
            heap_usages: self.heap_usages,
            gc_heap_summaries: self.gc_heap_summaries,
            idle_native_threads,
            quality: self.quality,
        }
    }
}

pub fn is_idle_native_event_loop_frame(owner: &str, name: &str) -> bool {
    matches!(
        (owner, name),
        ("sun/awt/windows/WToolkit", "eventLoop")
            | ("sun/lwawt/macosx/LWCToolkit", "doAWTRunLoopImpl")
            | ("sun/awt/X11/XToolkit", "waitForEvents")
            | ("sun/nio/ch/WEPoll", "wait")
            | ("sun/nio/ch/EPoll", "wait")
            | ("sun/nio/ch/KQueue", "poll")
    )
}

pub fn is_idle_native_top_frame(owner: &str, name: &str) -> bool {
    is_idle_native_event_loop_frame(owner, name)
        || matches!(
            (owner, name),
            ("sun/nio/ch/Net", "connect0" | "poll" | "accept")
                | ("sun/nio/ch/SocketDispatcher", "read0" | "readv0")
                | ("java/net/SocketInputStream", "socketRead0")
                | ("java/net/PlainSocketImpl", "socketAccept" | "socketConnect")
                | ("java/io/FileInputStream", "readBytes")
        )
}

pub fn is_idle_native_sample(rec: &Recording, sample: &SampleRecord) -> bool {
    if sample.kind != SampleKind::NativeMethodSample {
        return false;
    }
    if rec.idle_native_threads.contains(&sample.thread_id) {
        return true;
    }
    if let Some(thread) = rec.thread(sample.thread_id) {
        if matches!(
            thread.role,
            ThreadRole::Main | ThreadRole::Render | ThreadRole::SharedWorker
        ) || thread.name.starts_with("SSOptimizer-")
        {
            return false;
        }
    }
    if let Some(node) = rec.stacks.node(sample.stack_id) {
        if let Some((owner, name, _)) = rec.method_parts(node.method) {
            return is_idle_native_event_loop_frame(owner, name);
        }
    }
    false
}

fn detect_idle_native_threads(
    threads: &[ThreadRecord],
    samples: &[SampleRecord],
    thread_cpu_loads: &[ThreadCpuLoadRecord],
    stacks: &StackTree,
    methods: &[MethodRecord],
    strings: &StringPool,
    hw_threads: i32,
) -> HashSet<ThreadId> {
    let mut exec_counts: HashMap<ThreadId, (u64, u64, u64)> = HashMap::new();
    for s in samples {
        match s.kind {
            SampleKind::ExecutionSample => {
                exec_counts.entry(s.thread_id).or_default().0 += s.weight;
            }
            SampleKind::NativeMethodSample => {
                let entry = exec_counts.entry(s.thread_id).or_default();
                entry.1 += s.weight;
                if let Some(node) = stacks.node(s.stack_id) {
                    if let Some(m) = methods.get(node.method as usize) {
                        if is_idle_native_top_frame(strings.get(m.owner), strings.get(m.name)) {
                            entry.2 += s.weight;
                        }
                    }
                }
            }
            _ => {}
        }
    }

    let mut cpu_sums: HashMap<ThreadId, (f64, u64)> = HashMap::new();
    for c in thread_cpu_loads {
        if !c.user.is_finite() || !c.system.is_finite() || c.user < 0.0 || c.system < 0.0 {
            continue;
        }
        let e = cpu_sums.entry(c.thread_id).or_default();
        e.0 += (c.user + c.system) as f64;
        e.1 += 1;
    }

    // ThreadCPULoad 按整机逻辑处理器总算力归一化，阈值按单核 1% 折算，防止多核下误判活跃原生工作线程。
    let single_core_idle_threshold = 0.01 / (hw_threads.max(1) as f64);

    let mut idle = HashSet::new();
    for (tid, (java_cnt, native_cnt, idle_frame_cnt)) in exec_counts {
        let Some(thread) = threads.get(tid as usize) else {
            continue;
        };
        if matches!(
            thread.role,
            ThreadRole::Main | ThreadRole::Render | ThreadRole::SharedWorker
        ) || thread.name.starts_with("SSOptimizer-")
        {
            continue;
        }
        let total = java_cnt + native_cnt;
        if native_cnt == 0 || total == 0 {
            continue;
        }
        let mostly_native = native_cnt * 20 >= total * 19;
        if !mostly_native {
            continue;
        }
        let all_idle_frames = idle_frame_cnt * 20 >= native_cnt * 19;
        let near_zero_cpu = cpu_sums
            .get(&tid)
            .is_some_and(|&(sum, n)| n >= 2 && (sum / n as f64) < single_core_idle_threshold);
        if all_idle_frames || near_zero_cpu {
            idle.insert(tid);
        }
    }
    idle
}

fn classify_thread_role(name: &str, java_tid: i64) -> (ThreadRole, &'static str) {
    if name == "SSOptimizer-Render" {
        return (ThreadRole::Render, "thread_name");
    }
    if name.starts_with("SSOptimizer-Shared-Worker") || name.starts_with("Stride-") {
        return (ThreadRole::SharedWorker, "thread_name");
    }
    if name == "main" || name == "Thread-3" || java_tid == 1 {
        return (ThreadRole::Main, "thread_name_heuristic");
    }
    if name.starts_with("GC ")
        || name.starts_with("G1 ")
        || name.starts_with("ZGC")
        || name.starts_with("ZWorker")
        || name.starts_with("C1 CompilerThread")
        || name.starts_with("C2 CompilerThread")
        || name.starts_with("JFR ")
        || name == "VM Thread"
        || name == "Finalizer"
        || name == "Reference Handler"
    {
        return (ThreadRole::Jvm, "thread_name");
    }
    (ThreadRole::Other, "default")
}

fn resolve_thread_pools(
    threads: &mut [ThreadRecord],
    claims: &HashMap<i64, (String, String)>,
    samples: &[SampleRecord],
    spans: &[SpanRecord],
    stacks: &StackTree,
    methods: &[MethodRecord],
    strings: &StringPool,
) {
    // 第一优先级：JFR 中的 sso.ThreadPool 显式声明。
    for thread in threads.iter_mut() {
        if thread.id == 0 || matches!(thread.role, ThreadRole::Main | ThreadRole::Render) {
            continue;
        }
        if let Some((pool, role)) = claims.get(&thread.java_thread_id) {
            thread.pool_name = Some(pool.clone());
            thread.pool_basis = "sso.ThreadPool";
            if role == "shared_worker" && thread.role == ThreadRole::Other {
                thread.role = ThreadRole::SharedWorker;
                thread.role_basis = "sso.ThreadPool";
            }
        }
    }

    // 扫描调用栈根部帧，识别通过 ThreadPoolExecutor / ForkJoinPool / Stride 运行的工作线程。
    let worker_stacks = compute_worker_entry_stacks(stacks, methods, strings);
    let mut worker_entry_threads: HashSet<ThreadId> = HashSet::new();
    for s in samples {
        if s.thread_id != 0
            && worker_stacks.get(s.stack_id as usize).copied().unwrap_or(false)
        {
            worker_entry_threads.insert(s.thread_id);
        }
    }
    for sp in spans {
        if sp.thread_id != 0
            && worker_stacks.get(sp.stack_id as usize).copied().unwrap_or(false)
        {
            worker_entry_threads.insert(sp.thread_id);
        }
    }

    // 第二优先级：JVM 内部池、标准池命名，以及带 worker 入口栈帧的任意编号池。
    let mut generic_groups: HashMap<(ThreadRole, String), (Vec<usize>, bool)> = HashMap::new();
    for (idx, thread) in threads.iter_mut().enumerate() {
        if thread.id == 0
            || thread.pool_name.is_some()
            || matches!(thread.role, ThreadRole::Main | ThreadRole::Render)
        {
            continue;
        }
        if let Some(stem) = jvm_internal_pool_stem(&thread.name) {
            thread.pool_name = Some(stem.to_owned());
            thread.pool_basis = "jvm_internal";
            continue;
        }
        if let Some(stem) = standard_pool_stem(&thread.name) {
            thread.pool_name = Some(stem.to_owned());
            thread.pool_basis = "thread_name_pattern";
            continue;
        }
        if let Some(stem) = generic_numbered_pool_stem(&thread.name) {
            let entry = generic_groups
                .entry((thread.role, stem.to_owned()))
                .or_insert_with(|| (Vec::new(), false));
            entry.0.push(idx);
            if worker_entry_threads.contains(&thread.id) {
                entry.1 = true;
            }
        }
    }

    for ((_, stem), (indices, has_worker_entry)) in generic_groups {
        if !has_worker_entry {
            continue;
        }
        for idx in indices {
            threads[idx].pool_name = Some(stem.clone());
            threads[idx].pool_basis = "stack_worker_entry";
        }
    }
}

fn compute_worker_entry_stacks(
    stacks: &StackTree,
    methods: &[MethodRecord],
    strings: &StringPool,
) -> Vec<bool> {
    let n = stacks.len() + 1;
    let mut depth = vec![0u16; n];
    let mut has_worker = vec![false; n];
    for id in 1..n {
        let Some(node) = stacks.node(id as StackId) else {
            continue;
        };
        let parent = node.parent as usize;
        let (parent_depth, parent_worker) = if parent > 0 && parent < id {
            (depth[parent], has_worker[parent])
        } else {
            (0, false)
        };
        let d = parent_depth.saturating_add(1);
        depth[id] = d;
        has_worker[id] = parent_worker
            || (d <= 12
                && methods.get(node.method as usize).is_some_and(|m| {
                    is_pool_worker_entry_frame(strings.get(m.owner), strings.get(m.name))
                }));
    }
    has_worker
}

fn is_pool_worker_entry_frame(owner: &str, name: &str) -> bool {
    matches!(
        (owner, name),
        ("java/util/concurrent/ThreadPoolExecutor$Worker", "run")
            | ("java/util/concurrent/ThreadPoolExecutor", "runWorker")
            | ("java/util/concurrent/ForkJoinWorkerThread", "run")
            | ("java/util/concurrent/ForkJoinPool", "runWorker")
    ) || owner.starts_with("github/kasuminova/stride/StrideSchedulerImpl")
}

fn is_ascii_digits(s: &str) -> bool {
    !s.is_empty() && s.bytes().all(|b| b.is_ascii_digit())
}

fn jvm_internal_pool_stem(name: &str) -> Option<&str> {
    for prefix in ["C1 CompilerThread", "C2 CompilerThread"] {
        if let Some(rest) = name.strip_prefix(prefix) {
            if is_ascii_digits(rest) {
                return Some(prefix);
            }
        }
    }
    let (stem, index) = name.rsplit_once('#')?;
    if !is_ascii_digits(index) {
        return None;
    }
    match stem {
        "ZWorkerYoung" | "ZWorkerOld" | "GC Thread" | "G1 Conc" | "G1 Refine" => Some(stem),
        _ => None,
    }
}

fn standard_pool_stem(name: &str) -> Option<&str> {
    let (stem, index) = name.rsplit_once('-')?;
    if !is_ascii_digits(index) {
        return None;
    }
    match stem {
        _ if stem.ends_with("-Worker") => Some(stem),
        "Stride"
        | "SSOptimizer-ImagePreload"
        | "SSOptimizer-SoundLoad"
        | "SSOptimizer-TexCompress" => Some(stem),
        _ => {
            if let Some(pool) = stem.strip_suffix("-thread") {
                return pool
                    .strip_prefix("pool-")
                    .is_some_and(is_ascii_digits)
                    .then_some(pool);
            }
            let pool = stem.strip_suffix("-worker")?;
            (pool == "ForkJoinPool.commonPool"
                || pool.strip_prefix("ForkJoinPool-").is_some_and(is_ascii_digits))
            .then_some(pool)
        }
    }
}

fn generic_numbered_pool_stem(name: &str) -> Option<&str> {
    let (stem, index) = name.rsplit_once('-').or_else(|| name.rsplit_once('#'))?;
    if !is_ascii_digits(index) || stem.is_empty() || stem == "Thread" {
        return None;
    }
    Some(stem)
}
