export type Coverage = 'complete' | 'partial' | 'unavailable';
export type EvidenceKind = 'measured' | 'sampled' | 'derived' | 'inferred';
export type ThreadRole = 'main' | 'render' | 'shared_worker' | 'jvm' | 'other';
export type SampleEventType =
  | 'activity'
  | 'cpu'
  | 'execution'
  | 'profiler.WallClockSample'
  | 'jdk.ObjectAllocationSample'
  | 'tlab'
  | 'profiler.LiveObject'
  | 'profiler.Malloc'
  | 'profiler.Free'
  | 'outstanding'
  | 'waits'
  | 'jdk.JavaMonitorEnter'
  | 'jdk.JavaMonitorWait'
  | 'jdk.ThreadPark'
  | 'jdk.ThreadSleep'
  | 'profiler.NativeLock'
  | 'jdk.MethodTrace'
  | 'hardware';
export type WeightUnit = 'ns' | 'samples' | 'bytes' | 'events';
export interface SampleSource {
  eventType: SampleEventType;
  unit: WeightUnit;
  intervalNs: string | null;
  engine: string | null;
  counter: string | null;
}
export type FrameType = 'native' | 'cpp' | 'kernel' | 'stub' | null;
export interface MethodTrace {
  calls: number;
  p95Ns: string;
  p99Ns: string;
}
export interface ThreadActivity {
  cpuNs: string | null;
  wallNs: string | null;
  wallStates: Record<string, string>;
}

export type HotspotMetric = 'self' | 'inclusive';
export type SymbolDisplayMode = 'named' | 'raw' | 'both';

export interface WindowDto {
  startNs: string;
  endNs: string;
}

export interface CapabilitiesDto {
  hotspots: Coverage;
  frames: Coverage;
  waits: Coverage;
  render_stats: Coverage;
  worker_stats: Coverage;
  gc: Coverage;
  system_stats?: Coverage;
}

export interface ErrorEnvelope {
  schemaVersion: number;
  code: string;
  message: string;
  retryable: boolean;
  details?: unknown;
}

export interface SessionMetadata {
  session_id: number;
  schema_version: number;
  build: string;
  game_build: string;
  namespace: string;
  preset: string;
  profile_event: string;
  interval_ms: number;
  enabled_groups: string;
  thresholds: string;
}

export interface CpuInfoMetadata {
  cpu: string;
  description: string;
  model?: string | null;
  sockets: number;
  cores: number;
  hwThreads: number;
}

export interface EnvironmentMetadata {
  session_id: number;
  os_name: string;
  os_arch: string;
  cpu_cores: number;
  cpu_model?: string | null;
  java_version: string;
  jvm_options: string[] | null;
  gl_vendor: string;
  gl_renderer: string;
  gl_version: string;
  flare_tier: string;
  driver_profile?: string | null;
  shared_context_lock_active?: boolean | null;
  process_affinity_mask?: string | null;
  affinity_cores?: number | null;
  process_priority?: string | null;
  eco_qos?: string | null;
  main_thread_priority?: string | null;
  render_thread_priority?: string | null;
  width_px: number;
  height_px: number;
  ui_scale: number;
  vsync: boolean;
  max_fps: number;
  sso_flags_digest: string;
  mod_count: number;
  mod_list_sha256: string;
  mods_summary: string;
}

export interface FrameMetrics {
  complete_frame_count: number;
  partial_frame_count: number;
  excluded_paused_count: number;
  avg_fps: number;
  avg_frame_ms: number;
  p50_ms: number;
  p95_ms: number;
  p99_ms: number;
  low_1pct_fps: number;
  low_1pct_tail_frames: number;
  low_0_1pct_fps: number;
  low_0_1pct_tail_frames: number;
  combat_sim_speed_pct: number | null;
  combat_sim_frames: number;
}

export interface ThreadSummaryDto extends ThreadActivity {
  threadId: string;
  javaThreadId: string;
  name: string;
  role: ThreadRole;
  roleBasis: string;
  poolName?: string;
  samples: string;
  avgCpuPct?: number | null;
  idleNative?: boolean | null;
}

export interface SummaryResponse {
  schemaVersion: number;
  recordingId: string;
  revision: string;
  source: string;
  fileBytes: string;
  originEpochNanos: string;
  window: WindowDto;
  chunkCount: number;
  capabilities: CapabilitiesDto;
  sampleSources: SampleSource[];
  eventTypeCounts: Record<string, string>;
  session: SessionMetadata | null;
  environment: EnvironmentMetadata | null;
  scenePeaks: Record<string, number>;
  cpuInfo?: CpuInfoMetadata | null;
  frameMetrics: FrameMetrics | null;
  gcPauseUnionNs: string;
  threads: ThreadSummaryDto[];
  limitations: string[];
}

