use crate::error::{DecodeError, map_jfr_error};
use jfr::chunk::{Chunk, ChunkHeader, HEADER_SIZE};
use jfr::value::Value;
use jfr::JfrFile;
use sso_profile_core::mod_index::ModClasses;
use sso_profile_core::model::{
    ActiveSettingRecord, AuxGlSyncEventRecord, ChunkMeta, CpuInfoMetadata, CpuLoadRecord,
    EnvironmentMetadata, FlarePresentTimingRecord, FlareReplayTimingRecord, FlareStatsRecord,
    FrameRecord, HeapUsageRecord, MemoryPoolRecord, MemoryStatsRecord, MethodId,
    ModCodeSourceRecord, NO_STACK, PhaseRecord, PhysicalMemoryRecord, ProcessRssRecord, Recording,
    RecordingBuilder, SampleKind, SampleRecord, SamplingConfig, SceneStatsRecord, SessionMetadata,
    SharedContextEventRecord, SpanKind, SpanRecord, StackId, StrideBatchSummaryRecord,
    SubmissionRecord, TexturePrepStatsRecord, ThreadCpuLoadRecord, ThreadId, WaitTotalRecord,
};
use std::collections::HashMap;
use std::io::{Read, Seek, SeekFrom};

/// 解码预算控制，保护 WASM 与原生进程不被畸形大文件耗尽内存。
#[derive(Debug, Clone, Copy)]
pub struct DecodeBudget {
    pub max_chunk_bytes: u64,
    pub max_total_events: u64,
    pub max_total_samples: u64,
    pub max_stack_nodes: usize,
}

impl Default for DecodeBudget {
    fn default() -> Self {
        Self {
            max_chunk_bytes: 256 * 1024 * 1024,
            max_total_events: 20_000_000,
            max_total_samples: 10_000_000,
            max_stack_nodes: 2_000_000,
        }
    }
}

/// 按 128 位整数把 Chunk 内 tick 换算为相对录制起点的纳秒偏移，结果饱和夹紧至 `i64` 范围。
pub fn ticks_to_rel_ns(
    ticks: i64,
    start_ticks: i64,
    chunk_start_epoch_ns: i64,
    ticks_per_second: i64,
    origin_epoch_ns: i64,
) -> i64 {
    if ticks_per_second <= 0 {
        return chunk_start_epoch_ns.saturating_sub(origin_epoch_ns);
    }
    let delta_ticks = (ticks as i128) - (start_ticks as i128);
    let delta_ns = (delta_ticks * 1_000_000_000i128) / (ticks_per_second as i128);
    let rel = (chunk_start_epoch_ns as i128) + delta_ns - (origin_epoch_ns as i128);
    rel.clamp(i64::MIN as i128, i64::MAX as i128) as i64
}

/// 流式消费单个或多个 Chunk 的状态机；浏览器 Worker 可逐片传入 `File.slice` 字节。
pub struct StreamingJfrDecoder {
    builder: RecordingBuilder,
    budget: DecodeBudget,
    total_events: u64,
    chunks_processed: u32,
    mod_classes: HashMap<String, ModClasses>,
    native_addresses: Vec<(usize, i64)>,
}

impl StreamingJfrDecoder {
    pub fn new(source_label: impl Into<String>, total_file_bytes: u64, budget: DecodeBudget) -> Self {
        Self {
            builder: RecordingBuilder::new(source_label, total_file_bytes),
            budget,
            total_events: 0,
            chunks_processed: 0,
            mod_classes: HashMap::new(),
            native_addresses: Vec::new(),
        }
    }

    pub fn feed_chunk(
        &mut self,
        chunk_bytes: Vec<u8>,
        file_offset: u64,
    ) -> Result<ChunkMeta, DecodeError> {
        let byte_len = chunk_bytes.len() as u64;
        if byte_len > self.budget.max_chunk_bytes {
            return Err(DecodeError::ResourceLimit {
                stage: "chunk_alloc",
                detail: format!("chunk size {byte_len} exceeds limit {}", self.budget.max_chunk_bytes),
                processed_chunks: self.chunks_processed,
            });
        }
        let jf = JfrFile::from_bytes(chunk_bytes).map_err(|e| map_jfr_error(e, file_offset))?;
        let Some(info) = jf.chunks().first() else {
            return Err(DecodeError::Corrupt {
                detail: "no chunk header found in slice".to_owned(),
                offset: file_offset,
            });
        };
        let chunk_index = self.chunks_processed;
        let hdr = &info.header;
        let meta = ChunkMeta {
            index: chunk_index,
            byte_offset: file_offset,
            byte_len,
            start_epoch_nanos: hdr.start_nanos,
            duration_nanos: hdr.duration_nanos,
            start_ticks: hdr.start_ticks,
            ticks_per_second: hdr.ticks_per_second,
            complete: info.complete,
        };
        if !info.complete {
            self.builder.quality.incomplete_chunks += 1;
        }
        let origin_ns = *self.builder.origin_epoch_nanos.get_or_insert(hdr.start_nanos);

        let chunk = jf.chunk(0).map_err(|e| map_jfr_error(e, file_offset))?;
        chunk
            .index_constant_pools()
            .map_err(|e| map_jfr_error(e, file_offset))?;

        let cp_maps = self.preindex_constant_pools(&chunk)?;
        let first = self.builder.samples.len();
        let settings = self.builder.active_settings.len();
        self.decode_chunk_events(&chunk, &meta, origin_ns, &cp_maps, file_offset)?;

        // AP 的设置可出现在数据之后，不能将同步录制里其他 Chunk 的设置套到本块。
        let mut config = SamplingConfig::from_settings(&self.builder.active_settings[settings..]);
        for sample in &mut self.builder.samples[first..] {
            if let (SampleKind::ExecutionSample, Some(kind)) = (sample.kind, config.execution) {
                sample.kind = kind;
            }
            config.has_cpu |= sample.kind == SampleKind::Cpu;
            config.has_wall |= sample.kind == SampleKind::Wall;
        }
        self.builder.sampling.push(config);

        self.builder.chunks.push(meta.clone());
        self.chunks_processed += 1;
        Ok(meta)
    }

    pub fn add_trailing_bytes(&mut self, bytes: u64) {
        self.builder.quality.trailing_bytes = self.builder.quality.trailing_bytes.saturating_add(bytes);
    }

    pub fn finish(mut self) -> Result<Recording, DecodeError> {
        // 不同线程的事件缓冲按块写出，释放与分配必须按时间配对。
        pair_native_allocations(&mut self.builder.samples, self.native_addresses);
        if self.builder.file_bytes == 0 {
            self.builder.file_bytes = self
                .builder
                .chunks
                .iter()
                .map(|chunk| chunk.byte_len)
                .sum::<u64>()
                + self.builder.quality.trailing_bytes;
        }
        let mut recording = self.builder.finish();
        // 方法与类归属可能分处不同 Chunk，完整读取后再按原始类名关联。
        if !self.mod_classes.is_empty() {
            recording
                .index_recorded_classes(self.mod_classes.into_values().collect())
                .map_err(|detail| DecodeError::Corrupt {
                    detail: format!("sso.ModClass: {detail}"),
                    offset: recording.file_bytes,
                })?;
        }
        Ok(recording)
    }

