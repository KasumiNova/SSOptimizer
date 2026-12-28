//! 同一 JFR 可以包含 JDK 和 async-profiler 的独立 Chunk。统计口径由所属 Chunk 决定。
use crate::model::{
    ActiveSettingRecord, Recording, SessionMetadata, StackId, StringId, ThreadId,
    is_idle_native_sample,
};
use crate::stats::TimeWindow;
use serde::{Deserialize, Serialize};
use std::collections::HashSet;

#[derive(Debug, Default, Clone)]
pub struct SamplingConfig {
    pub engine: Option<String>,
    pub has_cpu: bool,
    pub has_wall: bool,
    pub cpu_ns: Option<u64>,
    pub wall_ns: Option<u64>,
    pub execution_ns: Option<u64>,
    pub counter: Option<String>,
    pub execution: Option<SampleKind>,
}

fn parse_jfr_period_ns(raw: &str) -> Option<u64> {
    let trimmed = raw.trim();
    if trimmed.is_empty() {
        return None;
    }
    if let Ok(ns) = trimmed.parse::<u64>() {
        return (ns > 0).then_some(ns);
    }
    let split = trimmed
        .find(|c: char| !c.is_ascii_digit())
        .unwrap_or(trimmed.len());
    let num = trimmed[..split].trim().parse::<u64>().ok()?;
    if num == 0 {
        return None;
    }
    let unit = trimmed[split..].trim().to_ascii_lowercase();
    let mult = match unit.as_str() {
        "ns" => 1u64,
        "us" | "µs" => 1_000,
        "ms" => 1_000_000,
        "s" => 1_000_000_000,
        _ => return None,
    };
    num.checked_mul(mult)
}

impl SamplingConfig {
    pub fn from_settings(settings: &[ActiveSettingRecord]) -> Self {
        let setting = |event: &str, key: &str| {
            settings
                .iter()
                .find(|s| s.event_name == event && s.setting_name == key)
                .map(|s| s.value.as_str())
        };
        let period = |key| {
            setting("jdk.ExecutionSample", key)?
                .parse::<u64>()
                .ok()
                .filter(|v| *v > 0)
        };
        let mut config = Self {
            engine: setting("jdk.ActiveRecording", "engine").map(str::to_owned),
            wall_ns: period("wall"),
            execution_ns: setting("jdk.ExecutionSample", "period").and_then(parse_jfr_period_ns),
            ..Self::default()
        };
        match setting("jdk.ActiveRecording", "event") {
            Some("cpu") if setting("jdk.ActiveRecording", "engine") == Some("wall") => {
                // 仅轮询可运行线程，不能据此推算处理器占用时间。
                config.execution = Some(SampleKind::ExecutionSample);
            }
            Some("cpu" | "cpu-clock" | "ctimer" | "itimer") => {
                config.execution = Some(SampleKind::Cpu);
                // Linux 线程 CPU 定时器可能合并亚毫秒信号，不能以请求频率换算耗时。
                config.cpu_ns = period("interval").filter(|&ns| {
                    ns >= 1_000_000
                        || setting("jdk.ActiveRecording", "engine") == Some("perf_events")
                });
            }
            Some("wall") => {
                config.execution = Some(SampleKind::Wall);
                config.wall_ns = config.wall_ns.or_else(|| period("interval"));
            }
            Some(name)
                if !name.is_empty()
                    && setting("jdk.ActiveRecording", "engine") == Some("perf_events") =>
            {
                config.execution = Some(SampleKind::Hardware);
                config.counter = Some(name.to_owned());
            }
            _ => {}
        }
        config
    }