export interface RecordingRevision {
  recordingId: string;
  revision: string;
  hasMapping: boolean;
  hasModIndex: boolean;
  modSourceCount: number;
  matchedClassCount: number;
}
export type RecordingFormat = 'jfr' | 'zstd' | 'ssojfr';

export type OpenRecordingInfo = RecordingRevision & {
  alias: string;
  mappingLabel?: string;
  capabilities: CapabilitiesDto;
  summary: SummaryResponse;
  gcNames: string[];
  modSources: {
    mod_id: string;
    mod_name: string;
    mod_version: string;
    jar_name: string;
    package_prefixes: string[];
  }[];
} & ({ example: true } | { example?: false; format: RecordingFormat; sourceBytes: number });

export interface HotspotRowDto {
  frameType: FrameType;
  traceTarget: string | null;
  trace: MethodTrace | null;
  methodId: string;
  symbol: string;
  weight: string;
  execWeight?: string | null;
  waitWeight?: string | null;
  share: number;
  subsystem: string;
  modId: string | null;
  modName: string | null;
  mapped: boolean;
}

export interface HotspotsResponse {
  schemaVersion: number;
  scope: Record<string, unknown>;
  unit: WeightUnit;
  denominator: string;
  stacklessWeight: string;
  evidenceKind: EvidenceKind;
  coverage: Coverage;
  rows: HotspotRowDto[];
  limitations: string[];
  nextCursor: string | null;
}

export interface CallTreeNode {
  frameType: FrameType;
  traceTarget: string | null;
  mod_id: string | null;
  mod_name: string | null;
  method_id: number;
  has_more: boolean;
  subsystem: string;
  symbol: string;
  self_weight: number;
  inclusive_weight: number;
  exec_weight?: number | null;
  wait_weight?: number | null;
  share: number;
  children: CallTreeNode[];
}

export interface ThreadBranch {
  threadIds: string[];
  symbol: string;
}

export interface ThreadRoot extends ThreadBranch {
  inclusive_weight: number;
  exec_weight?: number | null;
  wait_weight?: number | null;
  share: number;
  has_more: boolean;
  children: CallTreeNode[];
}

export interface CallTreeResponse {
  schemaVersion: number;
  denominator: string;
  unit: WeightUnit;
  evidenceKind: EvidenceKind;
  coverage: Coverage;
  roots: CallTreeNode[];
  threadRoots?: ThreadRoot[];
  nextOffset: number | null;
}

export interface TimelineBucket {
  weight: number;
  start_ns: string;
  end_ns: string;
  sample_count: number;
  java_samples: number;
  native_samples: number;
  allocation_bytes: number;
  avg_fps: number | null;
  low_fps: number | null;
  p99_frame_ms: number | null;
  sim_speed_pct: number | null;
  gc_pause_ns: string;
  max_frame_ms: number | null;
  frame_count: number;
}

export interface TimelineResponse {
  unit: WeightUnit;
  schemaVersion: number;
  window: WindowDto;
  evidenceKind: EvidenceKind;
  coverage: Coverage;
  buckets: TimelineBucket[];
}

export interface SlowFrameRow {
  frameId: string;
  startNs: string;
  endNs: string;
  durationMs: number;
  budgetExcessMs: number;
  simDeltaMs: number;
  paused: boolean;
  timeScale: number;
  status: string;
}

export interface SlowFramesResponse {
  schemaVersion: number;
  evidenceKind: EvidenceKind;
  coverage: Coverage;
  metrics: FrameMetrics | null;
  frames: SlowFrameRow[];
  limitations: string[];
}

export interface FrameBriefDto {
  frameId: string;
  startNs: string;
  endNs: string;
  durationMs: number;
  simDeltaMs: number;
  paused: boolean;
  status: string;
}

export interface WorkSpanDto {
  kind: string;
  startNs: string;
  endNs: string;
  durationMs: number;
  batchId: string | null;
}

export interface ReplaySliceDto {
  sliceIndex: number;
  startNs: string;
  endNs: string;
  durationMs: number;
  outcome: string;
  queueDelayMs?: number | null;
  lockWaitMs?: number | null;
  tailOverheadMs?: number | null;
}