    fn preindex_constant_pools(&mut self, chunk: &Chunk<'_>) -> Result<ChunkCpMaps, DecodeError> {
        let mut threads: HashMap<u64, ThreadId> = HashMap::new();
        if let Ok(entries) = chunk.pool_entries("java.lang.Thread") {
            for (cp_id, val) in entries {
                if let Some(obj) = val.as_obj() {
                    let java_tid = obj
                        .get("javaThreadId")
                        .ok()
                        .and_then(|v| v.as_i64())
                        .unwrap_or(-1);
                    let os_tid = obj
                        .get("osThreadId")
                        .ok()
                        .and_then(|v| v.as_i64())
                        .unwrap_or(-1);
                    let name = obj
                        .get("javaName")
                        .ok()
                        .and_then(|v| v.as_str().map(str::to_owned))
                        .or_else(|| {
                            obj.get("osName")
                                .ok()
                                .and_then(|v| v.as_str().map(str::to_owned))
                        })
                        .unwrap_or_default();
                    let tid = self.builder.intern_thread(java_tid, os_tid, &name);
                    threads.insert(cp_id, tid);
                }
            }
        }

        let mut methods: HashMap<u64, MethodId> = HashMap::new();
        if let Ok(entries) = chunk.pool_entries("jdk.types.Method") {
            for (cp_id, val) in entries {
                if let Some(obj) = val.as_obj() {
                    let loader_domain = obj
                        .path("type.classLoader.type.name.string")
                        .ok()
                        .and_then(|v| v.as_str().map(str::to_owned))
                        .unwrap_or_default();
                    let owner = obj
                        .path("type.name.string")
                        .ok()
                        .and_then(|v| v.as_str().map(str::to_owned))
                        .unwrap_or_default();
                    let name = obj
                        .path("name.string")
                        .ok()
                        .and_then(|v| v.as_str().map(str::to_owned))
                        .unwrap_or_default();
                    let desc = obj
                        .path("descriptor.string")
                        .ok()
                        .and_then(|v| v.as_str().map(str::to_owned))
                        .unwrap_or_default();
                    let mid = self
                        .builder
                        .intern_method(&loader_domain, &owner, &name, &desc);
                    methods.insert(cp_id, mid);
                }
            }
        }

        let mut stacks: HashMap<u64, (StackId, bool)> = HashMap::new();
        if let Ok(entries) = chunk.pool_entries("jdk.types.StackTrace") {
            for (cp_id, val) in entries {
                if self.builder.stacks.len() > self.budget.max_stack_nodes {
                    return Err(DecodeError::ResourceLimit {
                        stage: "stack_pool",
                        detail: format!("stack nodes exceed limit {}", self.budget.max_stack_nodes),
                        processed_chunks: self.chunks_processed,
                    });
                }
                let Some(obj) = val.as_obj() else {
                    continue;
                };
                let truncated = obj
                    .get("truncated")
                    .ok()
                    .and_then(|v| v.as_bool())
                    .unwrap_or(false);
                let Ok(frames_val) = obj.get("frames") else {
                    continue;
                };
                let Some(arr) = frames_val.as_array() else {
                    continue;
                };
                let frame_count = arr.len();
                if frame_count == 0 {
                    stacks.insert(cp_id, (NO_STACK, truncated));
                    continue;
                }
                // 单趟遍历 frames（O(K)）避免 Array::get 线性扫导致 O(K^2)，再从栈底向栈顶入树并实时校验节点预算。
                let mut raw_frames: Vec<(MethodId, i32, i32, u8)> = Vec::with_capacity(frame_count.min(256));
                for item in arr.iter() {
                    let Ok(frame_val) = item else { continue; };
                    let Some(fobj) = frame_val.as_obj() else { continue; };
                    let method_id = match fobj.get_raw("method") {
                        Ok(Value::Ref(r)) => methods.get(&r.id).copied().unwrap_or(0),
                        _ => 0,
                    };
                    let line_number = fobj
                        .get("lineNumber")
                        .ok()
                        .and_then(|v| v.as_i64())
                        .unwrap_or(-1) as i32;
                    let bci = fobj
                        .get("bytecodeIndex")
                        .ok()
                        .and_then(|v| v.as_i64())
                        .unwrap_or(-1) as i32;
                    let frame_type = match fobj
                        .path("type.description")
                        .ok()
                        .and_then(|v| v.as_str().map(str::to_owned))
                        .as_deref()
                    {
                        Some("Interpreted") => 1,
                        Some("JIT compiled") => 2,
                        Some("Inlined") => 3,
                        Some("Native") => 4,
                        Some("C1 compiled") => 5,
                        Some("C++") => 6,
                        Some("Kernel") => 7,
                        _ => 0,
                    };
                    raw_frames.push((method_id, line_number, bci, frame_type));
                    if raw_frames.len() > self.budget.max_stack_nodes {
                        return Err(DecodeError::ResourceLimit {
                            stage: "stack_pool",
                            detail: format!("single stack frame count exceeds limit {}", self.budget.max_stack_nodes),
                            processed_chunks: self.chunks_processed,
                        });
                    }
                }
                let mut cur_stack = NO_STACK;
                for (idx, (method_id, line_number, bci, frame_type)) in raw_frames.into_iter().enumerate().rev() {
                    if self.builder.stacks.len() >= self.budget.max_stack_nodes {
                        return Err(DecodeError::ResourceLimit {
                            stage: "stack_pool",
                            detail: format!("stack nodes exceed limit {}", self.budget.max_stack_nodes),
                            processed_chunks: self.chunks_processed,
                        });
                    }
                    let is_top = idx == 0;
                    cur_stack = self.builder.stacks.intern_node(
                        cur_stack,
                        method_id,
                        line_number,
                        bci,
                        frame_type,
                        is_top && truncated,
                    );
                }
                stacks.insert(cp_id, (cur_stack, truncated));
            }
        }

        Ok(ChunkCpMaps { threads, stacks })
    }