    fn interval(&self, kind: SampleKind) -> Option<u64> {
        match kind {
            SampleKind::Cpu => self.cpu_ns,
            SampleKind::Wall => self.wall_ns,
            _ => None,
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum SampleKind {
    ExecutionSample,
    NativeMethodSample,
    Cpu,
    Wall,
    Hardware,
    ObjectAllocationSample,
    Tlab,
    Live,
    Malloc,
    Outstanding,
    Free,
    ThreadPark,
    ThreadSleep,
    MonitorEnter,
    MonitorWait,
    NativeLock,
    Trace,
}

impl SampleKind {
    pub fn event_name(self) -> &'static str {
        match self {
            Self::ExecutionSample => "jdk.ExecutionSample",
            Self::NativeMethodSample => "jdk.NativeMethodSample",
            Self::Cpu => "cpu",
            Self::Wall => "profiler.WallClockSample",
            Self::Hardware => "hardware",
            Self::ObjectAllocationSample => "jdk.ObjectAllocationSample",
            Self::Tlab => "tlab",
            Self::Live => "profiler.LiveObject",
            Self::Malloc => "profiler.Malloc",
            Self::Free => "profiler.Free",
            Self::Outstanding => "outstanding",
            Self::ThreadPark => "jdk.ThreadPark",
            Self::ThreadSleep => "jdk.ThreadSleep",
            Self::MonitorEnter => "jdk.JavaMonitorEnter",
            Self::MonitorWait => "jdk.JavaMonitorWait",
            Self::NativeLock => "profiler.NativeLock",
            Self::Trace => "jdk.MethodTrace",
        }
    }
    pub fn from_event_name(name: &str) -> Option<Self> {
        Some(match name {
            "jdk.ExecutionSample" => Self::ExecutionSample,
            "jdk.NativeMethodSample" => Self::NativeMethodSample,
            "profiler.WallClockSample" => Self::Wall,
            "jdk.ObjectAllocationSample" => Self::ObjectAllocationSample,
            "jdk.ObjectAllocationInNewTLAB" | "jdk.ObjectAllocationOutsideTLAB" => Self::Tlab,
            "profiler.LiveObject" => Self::Live,
            "profiler.Malloc" => Self::Malloc,
            "profiler.Free" => Self::Free,
            "jdk.ThreadPark" => Self::ThreadPark,
            "jdk.ThreadSleep" => Self::ThreadSleep,
            "jdk.JavaMonitorEnter" => Self::MonitorEnter,
            "jdk.JavaMonitorWait" => Self::MonitorWait,
            "profiler.NativeLock" => Self::NativeLock,
            "jdk.MethodTrace" => Self::Trace,
            _ => return None,
        })
    }
    pub fn is_jvm_wait(self) -> bool {
        matches!(
            self,
            Self::ThreadPark | Self::ThreadSleep | Self::MonitorEnter | Self::MonitorWait
        )
    }
    pub fn is_duration(self) -> bool {
        self.is_jvm_wait() || matches!(self, Self::NativeLock | Self::Trace)
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
pub enum SampleSource {
    Activity,
    Execution,
    Waits,
    Event(SampleKind),
}
impl From<SampleKind> for SampleSource {
    fn from(kind: SampleKind) -> Self {
        Self::Event(kind)
    }
}

fn execution_period_ns_for(
    sampling: &[SamplingConfig],
    session: Option<&SessionMetadata>,
    chunk_index: u32,
) -> Option<u64> {
    if let Some(ns) = sampling
        .get(chunk_index as usize)
        .and_then(|c| c.execution_ns)
    {
        return Some(ns);
    }
    if let Some(ns) = sampling.iter().find_map(|c| c.execution_ns) {
        return Some(ns);
    }
    session
        .and_then(|s| (s.interval_ms > 0).then_some(s.interval_ms as u64 * 1_000_000))
}

impl SampleSource {
    pub fn available(samples: &[SampleRecord]) -> Vec<Self> {
        Self::available_for(samples, &[], None)
    }

    pub fn available_for(
        samples: &[SampleRecord],
        sampling: &[SamplingConfig],
        session: Option<&SessionMetadata>,
    ) -> Vec<Self> {
        use SampleKind::*;
        let kinds: HashSet<_> = samples
            .iter()
            .filter(|s| s.weight > 0)
            .map(|s| s.kind)
            .collect();
        let has_timed_cpu = kinds.contains(&Cpu)
            && !sampling.is_empty()
            && sampling.iter().filter(|c| c.has_cpu).all(|c| c.cpu_ns.is_some())
            && sampling.iter().any(|c| c.has_cpu);
        let has_timed_exec = (kinds.contains(&ExecutionSample) || kinds.contains(&NativeMethodSample))
            && execution_period_ns_for(sampling, session, 0).is_some();
        let has_waits = kinds.iter().any(|k| k.is_jvm_wait());
        let has_activity = has_waits && (has_timed_cpu || has_timed_exec);

        let mut list = Vec::new();
        for source in [
            Self::Event(Cpu),
            Self::Execution,
            Self::Activity,
            Self::Event(Wall),
            Self::Event(Hardware),
            Self::Event(Trace),
            Self::Event(ObjectAllocationSample),
            Self::Event(Tlab),
            Self::Event(Live),
            Self::Event(Malloc),
            Self::Event(Free),
            Self::Event(Outstanding),
            Self::Event(NativeLock),
            Self::Waits,
            Self::Event(MonitorEnter),
            Self::Event(MonitorWait),
            Self::Event(ThreadPark),
            Self::Event(ThreadSleep),
        ] {
            let present = match source {
                Self::Activity => has_activity,
                _ => kinds.iter().any(|&k| source.includes(k)),
            };
            if present {
                list.push(source);
            }
        }
        list
    }

    pub fn parse(name: &str) -> Option<Self> {
        Some(match name {
            "activity" => Self::Activity,
            "execution" => Self::Execution,
            "waits" => Self::Waits,
            "cpu" => Self::Event(SampleKind::Cpu),
            "hardware" => Self::Event(SampleKind::Hardware),
            "outstanding" => Self::Event(SampleKind::Outstanding),
            "tlab" => Self::Event(SampleKind::Tlab),
            _ => {
                let kind = SampleKind::from_event_name(name)?;
                return (kind.event_name() == name).then_some(Self::Event(kind));
            }
        })
    }

    pub fn includes(self, kind: SampleKind) -> bool {
        match self {
            Self::Activity => {
                matches!(
                    kind,
                    SampleKind::Cpu
                        | SampleKind::ExecutionSample
                        | SampleKind::NativeMethodSample
                ) || kind.is_jvm_wait()
            }
            Self::Execution => matches!(
                kind,
                SampleKind::ExecutionSample | SampleKind::NativeMethodSample
            ),
            Self::Waits => kind.is_jvm_wait(),
            Self::Event(SampleKind::Malloc) => {
                matches!(kind, SampleKind::Malloc | SampleKind::Outstanding)
            }
            Self::Event(event) => kind == event,
        }
    }

    pub fn matches_sample(self, rec: &Recording, sample: &SampleRecord) -> bool {
        if self != Self::Activity {
            return self.includes(sample.kind);
        }
        if sample.kind.is_jvm_wait() {
            return true;
        }
        let use_cpu = rec.sources.contains(&Self::Event(SampleKind::Cpu))
            && Self::Event(SampleKind::Cpu).unit(rec) == "ns";
        if use_cpu {
            sample.kind == SampleKind::Cpu
        } else {
            matches!(
                sample.kind,
                SampleKind::ExecutionSample | SampleKind::NativeMethodSample
            ) && !is_idle_native_sample(rec, sample)
        }
    }

    pub fn event_name(self) -> &'static str {
        match self {
            Self::Activity => "activity",
            Self::Execution => "execution",
            Self::Waits => "waits",
            Self::Event(event) => event.event_name(),
        }
    }
    pub fn engine(self, rec: &Recording) -> Option<&str> {
        if self == Self::Activity {
            let use_cpu = rec.sources.contains(&Self::Event(SampleKind::Cpu))
                && Self::Event(SampleKind::Cpu).unit(rec) == "ns";
            return if use_cpu {
                Self::Event(SampleKind::Cpu).engine(rec)
            } else {
                Some("jdk")
            };
        }
        let mut engines = rec
            .sampling
            .iter()
            .filter(|c| match self {
                Self::Event(SampleKind::Cpu) => c.has_cpu,
                Self::Event(SampleKind::Hardware) => c.counter.is_some(),
                _ => false,
            })
            .map(|c| c.engine.as_deref());
        let first = engines.next()??;
        engines.all(|e| e == Some(first)).then_some(first)
    }

    fn periods(self, rec: &Recording) -> impl Iterator<Item = Option<u64>> + '_ {
        rec.sampling.iter().filter_map(move |config| match self {
            Self::Event(SampleKind::Cpu) if config.has_cpu => Some(config.cpu_ns),
            Self::Event(SampleKind::Wall) if config.has_wall => Some(config.wall_ns),
            _ => None,
        })
    }
    pub fn interval(self, rec: &Recording) -> Option<u64> {
        if self == Self::Activity {
            let use_cpu = rec.sources.contains(&Self::Event(SampleKind::Cpu))
                && Self::Event(SampleKind::Cpu).unit(rec) == "ns";
            return if use_cpu {
                Self::Event(SampleKind::Cpu).interval(rec)
            } else {
                let mut exec_periods = rec.sampling.iter().filter_map(|c| c.execution_ns);
                if let Some(first) = exec_periods.next() {
                    exec_periods.all(|p| p == first).then_some(first)
                } else {
                    execution_period_ns_for(&rec.sampling, rec.session.as_ref(), 0)
                }
            };
        }
        let mut periods = self.periods(rec);
        let first = periods.next()??;
        periods.all(|p| p == Some(first)).then_some(first)
    }

    /// 周期不一致时按所属块换算。任一有效块缺失周期则整列保留相对权重。
    pub fn scale(self, rec: &Recording) -> impl Fn(&SampleRecord) -> u64 + '_ {
        let timed = matches!(self, Self::Event(SampleKind::Cpu | SampleKind::Wall))
            && self.unit(rec) == "ns";
        let activity = self == Self::Activity;
        move |s| {
            if activity {
                if s.kind.is_jvm_wait() {
                    1
                } else if s.kind == SampleKind::Cpu {
                    rec.sampling
                        .get(s.chunk_index as usize)
                        .and_then(|c| c.cpu_ns)
                        .unwrap_or(1)
                } else {
                    execution_period_ns_for(&rec.sampling, rec.session.as_ref(), s.chunk_index)
                        .unwrap_or(1_000_000)
                }
            } else if timed {
                rec.sampling[s.chunk_index as usize]
                    .interval(s.kind)
                    .expect("verified sample period")
            } else {
                1
            }
        }
    }
    pub fn unit(self, rec: &Recording) -> &'static str {
        use SampleKind::*;
        match self {
            Self::Activity => "ns",
            Self::Event(Cpu | Wall)
                if {
                    let mut periods = self.periods(rec);
                    periods.next().flatten().is_some() && periods.all(|p| p.is_some())
                } =>
            {
                "ns"
            }
            Self::Event(Hardware) => "events",
            Self::Event(ObjectAllocationSample | Tlab | Live | Malloc | Outstanding | Free) => {
                "bytes"
            }
            Self::Waits => "ns",
            Self::Event(k) if k.is_duration() => "ns",
            _ => "samples",
        }
    }
}