export interface PresentSpanDto {
  action: string;
  outcome: string;
  startNs: string;
  endNs: string;
  durationMs: number;
  swapBuffersMs?: number | null;
  pumpEventsMs?: number | null;
}

export interface SubmissionDetailDto {
  submissionId: string;
  frameId: string | null;
  kind: string;
  tracked: boolean;
  depth: number;
  status: string;
  replaySlices: ReplaySliceDto[];
  present: PresentSpanDto | null;
}

export interface WaitLinkDto {
  reason: string;
  startNs: string;
  endNs: string;
  durationMs: number;
  targetKind: string;
  targetId: string | null;
  targetSourceFrameId: string | null;
  targetOverlapNs: string;
  unexplainedNs: string;
}

export interface InspectFrameResponse {
  schemaVersion: number;
  evidenceKind: EvidenceKind;
  coverage: Coverage;
  frame: FrameBriefDto | null;
  contextFrames: FrameBriefDto[];
  works: WorkSpanDto[];
  submissions: SubmissionDetailDto[];
  waits: WaitLinkDto[];
  referencedSubmissions: SubmissionDetailDto[];
  limitations: string[];
}

export interface WaitsResponse extends ThreadActivity {
  schemaVersion: number;
  evidenceKind: EvidenceKind;
  coverage: Coverage;
  source: string | null;
  denominatorNs: string;
  totalWaitNs: string;
  unclassifiedNs: string;
  byReasonNs: Record<string, string>;
  limitations: string[];
}

export interface ReplayTimingSummaryDto {
  slices: number;
  avgQueueDelayMs: number;
  p99QueueDelayMs: number;
  maxQueueDelayMs: number;
  totalLockWaitMs: number;
  maxLockWaitMs: number;
  avgTailOverheadMs: number;
  maxTailOverheadMs: number;
}

export interface PresentTimingSummaryDto {
  presents: number;
  avgSwapBuffersMs?: number | null;
  maxSwapBuffersMs?: number | null;
  avgPumpEventsMs?: number | null;
  maxPumpEventsMs?: number | null;
}

export interface SharedContextSummaryDto {
  lifecycleEvents: number;
  byAction: Record<string, number>;
  slowAuxSyncCount: number;
  totalAuxSyncMs: number;
  maxAuxSyncMs: number;
  totalAuxLockWaitMs: number;
  byOperation: Record<string, number>;
}

export interface RenderStatsResponse {
  schemaVersion: number;
  evidenceKind: EvidenceKind;
  coverage: Coverage;
  submissions: number;
  draws: number;
  batches: number;
  uploadedBytes: string;
  wraps: number;
  fencesCreated: number;
  fenceWaitNs: string;
  stateChanges: number;
  blockingCalls: number;
  breaksByReason: Record<string, number>;
  topBlockingSites: Record<string, number>;
  replayTiming?: ReplayTimingSummaryDto | null;
  presentTiming?: PresentTimingSummaryDto | null;
  sharedContext?: SharedContextSummaryDto | null;
  limitations: string[];
}

export interface StrideTagStatDto {
  tag: string;
  batchCount: number;
  totalTasks: number;
  totalDurationNs: string;
  avgDurationNs: number;
  maxDurationNs: number;
  smallBatchCount: number;
  slowBatchCount: number;
}

export interface WorkerStatsResponse {
  schemaVersion: number;
  evidenceKind: EvidenceKind;
  coverage: Coverage;
  dataSource: 'summary' | 'batch_spans' | 'none';
  batchCount: number;
  totalTasks: number;
  totalBatchSpanNs: string;
  smallBatchCount: number;
  slowBatchCount: number;
  slowBatchThresholdNs: number | null;
  sliceCount: number;
  callerSliceWork: number;
  workerSliceWork: number;
  byTag: StrideTagStatDto[];
  limitations: string[];
}

export interface StageSpanDto {
  kind: 'load' | 'save';
  stage: string;
  detail: string;
  phaseId: string;
  startNs: string;
  endNs: string;
  durationMs: number;
  threadId: string;
  itemCount: number;
}

export interface PhaseMarkerDto {
  timeNs: string;
  phaseId: string;
  parentPhaseId: string;
  kind: string;
  boundary: string;
}

export interface StagesResponse {
  schemaVersion: number;
  evidenceKind: EvidenceKind;
  coverage: Coverage;
  stages: StageSpanDto[];
  phases: PhaseMarkerDto[];
  limitations: string[];
}

export interface MemoryPointDto {
  timeNs: string;
  frameId: string;
  directUsedBytes: string;
  directCount: string;
  ringAllocatedBytes: string;
  ringPeakBytes: string;
  texResidentBytes: string;
}