    fn decode_chunk_events(
        &mut self,
        chunk: &Chunk<'_>,
        meta: &ChunkMeta,
        origin_ns: i64,
        cp: &ChunkCpMaps,
        file_offset: u64,
    ) -> Result<(), DecodeError> {
        for ev_res in chunk.events() {
            let ev = ev_res.map_err(|e| map_jfr_error(e, file_offset))?;
            self.total_events += 1;
            if self.total_events > self.budget.max_total_events {
                return Err(DecodeError::ResourceLimit {
                    stage: "event_decode",
                    detail: format!("events exceed limit {}", self.budget.max_total_events),
                    processed_chunks: self.chunks_processed,
                });
            }

            let name = ev.name();
            *self
                .builder
                .event_type_counts
                .entry(name.to_owned())
                .or_insert(0) += 1;

            let start_ns = match ev.start_ticks() {
                Ok(Some(t)) => ticks_to_rel_ns(
                    t,
                    meta.start_ticks,
                    meta.start_epoch_nanos,
                    meta.ticks_per_second,
                    origin_ns,
                ),
                _ => meta.start_epoch_nanos.saturating_sub(origin_ns),
            };
            let dur_ns = match ev.duration_nanos() {
                Ok(Some(d)) if d < 0 => {
                    self.builder.quality.negative_duration_events += 1;
                    0
                }
                Ok(Some(d)) => d,
                _ => 0,
            };
            let end_ns = start_ns.saturating_add(dur_ns);
            let byte_offset = ev.offset() as u32;
            let obj = ev.obj();

            if let Some(sample_kind) = SampleKind::from_event_name(name) {
                if (self.builder.samples.len() as u64) >= self.budget.max_total_samples {
                    return Err(DecodeError::ResourceLimit {
                        stage: "sample_index",
                        detail: format!("samples exceed limit {}", self.budget.max_total_samples),
                        processed_chunks: self.chunks_processed,
                    });
                }
                let thread_field = match sample_kind {
                    SampleKind::ExecutionSample
                    | SampleKind::NativeMethodSample
                    | SampleKind::Wall => "sampledThread",
                    _ => "eventThread",
                };
                let thread_id = resolve_thread_ref(&obj, thread_field, cp);
                let (stack_id, truncated) = resolve_stack_ref(&obj, cp);
                if truncated {
                    self.builder.quality.truncated_stacks += 1;
                }
                if stack_id == NO_STACK {
                    self.builder.quality.stackless_samples += 1;
                }
                let mut state = 0;
                let mut span_ns = 0;
                if matches!(sample_kind, SampleKind::Wall | SampleKind::ExecutionSample) {
                    if let Ok(value) = obj.path("state.name") {
                        if let Some(name) = value.as_str() {
                            state = self.builder.strings.intern(name);
                        }
                    }
                }
                let weight = match sample_kind {
                    SampleKind::Wall => {
                        let ticks = get_i64(&obj, "timeSpan", 0);
                        span_ns = ticks_to_rel_ns(ticks, 0, 0, meta.ticks_per_second, 0).max(0);
                        get_i64(&obj, "samples", 1).max(1) as u64
                    }
                    SampleKind::ObjectAllocationSample | SampleKind::Tlab | SampleKind::Live => {
                        let field = match name {
                            "jdk.ObjectAllocationSample" => "weight",
                            "jdk.ObjectAllocationInNewTLAB" => "tlabSize",
                            _ => "allocationSize",
                        };
                        get_i64(&obj, field, 0).max(0) as u64
                    }
                    SampleKind::Malloc | SampleKind::Free => {
                        let address = get_i64(&obj, "address", 0);
                        if address != 0 {
                            self.native_addresses
                                .push((self.builder.samples.len(), address));
                        }
                        get_i64(&obj, "size", 0).max(0) as u64
                    }
                    kind if kind.is_duration() => {
                        span_ns = dur_ns;
                        dur_ns as u64
                    }
                    _ => 1,
                };
                let last_ns = start_ns.saturating_add(span_ns);
                self.builder.observe_time(start_ns);
                self.builder.observe_time(last_ns);
                self.builder.observe_thread_time(thread_id, start_ns);
                if last_ns > start_ns {
                    self.builder.observe_thread_time(thread_id, last_ns);
                }
                self.builder.samples.push(SampleRecord {
                    time_ns: start_ns,
                    kind: sample_kind,
                    thread_id,
                    stack_id,
                    weight,
                    state,
                    span_ns,
                    chunk_index: meta.index,
                    byte_offset,
                });
                if !sample_kind.is_jvm_wait() && sample_kind != SampleKind::NativeLock {
                    continue;
                }
            }

            match name {
                "jdk.ActiveSetting" => {
                    let event_name = obj
                        .get("name")
                        .ok()
                        .and_then(|v| v.as_str().map(str::to_owned))
                        .unwrap_or_default();
                    let value = obj
                        .get("value")
                        .ok()
                        .and_then(|v| v.as_str().map(str::to_owned))
                        .unwrap_or_default();
                    let event_id = obj.get("id").ok().and_then(|v| v.as_i64()).unwrap_or(-1);
                    let resolved_event = chunk
                        .schema()
                        .meta
                        .type_by_id(event_id)
                        .map(|t| t.name.to_string())
                        .unwrap_or_else(|| event_id.to_string());
                    self.builder.active_settings.push(ActiveSettingRecord {
                        event_name: resolved_event,
                        setting_name: event_name,
                        value,
                    });
                }
                "jdk.DataLoss" => {
                    self.builder.quality.data_loss_events += 1;
                    let lost = obj
                        .get("amount")
                        .ok()
                        .and_then(|v| v.as_i64())
                        .unwrap_or(0)
                        .max(0) as u64;
                    self.builder.quality.data_loss_bytes =
                        self.builder.quality.data_loss_bytes.saturating_add(lost);
                }
                "jdk.ThreadStart" => {
                    let tid = resolve_thread_ref(&obj, "thread", cp);
                    self.builder.observe_time(start_ns);
                    if let Some(t) = self.builder.threads.get_mut(tid as usize) {
                        t.start_ns = Some(start_ns);
                    }
                }
                "jdk.ThreadEnd" => {
                    let tid = resolve_thread_ref(&obj, "thread", cp);
                    self.builder.observe_time(start_ns);
                    if let Some(t) = self.builder.threads.get_mut(tid as usize) {
                        t.end_ns = Some(start_ns);
                    }
                }
                "jdk.CPULoad" => {
                    let jvm_user = get_opt_f32(&obj, "jvmUser");
                    let jvm_system = get_opt_f32(&obj, "jvmSystem");
                    let machine_total = get_opt_f32(&obj, "machineTotal");
                    if let (Some(u), Some(s), Some(m)) = (jvm_user, jvm_system, machine_total) {
                        if u.is_finite() && s.is_finite() && m.is_finite() && u >= 0.0 && s >= 0.0 && m >= 0.0 {
                            self.builder.observe_time(start_ns);
                            self.builder.cpu_loads.push(CpuLoadRecord {
                                time_ns: start_ns,
                                jvm_user: u,
                                jvm_system: s,
                                machine_total: m,
                            });
                        }
                    }
                }
                "jdk.CPUInformation" => {
                    self.builder.cpu_info = Some(CpuInfoMetadata {
                        cpu: get_str(&obj, "cpu"),
                        description: get_str(&obj, "description"),
                        model: None,
                        sockets: get_i64(&obj, "sockets", 0) as i32,
                        cores: get_i64(&obj, "cores", 0) as i32,
                        hw_threads: get_i64(&obj, "hwThreads", 0) as i32,
                    });
                }
                "jdk.ThreadCPULoad" => {
                    let thread_id = resolve_thread_ref(&obj, "eventThread", cp);
                    if thread_id != 0 {
                        self.builder.observe_time(start_ns);
                        self.builder.thread_cpu_loads.push(ThreadCpuLoadRecord {
                            time_ns: start_ns,
                            thread_id,
                            user: get_f32(&obj, "user", 0.0),
                            system: get_f32(&obj, "system", 0.0),
                        });
                    }
                }
                "jdk.PhysicalMemory" => {
                    let total_bytes = get_i64(&obj, "totalSize", 0);
                    let used_bytes = get_i64(&obj, "usedSize", -1);
                    if total_bytes > 0 {
                        self.builder.observe_time(start_ns);
                        self.builder.physical_memories.push(PhysicalMemoryRecord {
                            time_ns: start_ns,
                            total_bytes,
                            used_bytes,
                        });
                    }
                }
                "jdk.ResidentSetSize" => {
                    let size_bytes = get_i64(&obj, "size", 0);
                    let peak_bytes = get_i64(&obj, "peak", size_bytes);
                    if size_bytes > 0 {
                        self.builder.observe_time(start_ns);
                        self.builder.process_rss.push(ProcessRssRecord {
                            time_ns: start_ns,
                            size_bytes,
                            peak_bytes: peak_bytes.max(size_bytes),
                        });
                    }
                }
                "sso.MemoryPool" | "jdk.GCHeapMemoryPoolUsage" => {
                    let jdk = name == "jdk.GCHeapMemoryPoolUsage";
                    let name = get_str(&obj, if jdk { "name" } else { "poolName" });
                    let heap = jdk || get_bool(&obj, "heap", false);
                    let used_bytes = get_i64(&obj, "used", -1);
                    if used_bytes >= 0 && (!heap || !name.is_empty()) {
                        self.builder.observe_time(start_ns);
                        self.builder.memory_pools.push(MemoryPoolRecord {
                            time_ns: start_ns,
                            name: self.builder.strings.intern(&name),
                            heap,
                            used_bytes,
                            committed_bytes: get_i64(&obj, "committed", -1),
                            max_bytes: get_i64(&obj, "max", -1),
                            after_gc_used_bytes: get_i64(&obj, "afterGcUsed", -1),
                        });
                    }
                }
                "jdk.GCHeapMemoryUsage" => {
                    let used_bytes = get_i64(&obj, "used", -1);
                    let committed_bytes = get_i64(&obj, "committed", -1);
                    let max_bytes = get_i64(&obj, "max", -1);
                    if used_bytes >= 0 {
                        self.builder.observe_time(start_ns);
                        if max_bytes > 0 {
                            self.builder.heap_max_bytes = Some(max_bytes);
                        }
                        self.builder.heap_usages.push(HeapUsageRecord {
                            after_gc_id: None,
                            time_ns: start_ns,
                            used_bytes,
                            committed_bytes,
                            max_bytes,
                        });
                    }
                }
                "jdk.GCHeapConfiguration" => {
                    let max_size = get_i64(&obj, "maxSize", -1);
                    if max_size > 0 {
                        self.builder.heap_max_bytes = Some(max_size);
                    }
                }
                "jdk.GCHeapSummary" => {
                    let used_bytes = get_i64(&obj, "heapUsed", -1);
                    let committed_bytes = obj
                        .path("heapSpace.committedSize")
                        .ok()
                        .and_then(|v| v.as_i64())
                        .unwrap_or(-1);
                    if used_bytes >= 0 {
                        self.builder.observe_time(start_ns);
                        let after_gc_id = (get_str(&obj, "when") == "After GC")
                            .then(|| u32::try_from(get_i64(&obj, "gcId", -1)).ok())
                            .flatten();
                        self.builder.gc_heap_summaries.push(HeapUsageRecord {
                            after_gc_id,
                            time_ns: start_ns,
                            used_bytes,
                            committed_bytes,
                            max_bytes: -1,
                        });
                    }
                }
                "profiler.NativeLock" => self.push_jdk_span(
                    SpanKind::NativeLock,
                    start_ns,
                    end_ns,
                    &obj,
                    cp,
                    meta.index,
                    byte_offset,
                    "",
                ),
                "jdk.ThreadPark" => self.push_jdk_span(
                    SpanKind::ThreadPark,
                    start_ns,
                    end_ns,
                    &obj,
                    cp,
                    meta.index,
                    byte_offset,
                    "parkedClass",
                ),
                "jdk.ThreadSleep" => self.push_jdk_span(
                    SpanKind::ThreadSleep,
                    start_ns,
                    end_ns,
                    &obj,
                    cp,
                    meta.index,
                    byte_offset,
                    "",
                ),
                "jdk.JavaMonitorEnter" => self.push_jdk_span(
                    SpanKind::JavaMonitorEnter,
                    start_ns,
                    end_ns,
                    &obj,
                    cp,
                    meta.index,
                    byte_offset,
                    "monitorClass",
                ),
                "jdk.JavaMonitorWait" => self.push_jdk_span(
                    SpanKind::JavaMonitorWait,
                    start_ns,
                    end_ns,
                    &obj,
                    cp,
                    meta.index,
                    byte_offset,
                    "monitorClass",
                ),
                "jdk.GarbageCollection" => self.push_jdk_span(
                    SpanKind::GcCycle,
                    start_ns,
                    end_ns,
                    &obj,
                    cp,
                    meta.index,
                    byte_offset,
                    "name",
                ),
                "jdk.GCPhasePause" => self.push_jdk_span(
                    SpanKind::GcPause,
                    start_ns,
                    end_ns,
                    &obj,
                    cp,
                    meta.index,
                    byte_offset,
                    "name",
                ),
                "jdk.SafepointBegin" => self.push_jdk_span(
                    SpanKind::Safepoint,
                    start_ns,
                    end_ns,
                    &obj,
                    cp,
                    meta.index,
                    byte_offset,
                    "",
                ),
                "jdk.Compilation" => {
                    let thread_id = resolve_thread_ref(&obj, "eventThread", cp);
                    self.builder.observe_time(start_ns);
                    self.builder.observe_time(end_ns);
                    let label = self.builder.strings.intern("compilation");
                    let detail = self.builder.strings.intern("");
                    self.builder.spans.push(SpanRecord {
                        start_ns,
                        end_ns,
                        thread_id,
                        kind: SpanKind::Compilation,
                        stack_id: NO_STACK,
                        label,
                        detail,
                        primary_id: get_i64(&obj, "compileId", -1),
                        secondary_id: get_i64(&obj, "compileLevel", -1),
                        count: 1,
                        chunk_index: meta.index,
                        byte_offset,
                    });
                }
                "sso.Session" => {
                    self.builder.session = Some(SessionMetadata {
                        session_id: get_i64(&obj, "sessionId", -1),
                        schema_version: get_i64(&obj, "schemaVersion", 1) as i32,
                        build: get_str(&obj, "build"),
                        game_build: get_str(&obj, "gameBuild"),
                        namespace: get_str(&obj, "namespace"),
                        preset: get_str(&obj, "preset"),
                        profile_event: get_str(&obj, "profileEvent"),
                        interval_ms: get_i64(&obj, "intervalMs", 1) as i32,
                        enabled_groups: get_str(&obj, "enabledGroups"),
                        thresholds: get_str(&obj, "thresholds"),
                    });
                }
                "sso.Environment" => {
                    self.builder.environment = Some(EnvironmentMetadata {
                        session_id: get_i64(&obj, "sessionId", -1),
                        os_name: get_str(&obj, "osName"),
                        os_arch: get_str(&obj, "osArch"),
                        cpu_cores: get_i64(&obj, "cpuCores", 0) as i32,
                        cpu_model: None,
                        java_version: get_str(&obj, "javaVersion"),
                        jvm_options: obj.get("jvmOptions").ok().and_then(|v| {
                            v.as_str().map(|args| args.split_ascii_whitespace().map(str::to_owned).collect())
                        }),
                        gl_vendor: get_str(&obj, "glVendor"),
                        gl_renderer: get_str(&obj, "glRenderer"),
                        gl_version: get_str(&obj, "glVersion"),
                        flare_tier: get_str(&obj, "flareTier"),
                        driver_profile: get_opt_nonempty_str(&obj, "driverProfile"),
                        shared_context_lock_active: get_opt_bool(&obj, "sharedContextLockActive"),
                        process_affinity_mask: get_opt_nonempty_str(&obj, "processAffinityMask"),
                        affinity_cores: get_opt_i64(&obj, "affinityCores")
                            .filter(|&v| v >= 0)
                            .and_then(|v| i32::try_from(v).ok()),
                        process_priority: get_opt_nonempty_str(&obj, "processPriority"),
                        eco_qos: get_opt_nonempty_str(&obj, "ecoQos"),
                        main_thread_priority: get_opt_nonempty_str(&obj, "mainThreadPriority"),
                        render_thread_priority: get_opt_nonempty_str(&obj, "renderThreadPriority"),
                        width_px: get_i64(&obj, "widthPx", 0) as i32,
                        height_px: get_i64(&obj, "heightPx", 0) as i32,
                        ui_scale: get_f32(&obj, "uiScale", 1.0),
                        vsync: get_bool(&obj, "vsync", false),
                        max_fps: get_i64(&obj, "maxFps", 0) as i32,
                        sso_flags_digest: get_str(&obj, "ssoFlagsDigest"),
                        mod_count: get_i64(&obj, "modCount", 0) as i32,
                        mod_list_sha256: get_str(&obj, "modListSha256"),
                        mods_summary: get_str(&obj, "modsSummary"),
                    });
                }
                "sso.ModClass" => {
                    let id = get_str(&obj, "modId");
                    let display = get_str(&obj, "modName");
                    let entry = self.mod_classes.entry(id).or_insert_with_key(|id| ModClasses {
                        id: id.clone(),
                        name: display.clone(),
                        classes: Vec::new(),
                    });
                    if entry.name != display {
                        return Err(DecodeError::Corrupt {
                            detail: format!("inconsistent sso.ModClass name for {}", entry.id),
                            offset: file_offset + u64::from(byte_offset),
                        });
                    }
                    entry.classes.push(get_str(&obj, "className"));
                }
                "sso.ModCodeSource" => {
                    let prefixes = get_str(&obj, "packagePrefixes")
                        .split(',')
                        .map(|s| s.trim().to_owned())
                        .filter(|s| !s.is_empty())
                        .collect();
                    self.builder.upsert_mod_source(ModCodeSourceRecord {
                        mod_id: get_str(&obj, "modId"),
                        mod_name: get_str(&obj, "modName"),
                        mod_version: get_str(&obj, "modVersion"),
                        jar_name: get_str(&obj, "jarName"),
                        package_prefixes: prefixes,
                    });
                }
                "sso.ThreadPool" => {
                    let java_tid = get_i64(&obj, "javaThreadId", -1);
                    let thread_name = get_str(&obj, "threadName");
                    let pool_name = get_str(&obj, "poolName");
                    let role = get_str(&obj, "role");
                    self.builder
                        .record_thread_pool(java_tid, &thread_name, &pool_name, &role);
                }
                "sso.TexturePrepStats" => {
                    self.builder.observe_time(start_ns);
                    self.builder.texture_prep_stats.push(TexturePrepStatsRecord {
                        time_ns: start_ns,
                        phase_id: get_i64(&obj, "phaseId", -1),
                        trigger: get_str(&obj, "trigger"),
                        budget_bytes: get_i64(&obj, "budgetBytes", 0),
                        peak_ready_bytes: get_i64(&obj, "peakReadyBytes", 0),
                        current_ready_bytes: get_i64(&obj, "currentReadyBytes", 0),
                        prepared_deferred: get_i64(&obj, "preparedDeferred", 0) as i32,
                        prepared_ready: get_i64(&obj, "preparedReady", 0) as i32,
                        prepared_ready_bytes: get_i64(&obj, "preparedReadyBytes", 0),
                        dropped_before_decode: get_i64(&obj, "droppedBeforeDecode", 0) as i32,
                        dropped_before_decode_bytes: get_i64(&obj, "droppedBeforeDecodeBytes", 0),
                        dropped_after_decode: get_i64(&obj, "droppedAfterDecode", 0) as i32,
                        dropped_after_decode_bytes: get_i64(&obj, "droppedAfterDecodeBytes", 0),
                        consumed_ready_hit: get_i64(&obj, "consumedReadyHit", 0) as i32,
                        consumed_ready_bytes: get_i64(&obj, "consumedReadyBytes", 0),
                        consumed_deferred: get_i64(&obj, "consumedDeferred", 0) as i32,
                        consumed_redecode_eager: get_i64(&obj, "consumedReDecodeEager", 0) as i32,
                        consumed_redecode_compressed: get_i64(&obj, "consumedReDecodeCompressed", 0) as i32,
                        foreground_claimed: get_i64(&obj, "foregroundClaimed", 0) as i32,
                        unconsumed_cleared: get_i64(&obj, "unconsumedCleared", 0) as i32,
                        unconsumed_cleared_bytes: get_i64(&obj, "unconsumedClearedBytes", 0),
                        top_dropped_prefixes: get_str(&obj, "topDroppedPrefixes"),
                        top_redecoded_prefixes: get_str(&obj, "topReDecodedPrefixes"),
                        top_unconsumed_prefixes: get_str(&obj, "topUnconsumedPrefixes"),
                    });
                }
                "sso.Phase" => {
                    self.builder.observe_time(start_ns);
                    self.builder.phases.push(PhaseRecord {
                        time_ns: start_ns,
                        phase_id: get_i64(&obj, "phaseId", -1),
                        parent_phase_id: get_i64(&obj, "parentPhaseId", -1),
                        kind: get_str(&obj, "kind"),
                        boundary: get_str(&obj, "boundary"),
                    });
                }
                "sso.LoadStage" => {
                    let thread_id = resolve_thread_ref(&obj, "eventThread", cp);
                    self.builder.observe_time(start_ns);
                    self.builder.observe_time(end_ns);
                    let label = self.builder.strings.intern(&get_str(&obj, "stageKind"));
                    let detail = self.builder.strings.intern(&get_str(&obj, "detailTag"));
                    self.builder.spans.push(SpanRecord {
                        start_ns,
                        end_ns,
                        thread_id,
                        kind: SpanKind::SsoLoadStage,
                        stack_id: NO_STACK,
                        label,
                        detail,
                        primary_id: get_i64(&obj, "phaseId", -1),
                        secondary_id: -1,
                        count: get_i64(&obj, "itemCount", 0) as i32,
                        chunk_index: meta.index,
                        byte_offset,
                    });
                }
                "sso.SaveStage" => {
                    let thread_id = resolve_thread_ref(&obj, "eventThread", cp);
                    self.builder.observe_time(start_ns);
                    self.builder.observe_time(end_ns);
                    let label = self.builder.strings.intern(&get_str(&obj, "stageKind"));
                    let detail = self.builder.strings.intern(&get_str(&obj, "detailTag"));
                    self.builder.spans.push(SpanRecord {
                        start_ns,
                        end_ns,
                        thread_id,
                        kind: SpanKind::SsoSaveStage,
                        stack_id: NO_STACK,
                        label,
                        detail,
                        primary_id: get_i64(&obj, "phaseId", -1),
                        secondary_id: -1,
                        count: get_i64(&obj, "itemCount", 0) as i32,
                        chunk_index: meta.index,
                        byte_offset,
                    });
                }
                "sso.Frame" => {
                    let thread_id = resolve_thread_ref(&obj, "eventThread", cp);
                    self.builder.observe_time(start_ns);
                    self.builder.observe_time(end_ns);
                    self.builder.observe_thread_time(thread_id, start_ns);
                    self.builder.observe_thread_time(thread_id, end_ns);
                    self.builder.frames.push(FrameRecord {
                        start_ns,
                        end_ns,
                        thread_id,
                        frame_id: get_i64(&obj, "frameId", -1),
                        phase_id: get_i64(&obj, "phaseId", -1),
                        sim_delta_ns: get_i64(&obj, "simDeltaNs", 0),
                        paused: get_bool(&obj, "paused", false),
                        time_scale: get_f32(&obj, "timeScale", 1.0),
                        status: get_str(&obj, "status"),
                    });
                }
                "sso.Work" => {
                    let thread_id = resolve_thread_ref(&obj, "eventThread", cp);
                    self.builder.observe_time(start_ns);
                    self.builder.observe_time(end_ns);
                    let label = self.builder.strings.intern(&get_str(&obj, "kind"));
                    let detail = self.builder.strings.intern("");
                    self.builder.spans.push(SpanRecord {
                        start_ns,
                        end_ns,
                        thread_id,
                        kind: SpanKind::SsoWork,
                        stack_id: NO_STACK,
                        label,
                        detail,
                        primary_id: get_i64(&obj, "frameId", -1),
                        secondary_id: get_i64(&obj, "batchId", -1),
                        count: 1,
                        chunk_index: meta.index,
                        byte_offset,
                    });
                }
                "sso.SceneStats" => {
                    self.builder.observe_time(start_ns);
                    self.builder.scene_stats.push(SceneStatsRecord {
                        time_ns: start_ns,
                        frame_id: get_i64(&obj, "frameId", -1),
                        ships: get_i64(&obj, "ships", -1) as i32,
                        fighters: get_i64(&obj, "fighters", -1) as i32,
                        projectiles: get_i64(&obj, "projectiles", -1) as i32,
                        missiles: get_i64(&obj, "missiles", -1) as i32,
                        particles: get_i64(&obj, "particles", -1) as i32,
                    });
                }
                "sso.MemoryStats" => {
                    self.builder.observe_time(start_ns);
                    self.builder.memory_stats.push(MemoryStatsRecord {
                        time_ns: start_ns,
                        frame_id: get_i64(&obj, "frameId", -1),
                        direct_used_bytes: get_i64(&obj, "directUsedBytes", -1),
                        direct_count: get_i64(&obj, "directCount", -1),
                        ring_allocated_bytes: get_i64(&obj, "ringAllocatedBytes", -1),
                        ring_peak_bytes: get_i64(&obj, "ringPeakBytes", -1),
                        tex_resident_bytes: get_i64(&obj, "texResidentBytes", -1),
                    });
                }
                "sso.WaitTotal" => {
                    self.builder.observe_time(start_ns);
                    self.builder.wait_totals.push(WaitTotalRecord {
                        time_ns: start_ns,
                        owner_kind: get_str(&obj, "ownerKind"),
                        owner_id: get_i64(&obj, "ownerId", -1),
                        thread_key: get_i64(&obj, "threadKey", -1),
                        reason: get_str(&obj, "reason"),
                        exclusive_ns: get_i64(&obj, "exclusiveNs", 0),
                        count: get_i64(&obj, "count", 0) as i32,
                    });
                }
                "flare2d.Submission" => {
                    self.builder.observe_time(start_ns);
                    self.builder.submissions.push(SubmissionRecord {
                        time_ns: start_ns,
                        queue_id: get_i64(&obj, "queueId", 0) as i32,
                        submission_id: get_i64(&obj, "submissionId", -1),
                        frame_id: get_i64(&obj, "frameId", -1),
                        kind: get_str(&obj, "kind"),
                        tracked: get_bool(&obj, "tracked", false),
                        depth: get_i64(&obj, "depth", 0) as i32,
                        status: get_str(&obj, "status"),
                    });
                }
                "flare2d.Replay" => {
                    let thread_id = resolve_thread_ref(&obj, "eventThread", cp);
                    self.builder.observe_time(start_ns);
                    self.builder.observe_time(end_ns);
                    self.builder.observe_thread_time(thread_id, start_ns);
                    self.builder.observe_thread_time(thread_id, end_ns);
                    let submission_id = get_i64(&obj, "submissionId", -1);
                    let slice_index = get_i64(&obj, "sliceIndex", 0) as i32;
                    let label = self.builder.strings.intern(&get_str(&obj, "outcome"));
                    let detail = self.builder.strings.intern("");
                    self.builder.spans.push(SpanRecord {
                        start_ns,
                        end_ns,
                        thread_id,
                        kind: SpanKind::FlareReplay,
                        stack_id: NO_STACK,
                        label,
                        detail,
                        primary_id: submission_id,
                        secondary_id: get_i64(&obj, "queueId", 0),
                        count: slice_index,
                        chunk_index: meta.index,
                        byte_offset,
                    });
                    let q_delay = get_opt_i64(&obj, "queueDelayNs");
                    let l_wait = get_opt_i64(&obj, "lockWaitNs");
                    let t_over = get_opt_i64(&obj, "tailOverheadNs");
                    if q_delay.is_some() || l_wait.is_some() || t_over.is_some() {
                        self.builder.replay_timings.push(FlareReplayTimingRecord {
                            start_ns,
                            end_ns,
                            submission_id,
                            slice_index,
                            queue_delay_ns: q_delay.unwrap_or(0).max(0),
                            lock_wait_ns: l_wait.unwrap_or(0).max(0),
                            tail_overhead_ns: t_over.unwrap_or(0).max(0),
                        });
                    }
                }
                "flare2d.Present" => {
                    let thread_id = resolve_thread_ref(&obj, "eventThread", cp);
                    self.builder.observe_time(start_ns);
                    self.builder.observe_time(end_ns);
                    let submission_id = get_i64(&obj, "submissionId", -1);
                    let label = self.builder.strings.intern(&get_str(&obj, "action"));
                    let detail = self.builder.strings.intern(&get_str(&obj, "outcome"));
                    self.builder.spans.push(SpanRecord {
                        start_ns,
                        end_ns,
                        thread_id,
                        kind: SpanKind::FlarePresent,
                        stack_id: NO_STACK,
                        label,
                        detail,
                        primary_id: submission_id,
                        secondary_id: -1,
                        count: 1,
                        chunk_index: meta.index,
                        byte_offset,
                    });
                    let swap_ns = get_opt_i64(&obj, "swapBuffersNs");
                    let pump_ns = get_opt_i64(&obj, "pumpEventsNs");
                    if swap_ns.is_some() || pump_ns.is_some() {
                        self.builder.present_timings.push(FlarePresentTimingRecord {
                            start_ns,
                            end_ns,
                            submission_id,
                            swap_buffers_ns: swap_ns.unwrap_or(-1),
                            pump_events_ns: pump_ns.unwrap_or(-1),
                        });
                    }
                }
                "flare2d.SharedContext" => {
                    let thread_id = resolve_thread_ref(&obj, "eventThread", cp);
                    self.builder.observe_time(start_ns);
                    self.builder.observe_time(end_ns);
                    self.builder.observe_thread_time(thread_id, start_ns);
                    self.builder.observe_thread_time(thread_id, end_ns);
                    self.builder
                        .shared_context_events
                        .push(SharedContextEventRecord {
                            start_ns,
                            end_ns,
                            thread_id,
                            java_thread_id: get_i64(&obj, "javaThreadId", -1),
                            thread_name: get_str(&obj, "threadName"),
                            action: get_str(&obj, "action"),
                            shared_lock_active: get_bool(&obj, "sharedLockActive", false),
                            outcome: get_str(&obj, "outcome"),
                        });
                }
                "flare2d.AuxGlSync" => {
                    let thread_id = resolve_thread_ref(&obj, "eventThread", cp);
                    let reported_dur = get_i64(&obj, "durationNs", 0).max(0);
                    let (ev_start, ev_end, effective_dur) = if dur_ns > 0 {
                        (start_ns, end_ns, dur_ns)
                    } else if reported_dur > 0 {
                        let raw_start = start_ns.saturating_sub(reported_dur);
                        let clamped_start = if start_ns >= 0 { raw_start.max(0) } else { raw_start };
                        (clamped_start, start_ns, reported_dur)
                    } else {
                        (start_ns, end_ns, 0)
                    };
                    self.builder.observe_time(ev_start);
                    self.builder.observe_time(ev_end);
                    self.builder.observe_thread_time(thread_id, ev_start);
                    self.builder.observe_thread_time(thread_id, ev_end);
                    self.builder.aux_gl_sync_events.push(AuxGlSyncEventRecord {
                        start_ns: ev_start,
                        end_ns: ev_end,
                        thread_id,
                        java_thread_id: get_i64(&obj, "javaThreadId", -1),
                        thread_name: get_str(&obj, "threadName"),
                        operation: get_str(&obj, "operation"),
                        duration_ns: effective_dur,
                        lock_wait_ns: get_i64(&obj, "lockWaitNs", 0).max(0),
                        outcome: get_str(&obj, "outcome"),
                    });
                }
                "flare2d.Wait" => {
                    let thread_id = resolve_thread_ref(&obj, "eventThread", cp);
                    let (stack_id, _) = resolve_stack_ref(&obj, cp);
                    self.builder.observe_time(start_ns);
                    self.builder.observe_time(end_ns);
                    self.builder.observe_thread_time(thread_id, start_ns);
                    self.builder.observe_thread_time(thread_id, end_ns);
                    let label = self.builder.strings.intern(&get_str(&obj, "reason"));
                    let detail = self.builder.strings.intern(&format!(
                        "{}:{}",
                        get_str(&obj, "targetKind"),
                        get_str(&obj, "result")
                    ));
                    self.builder.spans.push(SpanRecord {
                        start_ns,
                        end_ns,
                        thread_id,
                        kind: SpanKind::FlareWait,
                        stack_id,
                        label,
                        detail,
                        primary_id: get_i64(&obj, "frameId", -1),
                        secondary_id: get_i64(&obj, "targetId", -1),
                        count: 1,
                        chunk_index: meta.index,
                        byte_offset,
                    });
                }
                "flare2d.Stats" => {
                    self.builder.observe_time(start_ns);
                    self.builder.flare_stats.push(FlareStatsRecord {
                        time_ns: start_ns,
                        submission_id: get_i64(&obj, "submissionId", -1),
                        draws: get_i64(&obj, "draws", 0) as i32,
                        batches: get_i64(&obj, "batches", 0) as i32,
                        breaks_by_reason: get_str(&obj, "breaksByReason"),
                        uploaded_bytes: get_i64(&obj, "uploadedBytes", 0),
                        wraps: get_i64(&obj, "wraps", 0) as i32,
                        fences_created: get_i64(&obj, "fencesCreated", 0) as i32,
                        fence_wait_ns: get_i64(&obj, "fenceWaitNs", 0),
                        state_changes: get_i64(&obj, "stateChanges", 0) as i32,
                        blocking_calls: get_i64(&obj, "blockingCalls", 0) as i32,
                        top_blocking_site: get_str(&obj, "topBlockingSite"),
                        top_blocking_pname: get_str(&obj, "topBlockingPname"),
                    });
                }
                "stride.Batch" => {
                    let thread_id = resolve_thread_ref(&obj, "eventThread", cp);
                    self.builder.observe_time(start_ns);
                    self.builder.observe_time(end_ns);
                    let raw_tag = get_str(&obj, "tag");
                    let label = self.builder.strings.intern(if raw_tag.is_empty() {
                        "untagged"
                    } else {
                        &raw_tag
                    });
                    let detail = self.builder.strings.intern(&format!(
                        "outcome={};sched={}",
                        get_str(&obj, "outcome"),
                        get_i64(&obj, "schedulerId", 0)
                    ));
                    self.builder.spans.push(SpanRecord {
                        start_ns,
                        end_ns,
                        thread_id,
                        kind: SpanKind::StrideBatch,
                        stack_id: NO_STACK,
                        label,
                        detail,
                        primary_id: get_i64(&obj, "batchId", -1),
                        secondary_id: get_i64(&obj, "parentBatchId", -1),
                        count: get_i64(&obj, "taskCount", 0) as i32,
                        chunk_index: meta.index,
                        byte_offset,
                    });
                }
                "stride.BatchSummary" => {
                    let thread_id = resolve_thread_ref(&obj, "eventThread", cp);
                    self.builder.observe_time(start_ns);
                    let raw_tag = get_str(&obj, "tag");
                    let tag = self.builder.strings.intern(if raw_tag.is_empty() {
                        "untagged"
                    } else {
                        &raw_tag
                    });
                    self.builder.stride_summaries.push(StrideBatchSummaryRecord {
                        time_ns: start_ns,
                        thread_id,
                        scheduler_id: get_i64(&obj, "schedulerId", 0) as i32,
                        frame_id: get_i64(&obj, "frameId", -1),
                        tag,
                        batch_count: get_i64(&obj, "batchCount", 0) as i32,
                        total_tasks: get_i64(&obj, "totalTasks", 0),
                        total_duration_ns: get_i64(&obj, "totalDurationNs", 0),
                        max_duration_ns: get_i64(&obj, "maxDurationNs", 0),
                        small_batch_count: get_i64(&obj, "smallBatchCount", 0) as i32,
                    });
                }
                "stride.Slice" => {
                    let thread_id = resolve_thread_ref(&obj, "eventThread", cp);
                    self.builder.observe_time(start_ns);
                    self.builder.observe_time(end_ns);
                    let label = self.builder.strings.intern(&get_str(&obj, "kind"));
                    let detail = self.builder.strings.intern(&get_str(&obj, "result"));
                    self.builder.spans.push(SpanRecord {
                        start_ns,
                        end_ns,
                        thread_id,
                        kind: SpanKind::StrideSlice,
                        stack_id: NO_STACK,
                        label,
                        detail,
                        primary_id: get_i64(&obj, "batchId", -1),
                        secondary_id: -1,
                        count: get_i64(&obj, "workCount", 0) as i32,
                        chunk_index: meta.index,
                        byte_offset,
                    });
                }
                "stride.Wait" => {
                    let thread_id = resolve_thread_ref(&obj, "eventThread", cp);
                    self.builder.observe_time(start_ns);
                    self.builder.observe_time(end_ns);
                    let label = self.builder.strings.intern(&get_str(&obj, "kind"));
                    let detail = self.builder.strings.intern(&get_str(&obj, "result"));
                    self.builder.spans.push(SpanRecord {
                        start_ns,
                        end_ns,
                        thread_id,
                        kind: SpanKind::StrideWait,
                        stack_id: NO_STACK,
                        label,
                        detail,
                        primary_id: get_i64(&obj, "batchId", -1),
                        secondary_id: -1,
                        count: get_i64(&obj, "workCount", 0) as i32,
                        chunk_index: meta.index,
                        byte_offset,
                    });
                }
                _ => {}
            }
        }
        Ok(())
    }