impl Recording {
    pub fn default_source(&self) -> SampleSource {
        self.sources
            .first()
            .copied()
            .unwrap_or(SampleSource::Execution)
    }
}

#[derive(Debug, Clone, Copy)]
pub struct SampleRecord {
    pub time_ns: i64,
    pub kind: SampleKind,
    pub thread_id: ThreadId,
    pub stack_id: StackId,
    pub weight: u64,
    pub chunk_index: u32,
    pub byte_offset: u32,
    pub state: StringId,
    pub span_ns: i64,
}

impl SampleRecord {
    /// Wall 批次只保存首尾时刻与次数。按等距采样估计区间内命中次数，半开区间保证分桶守恒。
    pub fn in_window(&self, window: TimeWindow) -> u64 {
        if self.span_ns <= 0 {
            return if window.contains_point(self.time_ns) {
                self.weight
            } else {
                0
            };
        }
        let end = self.time_ns.saturating_add(self.span_ns);
        if self.kind.is_duration() {
            return window
                .overlap(self.time_ns, end)
                .map_or(0, |(s, e)| (e - s) as u64);
        }
        let before = |t| {
            if t <= self.time_ns {
                0
            } else if t > end {
                self.weight
            } else {
                ((t - self.time_ns) as u128 * self.weight.saturating_sub(1) as u128)
                    .div_ceil(self.span_ns as u128) as u64
            }
        };
        before(window.end_ns).saturating_sub(before(window.start_ns))
    }
}