export interface MemoryStatsResponse {
  schemaVersion: number;
  evidenceKind: EvidenceKind;
  coverage: Coverage;
  maxDirectUsedBytes: string;
  maxRingPeakBytes: string;
  maxTexResidentBytes: string;
  points: MemoryPointDto[];
  limitations: string[];
}

export interface SystemCpuPointDto {
  timeNs: string;
  machinePct: number;
  processPct: number;
  jvmUserPct: number;
  jvmSystemPct: number;
}

export interface SystemMemoryPointDto {
  timeNs: string;
  systemUsedBytes: string | null;
  systemTotalBytes: string | null;
  systemPct: number | null;
  processRssBytes: string | null;
  processPct: number | null;
  heapUsedBytes: string | null;
  heapCommittedBytes: string | null;
  heapMaxBytes: string | null;
  heapPct: number | null;
}

export interface MemorySnapshotDto {
  timeNs: string;
  heap: boolean;
  name: string | null;
  usedBytes: string;
  committedBytes: string | null;
  maxBytes: string | null;
  afterGcUsedBytes: string | null;
  afterGcTimeNs: string | null;
  afterGcId: number | null;
}

export interface SystemStatsSummaryDto {
  avgMachineCpuPct: number | null;
  maxMachineCpuPct: number | null;
  avgProcessCpuPct: number | null;
  maxProcessCpuPct: number | null;
  avgSystemRamPct: number | null;
  maxSystemRamPct: number | null;
  maxProcessRssBytes: string | null;
  maxProcessRamPct: number | null;
  maxHeapUsedBytes: string | null;
  maxHeapPct: number | null;
}

export interface SystemStatsResponse {
  schemaVersion: number;
  evidenceKind: EvidenceKind;
  coverage: Coverage;
  window: WindowDto;
  cpuInfo: CpuInfoMetadata | null;
  physicalTotalBytes: string | null;
  heapMaxBytes: string | null;
  cpuPoints: SystemCpuPointDto[];
  memoryPoints: SystemMemoryPointDto[];
  memorySnapshots: MemorySnapshotDto[];
  summary: SystemStatsSummaryDto;
  limitations: string[];
}

export interface AttributionBucketDto {
  key: string;
  label: string;
  weight: string;
  share: number;
  topMethod: string;
}

export interface AttributionResponse {
  schemaVersion: number;
  evidenceKind: EvidenceKind;
  coverage: Coverage;
  unit: WeightUnit;
  denominator: string;
  subsystems: AttributionBucketDto[];
  mods: AttributionBucketDto[];
  modSourceCount: number;
  limitations: string[];
}

export type Comparability = 'comparable' | 'conditional' | 'incomparable';

export interface DiffRow {
  before_mod_id: string | null;
  before_mod_name: string | null;
  after_mod_id: string | null;
  after_mod_name: string | null;
  key: string;
  before_weight: string;
  after_weight: string;
  before_share: number;
  after_share: number;
  delta_pct_points: number;
  relative_change: number | null;
}

export interface CompareResult {
  comparability: Comparability;
  environment_differences: string[];
  before_denominator: string;
  after_denominator: string;
  unit: WeightUnit;
  rows: DiffRow[];
}

export interface FileProgress {
  reqId: number;
  operation: 'import' | 'export';
  fileName: string;
  bytesRead: number;
  totalBytes: number;
}

export interface MethodStep {
  id: string;
  symbol: string;
}

export interface AttributionFilter {
  kind: 'subsystems' | 'mods';
  key: string;
  label: string;
  metric: HotspotMetric;
}

export interface TreeRoot {
  thread?: ThreadBranch;
  path: MethodStep[];
  exact: boolean;
}

export interface SelectionState {
  window: WindowDto | null;
  threadRole: ThreadRole | '';
  mergePools: boolean;
  thread: ThreadBranch | null;
  eventType: SampleEventType;
  metric: HotspotMetric;
  symbolMode: SymbolDisplayMode;
  root: TreeRoot | null;
  attribution: AttributionFilter | null;
  callers: boolean;
}

export interface Resolution {
  symbol: {
    display: string;
    raw_owner: string;
    raw_name: string;
    raw_descriptor: string;
    subsystem: string;
    phase_tag: string;
    work_type: string;
    mod_id: string | null;
    mod_name: string | null;
    rule_id: string | null;
    mapped: boolean;
    ambiguous: boolean;
  };
}