    #[allow(clippy::too_many_arguments)]
    fn push_jdk_span(
        &mut self,
        kind: SpanKind,
        start_ns: i64,
        end_ns: i64,
        obj: &jfr::value::Obj<'_>,
        cp: &ChunkCpMaps,
        chunk_index: u32,
        byte_offset: u32,
        label_field: &str,
    ) {
        let thread_id = resolve_thread_ref(obj, "eventThread", cp);
        let (stack_id, _) = resolve_stack_ref(obj, cp);
        self.builder.observe_time(start_ns);
        self.builder.observe_time(end_ns);
        self.builder.observe_thread_time(thread_id, start_ns);
        self.builder.observe_thread_time(thread_id, end_ns);
        let label_str = if label_field.is_empty() {
            String::new()
        } else {
            obj.path(&format!("{label_field}.name.string"))
                .ok()
                .and_then(|v| v.as_str().map(str::to_owned))
                .or_else(|| obj.get(label_field).ok().and_then(|v| v.as_str().map(str::to_owned)))
                .unwrap_or_default()
        };
        let label = self.builder.strings.intern(&label_str);
        let detail = self.builder.strings.intern("");
        self.builder.spans.push(SpanRecord {
            start_ns,
            end_ns,
            thread_id,
            kind,
            stack_id,
            label,
            detail,
            primary_id: -1,
            secondary_id: -1,
            count: 1,
            chunk_index,
            byte_offset,
        });
    }
}

fn pair_native_allocations(samples: &mut [SampleRecord], mut addresses: Vec<(usize, i64)>) {
    addresses.sort_unstable_by_key(|&(i, _)| (samples[i].time_ns, i));
    let mut live = HashMap::new();
    for (i, address) in addresses {
        if samples[i].kind == SampleKind::Malloc {
            live.insert(address, i);
        } else if let Some(index) = live.remove(&address) {
            samples[i].weight = samples[index].weight;
        }
    }
    for index in live.into_values() {
        samples[index].kind = SampleKind::Outstanding;
    }
}

struct ChunkCpMaps {
    threads: HashMap<u64, ThreadId>,
    stacks: HashMap<u64, (StackId, bool)>,
}

fn resolve_thread_ref(obj: &jfr::value::Obj<'_>, field: &str, cp: &ChunkCpMaps) -> ThreadId {
    match obj.get_raw(field) {
        Ok(Value::Ref(r)) => cp.threads.get(&r.id).copied().unwrap_or(0),
        _ => 0,
    }
}

fn resolve_stack_ref(obj: &jfr::value::Obj<'_>, cp: &ChunkCpMaps) -> (StackId, bool) {
    match obj.get_raw("stackTrace") {
        Ok(Value::Ref(r)) => cp.stacks.get(&r.id).copied().unwrap_or((NO_STACK, false)),
        _ => (NO_STACK, false),
    }
}

fn get_opt_i64(obj: &jfr::value::Obj<'_>, field: &str) -> Option<i64> {
    obj.get(field).ok().and_then(|v| v.as_i64())
}

fn get_i64(obj: &jfr::value::Obj<'_>, field: &str, default: i64) -> i64 {
    get_opt_i64(obj, field).unwrap_or(default)
}

fn get_opt_bool(obj: &jfr::value::Obj<'_>, field: &str) -> Option<bool> {
    obj.get(field).ok().and_then(|v| v.as_bool())
}

fn get_opt_nonempty_str(obj: &jfr::value::Obj<'_>, field: &str) -> Option<String> {
    obj.get(field)
        .ok()
        .and_then(|v| v.as_str().filter(|s| !s.is_empty()).map(str::to_owned))
}

fn get_opt_f32(obj: &jfr::value::Obj<'_>, field: &str) -> Option<f32> {
    obj.get(field)
        .ok()
        .and_then(|v| v.as_f64())
        .map(|v| v as f32)
}

fn get_f32(obj: &jfr::value::Obj<'_>, field: &str, default: f32) -> f32 {
    get_opt_f32(obj, field).unwrap_or(default)
}

fn get_bool(obj: &jfr::value::Obj<'_>, field: &str, default: bool) -> bool {
    obj.get(field).ok().and_then(|v| v.as_bool()).unwrap_or(default)
}

fn get_str(obj: &jfr::value::Obj<'_>, field: &str) -> String {
    obj.get(field)
        .ok()
        .and_then(|v| v.as_str().map(str::to_owned))
        .unwrap_or_default()
}

/// 按 Chunk 头部边界顺序流式读取任意 `Read + Seek` 输入，单次仅在内存中保留一个 Chunk 的原始字节。
pub fn decode_reader<R: Read + Seek>(
    reader: &mut R,
    source_label: impl Into<String>,
    budget: DecodeBudget,
) -> Result<Recording, DecodeError> {
    let total_len = reader.seek(SeekFrom::End(0))?;
    if total_len >= 16 {
        reader.rewind()?;
        let mut header = [0; 16];
        reader.read_exact(&mut header)?;
        let raw_size = crate::archive::archive_raw_size(&header)
            .map_err(|detail| DecodeError::Corrupt { detail, offset: 0 })?;
        if raw_size > 0 || crate::archive::is_zstd(&header) {
            reader.rewind()?;
            return crate::archive::decode_compressed(
                reader,
                total_len,
                raw_size,
                source_label,
                budget,
            );
        }
    }
    if total_len < HEADER_SIZE as u64 {
        return Err(DecodeError::Truncated {
            what: "chunk header",
            offset: 0,
        });
    }
    let mut decoder = StreamingJfrDecoder::new(source_label, total_len, budget);
    let mut pos = 0u64;
    let mut hdr_buf = [0u8; HEADER_SIZE];

    while pos < total_len {
        let remaining = total_len - pos;
        if remaining < HEADER_SIZE as u64 {
            if decoder.chunks_processed == 0 {
                return Err(DecodeError::Truncated {
                    what: "chunk header",
                    offset: pos,
                });
            }
            decoder.add_trailing_bytes(remaining);
            break;
        }
        reader.seek(SeekFrom::Start(pos))?;
        reader.read_exact(&mut hdr_buf)?;
        let header = match ChunkHeader::parse(&hdr_buf, 0) {
            Ok(h) => h,
            Err(e) if decoder.chunks_processed == 0 => return Err(map_jfr_error(e, pos)),
            Err(_) => {
                decoder.add_trailing_bytes(remaining);
                break;
            }
        };
        let chunk_len = if header.size == 0 {
            remaining
        } else if header.size < HEADER_SIZE as u64 {
            if decoder.chunks_processed == 0 {
                return Err(DecodeError::Corrupt {
                    detail: format!("chunk size {} smaller than header", header.size),
                    offset: pos,
                });
            }
            decoder.add_trailing_bytes(remaining);
            break;
        } else {
            header.size.min(remaining)
        };
        if chunk_len > budget.max_chunk_bytes {
            return Err(DecodeError::ResourceLimit {
                stage: "chunk_read",
                detail: format!("chunk size {chunk_len} exceeds limit {}", budget.max_chunk_bytes),
                processed_chunks: decoder.chunks_processed,
            });
        }
        let chunk_len_usize = usize::try_from(chunk_len).map_err(|_| DecodeError::ResourceLimit {
            stage: "chunk_read",
            detail: format!("chunk size {chunk_len} exceeds addressable memory"),
            processed_chunks: decoder.chunks_processed,
        })?;
        let mut chunk_bytes = vec![0u8; chunk_len_usize];
        reader.seek(SeekFrom::Start(pos))?;
        reader.read_exact(&mut chunk_bytes)?;
        decoder.feed_chunk(chunk_bytes, pos)?;
        pos = pos.saturating_add(chunk_len);
    }

    decoder.finish()
}

/// 解析单个 68 字节 JFR Chunk 头，返回声明的 Chunk 字节长度（0 表示到文件末尾）。
pub fn inspect_chunk_header(header_bytes: &[u8], file_offset: u64) -> Result<u64, DecodeError> {
    if header_bytes.len() < HEADER_SIZE {
        return Err(DecodeError::Truncated {
            what: "chunk header",
            offset: file_offset,
        });
    }
    let header = ChunkHeader::parse(header_bytes, 0).map_err(|e| map_jfr_error(e, file_offset))?;
    Ok(header.size)
}

/// 便捷入口：对内存字节切片按 Chunk 切分并流式解码（适用于小文件与测试）。
pub fn decode_bytes(
    bytes: &[u8],
    source_label: impl Into<String>,
    budget: DecodeBudget,
) -> Result<Recording, DecodeError> {
    let mut cursor = std::io::Cursor::new(bytes);
    decode_reader(&mut cursor, source_label, budget)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn native_allocations_pair_by_timestamp_across_threads_and_address_reuse() {
        let record = |time_ns, thread_id, kind, weight| SampleRecord {
            time_ns,
            thread_id,
            kind,
            weight,
            stack_id: 0,
            state: 0,
            span_ns: 0,
            chunk_index: 0,
            byte_offset: 0,
        };
        let mut samples = [
            record(21, 2, SampleKind::Free, 0),
            record(30, 1, SampleKind::Malloc, 4096),
            record(1, 2, SampleKind::Free, 0),
            record(11, 1, SampleKind::Malloc, 256),
        ];
        pair_native_allocations(&mut samples, (0..4).map(|i| (i, 42)).collect());
        assert_eq!(samples[0].weight, 256);
        assert_eq!(samples[1].kind, SampleKind::Outstanding);
        assert_eq!(samples[2].weight, 0);
        assert_eq!(samples[3].kind, SampleKind::Malloc);
    }
}
