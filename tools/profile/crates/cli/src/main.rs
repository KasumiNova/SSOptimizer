mod mcp;

use mcp::McpServer;
use serde_json::{Value, json};
use sso_profile_core::model::{Recording, SampleSource, SpanKind, ThreadId, ThreadRole};
use sso_profile_core::query::{
    Coverage, execute_analyze_waits, execute_attribution, execute_call_tree, execute_compare,
    execute_find_slow_frames, execute_hotspots, execute_memory_stats, execute_render_stats,
    execute_stages, execute_summary, execute_system_stats, execute_timeline, execute_worker_stats,
    recording_capabilities,
};
use sso_profile_core::stats::{
    HotspotMetric, SymbolDisplayMode, SymbolResolver, TargetSymbolFilter, TimeWindow,
    threads_by_role,
};
use sso_profile_jfr::{DecodeBudget, DecodeError, decode_reader};
use sso_profile_starsector::{StarsectorResolver, TinyMapping, inspect_frame};
use std::collections::{BTreeMap, HashSet};
use std::fs::File;
use std::io::BufReader;
use std::path::{Path, PathBuf};
use std::process::ExitCode;

const EXIT_OK: u8 = 0;
const EXIT_BAD_ARGS: u8 = 2;
const EXIT_IO_OR_PARSE: u8 = 3;
const EXIT_MISSING_EVIDENCE: u8 = 4;
const EXIT_RESOURCE_LIMIT: u8 = 5;

fn main() -> ExitCode {
    let args: Vec<String> = std::env::args().skip(1).collect();
    if args.is_empty() || args[0] == "-h" || args[0] == "--help" {
        print_usage();
        return ExitCode::from(EXIT_OK);
    }
    let code = run(&args[0], &args[1..]);
    ExitCode::from(code)
}

fn run(cmd: &str, args: &[String]) -> u8 {
    match cmd {
        "mcp" | "query" => run_server(cmd, args),
        "diff" => run_diff(args),
        "summary" | "hotspots" | "call-tree" | "callers" | "timeline" | "frames" | "frame"
        | "waits" | "render-stats" | "worker-stats" | "stages" | "memory-stats" | "system-stats"
        | "attribution" | "resolve-symbol" => {
            run_single_file_cmd(cmd, args)
        }
        other => {
            eprintln!("unknown subcommand: {other}");
            print_usage();
            EXIT_BAD_ARGS
        }
    }
}

#[derive(Default)]
struct ServerOptions {
    inputs: BTreeMap<String, PathBuf>,
    input_order: Vec<String>,
    mappings: BTreeMap<String, PathBuf>,
    default_mapping: Option<String>,
    mod_indices: BTreeMap<String, PathBuf>,
    request: Option<PathBuf>,
}

fn parse_server_options(cmd: &str, args: &[String]) -> Result<ServerOptions, String> {
    let mut opts = ServerOptions::default();
    let mut args = args.iter();
    while let Some(flag) = args.next() {
        if cmd == "query" && flag == "--request" {
            let path = args.next().ok_or("--request requires path")?;
            opts.request = Some(PathBuf::from(path));
            continue;
        }
        let paths = match flag.as_str() {
            "--input" => &mut opts.inputs,
            "--mapping" => &mut opts.mappings,
            "--mod-index" => &mut opts.mod_indices,
            other => return Err(format!("unknown {cmd} option: {other}")),
        };
        let (alias, path) = args
            .next()
            .and_then(|value| value.split_once('='))
            .filter(|(alias, path)| !alias.trim().is_empty() && !path.trim().is_empty())
            .ok_or_else(|| format!("{flag} requires alias=path"))?;
        if paths.insert(alias.to_owned(), PathBuf::from(path)).is_some() {
            return Err(format!("duplicate {flag} alias '{alias}'"));
        }
        if flag == "--input" {
            opts.input_order.push(alias.to_owned());
        } else if flag == "--mapping" && opts.default_mapping.is_none() {
            opts.default_mapping = Some(alias.to_owned());
        }
    }
    // 允许任意声明顺序。索引只能与同名录制绑定，不能作为独立的 RPC 参数选择。
    for alias in opts.mod_indices.keys() {
        if !opts.inputs.contains_key(alias) {
            return Err(format!(
                "--mod-index alias '{alias}' requires a matching --input"
            ));
        }
    }
    Ok(opts)
}

fn run_server(cmd: &str, args: &[String]) -> u8 {
    let opts = match parse_server_options(cmd, args) {
        Ok(opts) => opts,
        Err(message) => {
            eprintln!("{message}");
            return EXIT_BAD_ARGS;
        }
    };
    let mut server = McpServer::new(opts.inputs, opts.mappings, opts.mod_indices);
    if cmd == "mcp" {
        if let Err(e) = server.run_stdio() {
            eprintln!("mcp stdio error: {e}");
            return EXIT_IO_OR_PARSE;
        }
        return EXIT_OK;
    }
    let Some(req_file) = opts.request else {
        eprintln!("query requires --request <file.json>");
        return EXIT_BAD_ARGS;
    };
    let req_text = match std::fs::read_to_string(&req_file) {
        Ok(t) => t,
        Err(e) => {
            eprintln!("failed to read request file: {e}");
            return EXIT_IO_OR_PARSE;
        }
    };
    let env: Value = match serde_json::from_str(&req_text) {
        Ok(v) => v,
        Err(e) => {
            eprintln!("invalid request json: {e}");
            return EXIT_BAD_ARGS;
        }
    };
    let tool = match env.get("tool").and_then(|v| v.as_str()) {
        Some(t) => t,
        None => {
            eprintln!("request json missing 'tool'");
            return EXIT_BAD_ARGS;
        }
    };
    let mut tool_args = env.get("arguments").cloned().unwrap_or_else(|| json!({}));

    let mut opened_first: Option<String> = None;
    for alias in &opts.input_order {
        let mut open_args = json!({ "alias": alias });
        if let Some(m) = &opts.default_mapping {
            open_args["mappingAlias"] = json!(m);
        }
        match server.dispatch_tool("open_recording", &open_args) {
            Ok((_, v)) => {
                if opened_first.is_none() {
                    opened_first = v.get("recordingId").and_then(|x| x.as_str()).map(str::to_owned);
                }
            }
            Err(err) => {
                eprintln!("open_recording failed: {} ({})", err.message, err.code);
                return if err.code == "RESOURCE_LIMIT" {
                    EXIT_RESOURCE_LIMIT
                } else {
                    EXIT_IO_OR_PARSE
                };
            }
        }
    }
    if tool != "open_recording" && tool_args.get("recordingId").is_none() {
        if let Some(rid) = opened_first {
            tool_args["recordingId"] = json!(rid);
        }
    }

    match server.dispatch_tool(tool, &tool_args) {
        Ok((_, structured)) => {
            println!("{}", serde_json::to_string_pretty(&structured).unwrap());
            EXIT_OK
        }
        Err(err) => {
            println!("{}", serde_json::to_string_pretty(&err).unwrap());
            match err.code.as_str() {
                "INVALID_ARGUMENT" | "INVALID_CURSOR" => EXIT_BAD_ARGS,
                "RESOURCE_LIMIT" => EXIT_RESOURCE_LIMIT,
                _ => EXIT_IO_OR_PARSE,
            }
        }
    }
}

#[derive(Default)]
struct FileOptions {
    mapping: Option<PathBuf>,
    mod_index: Option<PathBuf>,
}

impl FileOptions {
    fn set_path(&mut self, flag: &str, value: Option<&String>) -> Result<(), String> {
        let path = value
            .filter(|path| !path.is_empty() && !path.starts_with("--"))
            .ok_or_else(|| format!("{flag} requires path"))?;
        let slot = match flag {
            "--mapping" => &mut self.mapping,
            "--mod-index" => &mut self.mod_index,
            _ => return Err(format!("unknown path option: {flag}")),
        };
        if slot.is_some() {
            return Err(format!("duplicate {flag}"));
        }
        *slot = Some(PathBuf::from(path));
        Ok(())
    }
}

fn run_single_file_cmd(cmd: &str, args: &[String]) -> u8 {
    let mut file_path: Option<PathBuf> = None;
    let mut options = FileOptions::default();
    let mut from_ns: Option<i64> = None;
    let mut to_ns: Option<i64> = None;
    let mut thread_role: Option<ThreadRole> = None;
    let mut thread_raw: Option<String> = None;
    let mut event_kind = None;
    let mut metric = HotspotMetric::SelfWeight;
    let mut mode = SymbolDisplayMode::Named;
    let mut target: Option<TargetSymbolFilter> = None;
    let mut limit: usize = 20;
    let mut offset: usize = 0;
    let mut depth: usize = 2;
    let mut buckets: usize = 60;
    let mut frame_id: Option<i64> = None;
    let mut context_frames: usize = 2;
    let mut budget_ms: f64 = 16.6667;
    let mut worst_ratio: Option<f64> = None;
    let mut method_id: Option<u32> = None;
    let mut require_cap: Option<String> = None;

    let mut i = 0;
    while i < args.len() {
        let a = args[i].as_str();
        match a {
            "--json" => {
                i += 1;
            }
            flag @ ("--mapping" | "--mod-index") => {
                if let Err(message) = options.set_path(flag, args.get(i + 1)) {
                    eprintln!("{message}");
                    return EXIT_BAD_ARGS;
                }
                i += 2;
            }
            "--from-ns" => {
                let Some(v) = args.get(i + 1) else {
                    eprintln!("--from-ns requires integer");
                    return EXIT_BAD_ARGS;
                };
                match v.parse::<i64>() {
                    Ok(n) => from_ns = Some(n),
                    Err(_) => {
                        eprintln!("invalid --from-ns: {v}");
                        return EXIT_BAD_ARGS;
                    }
                }
                i += 2;
            }
            "--to-ns" => {
                let Some(v) = args.get(i + 1) else {
                    eprintln!("--to-ns requires integer");
                    return EXIT_BAD_ARGS;
                };
                match v.parse::<i64>() {
                    Ok(n) => to_ns = Some(n),
                    Err(_) => {
                        eprintln!("invalid --to-ns: {v}");
                        return EXIT_BAD_ARGS;
                    }
                }
                i += 2;
            }
            "--thread-role" => {
                let Some(v) = args.get(i + 1) else {
                    eprintln!("--thread-role requires value");
                    return EXIT_BAD_ARGS;
                };
                thread_role = match v.as_str() {
                    "main" => Some(ThreadRole::Main),
                    "render" => Some(ThreadRole::Render),
                    "shared_worker" | "worker" => Some(ThreadRole::SharedWorker),
                    "jvm" => Some(ThreadRole::Jvm),
                    "other" => Some(ThreadRole::Other),
                    _ => {
                        eprintln!("invalid --thread-role: {v}");
                        return EXIT_BAD_ARGS;
                    }
                };
                i += 2;
            }
            "--thread-id" => {
                let Some(v) = args.get(i + 1) else {
                    eprintln!("--thread-id requires value");
                    return EXIT_BAD_ARGS;
                };
                thread_raw = Some(v.clone());
                i += 2;
            }
            "--event" => {
                let Some(v) = args.get(i + 1) else {
                    eprintln!("--event requires value");
                    return EXIT_BAD_ARGS;
                };
                match SampleSource::parse(v) {
                    Some(k) => event_kind = Some(k),
                    None => {
                        eprintln!("unsupported --event: {v}");
                        return EXIT_BAD_ARGS;
                    }
                }
                i += 2;
            }
            "--metric" => {
                let Some(v) = args.get(i + 1) else {
                    eprintln!("--metric requires value");
                    return EXIT_BAD_ARGS;
                };
                metric = match v.as_str() {
                    "self" => HotspotMetric::SelfWeight,
                    "inclusive" => HotspotMetric::InclusiveWeight,
                    _ => {
                        eprintln!("invalid --metric: {v}");
                        return EXIT_BAD_ARGS;
                    }
                };
                i += 2;
            }
            "--mode" => {
                let Some(v) = args.get(i + 1) else {
                    eprintln!("--mode requires value");
                    return EXIT_BAD_ARGS;
                };
                mode = match v.as_str() {
                    "raw" => SymbolDisplayMode::Raw,
                    "named" => SymbolDisplayMode::Named,
                    "both" => SymbolDisplayMode::Both,
                    _ => {
                        eprintln!("invalid --mode: {v}");
                        return EXIT_BAD_ARGS;
                    }
                };
                i += 2;
            }
            "--target" => {
                let Some(v) = args.get(i + 1) else {
                    eprintln!("--target requires value");
                    return EXIT_BAD_ARGS;
                };
                match parse_target_cli(v) {
                    Some(t) => target = Some(t),
                    None => {
                        eprintln!("invalid --target (expected owner.name or owner.name(desc)): {v}");
                        return EXIT_BAD_ARGS;
                    }
                }
                i += 2;
            }
            "--limit" => {
                let Some(v) = args.get(i + 1) else {
                    eprintln!("--limit requires integer");
                    return EXIT_BAD_ARGS;
                };
                match v.parse::<usize>() {
                    Ok(n) => limit = n,
                    Err(_) => {
                        eprintln!("invalid --limit: {v}");
                        return EXIT_BAD_ARGS;
                    }
                }
                i += 2;
            }
            "--offset" => {
                let Some(v) = args.get(i + 1) else {
                    eprintln!("--offset requires integer");
                    return EXIT_BAD_ARGS;
                };
                match v.parse::<usize>() {
                    Ok(n) => offset = n,
                    Err(_) => {
                        eprintln!("invalid --offset: {v}");
                        return EXIT_BAD_ARGS;
                    }
                }
                i += 2;
            }
            "--depth" => {
                let Some(v) = args.get(i + 1) else {
                    eprintln!("--depth requires integer");
                    return EXIT_BAD_ARGS;
                };
                match v.parse::<usize>() {
                    Ok(n) => depth = n,
                    Err(_) => {
                        eprintln!("invalid --depth: {v}");
                        return EXIT_BAD_ARGS;
                    }
                }
                i += 2;
            }
            "--buckets" => {
                let Some(v) = args.get(i + 1) else {
                    eprintln!("--buckets requires integer");
                    return EXIT_BAD_ARGS;
                };
                match v.parse::<usize>() {
                    Ok(n) => buckets = n,
                    Err(_) => {
                        eprintln!("invalid --buckets: {v}");
                        return EXIT_BAD_ARGS;
                    }
                }
                i += 2;
            }
            "--id" => {
                let Some(v) = args.get(i + 1) else {
                    eprintln!("--id requires integer");
                    return EXIT_BAD_ARGS;
                };
                match v.parse::<i64>() {
                    Ok(n) => frame_id = Some(n),
                    Err(_) => {
                        eprintln!("invalid --id: {v}");
                        return EXIT_BAD_ARGS;
                    }
                }
                i += 2;
            }
            "--context" => {
                let Some(v) = args.get(i + 1) else {
                    eprintln!("--context requires integer");
                    return EXIT_BAD_ARGS;
                };
                match v.parse::<usize>() {
                    Ok(n) => context_frames = n,
                    Err(_) => {
                        eprintln!("invalid --context: {v}");
                        return EXIT_BAD_ARGS;
                    }
                }
                i += 2;
            }
            "--budget-ms" => {
                let Some(v) = args.get(i + 1) else {
                    eprintln!("--budget-ms requires number");
                    return EXIT_BAD_ARGS;
                };
                match v.parse::<f64>() {
                    Ok(n) if n.is_finite() && n > 0.0 => budget_ms = n,
                    _ => {
                        eprintln!("invalid --budget-ms: {v}");
                        return EXIT_BAD_ARGS;
                    }
                }
                i += 2;
            }
            "--worst" => {
                let Some(v) = args.get(i + 1) else {
                    eprintln!("--worst requires ratio or percentage");
                    return EXIT_BAD_ARGS;
                };
                let parsed = if let Some(pct) = v.strip_suffix('%') {
                    pct.parse::<f64>().ok().map(|x| x / 100.0)
                } else {
                    v.parse::<f64>().ok()
                };
                match parsed {
                    Some(r) if r.is_finite() && r > 0.0 && r <= 1.0 => worst_ratio = Some(r),
                    _ => {
                        eprintln!("invalid --worst: {v}");
                        return EXIT_BAD_ARGS;
                    }
                }
                i += 2;
            }
            "--method-id" | "--root-method" => {
                let Some(v) = args.get(i + 1) else {
                    eprintln!("{a} requires mN or integer");
                    return EXIT_BAD_ARGS;
                };
                let num = v.strip_prefix('m').unwrap_or(v);
                match num.parse::<u32>() {
                    Ok(id) => method_id = Some(id),
                    Err(_) => {
                        eprintln!("invalid {a}: {v}");
                        return EXIT_BAD_ARGS;
                    }
                }
                i += 2;
            }
            "--require" => {
                let Some(v) = args.get(i + 1) else {
                    eprintln!("--require requires capability name");
                    return EXIT_BAD_ARGS;
                };
                require_cap = Some(v.clone());
                i += 2;
            }
            _ if !a.starts_with('-') && file_path.is_none() => {
                file_path = Some(PathBuf::from(a));
                i += 1;
            }
            other => {
                eprintln!("unknown option: {other}");
                return EXIT_BAD_ARGS;
            }
        }
    }

    let Some(path) = file_path else {
        eprintln!("missing recording path (.jfr.zst, .jfr, .ssojfr)");
        return EXIT_BAD_ARGS;
    };

    let (rec, resolver) = match load_recording(&path, &options) {
        Ok(v) => v,
        Err(code) => return code,
    };

    let event_kind = event_kind.unwrap_or_else(|| rec.default_source());
    let window = match (from_ns, to_ns) {
        (Some(s), Some(e)) if s >= 0 && e > s => Some(TimeWindow { start_ns: s, end_ns: e }),
        (Some(_), Some(_)) => {
            eprintln!("window must satisfy 0 <= --from-ns < --to-ns");
            return EXIT_BAD_ARGS;
        }
        (Some(s), None) => {
            if s < 0 {
                eprintln!("--from-ns must be >= 0");
                return EXIT_BAD_ARGS;
            }
            Some(TimeWindow {
                start_ns: s,
                end_ns: rec.max_time_ns.saturating_add(1).max(s.saturating_add(1)),
            })
        }
        (None, Some(e)) => {
            let start = rec.min_time_ns.max(0);
            if e <= start {
                eprintln!("--to-ns ({e}) must be greater than recording start ({start})");
                return EXIT_BAD_ARGS;
            }
            Some(TimeWindow {
                start_ns: start,
                end_ns: e,
            })
        }
        (None, None) => None,
    };

    let thread_filter = match build_thread_filter(&rec, thread_role, thread_raw.as_deref()) {
        Ok(tf) => tf,
        Err(code) => return code,
    };

    let (output, coverage): (Value, Coverage) = match cmd {
        "summary" => {
            let resp = execute_summary("r1", "v1", &rec, window);
            let cov = resp.capabilities.hotspots;
            (serde_json::to_value(&resp).unwrap(), cov)
        }
        "hotspots" => {
            let resp = execute_hotspots(
                "r1",
                "v1",
                &rec,
                &resolver,
                mode,
                window,
                thread_filter.as_ref(),
                event_kind,
                metric,
                target.as_ref(),
                offset,
                limit,
            );
            let cov = resp.coverage;
            (serde_json::to_value(&resp).unwrap(), cov)
        }
        "call-tree" | "callers" => {
            let resp = execute_call_tree(
                &rec,
                &resolver,
                mode,
                window,
                thread_filter.as_ref(),
                event_kind,
                method_id,
                cmd == "callers",
                depth,
                limit,
            );
            let cov = resp.coverage;
            (serde_json::to_value(&resp).unwrap(), cov)
        }
        "timeline" => {
            let resp = execute_timeline(&rec, window, buckets, thread_filter.as_ref(), event_kind);
            let cov = resp.coverage;
            (serde_json::to_value(&resp).unwrap(), cov)
        }
        "frames" => {
            let resp = execute_find_slow_frames(&rec, window, budget_ms, worst_ratio, limit);
            let cov = resp.coverage;
            (serde_json::to_value(&resp).unwrap(), cov)
        }
        "frame" => {
            let Some(fid) = frame_id else {
                eprintln!("frame subcommand requires --id <frameId>");
                return EXIT_BAD_ARGS;
            };
            let resp = inspect_frame(&rec, fid, context_frames);
            let cov = resp.coverage;
            (serde_json::to_value(&resp).unwrap(), cov)
        }
        "waits" => {
            let tid = thread_filter.as_ref().and_then(|s| s.iter().copied().min());
            let resp = execute_analyze_waits(&rec, window, tid);
            let cov = resp.coverage;
            (serde_json::to_value(&resp).unwrap(), cov)
        }
        "render-stats" => {
            let resp = execute_render_stats(&rec, window);
            let cov = resp.coverage;
            (serde_json::to_value(&resp).unwrap(), cov)
        }
        "worker-stats" => {
            let resp = execute_worker_stats(&rec, window);
            let cov = resp.coverage;
            (serde_json::to_value(&resp).unwrap(), cov)
        }
        "stages" => {
            let resp = execute_stages(&rec, window);
            let cov = resp.coverage;
            (serde_json::to_value(&resp).unwrap(), cov)
        }
        "memory-stats" => {
            let resp = execute_memory_stats(&rec, window);
            let cov = resp.coverage;
            (serde_json::to_value(&resp).unwrap(), cov)
        }
        "system-stats" => {
            let resp = execute_system_stats(&rec, window);
            let cov = resp.coverage;
            (serde_json::to_value(&resp).unwrap(), cov)
        }
        "attribution" => {
            let resp = execute_attribution(
                &rec,
                &resolver,
                mode,
                window,
                thread_filter.as_ref(),
                event_kind,
                metric,
            );
            let cov = resp.coverage;
            (serde_json::to_value(&resp).unwrap(), cov)
        }
        "resolve-symbol" => {
            let Some(mid) = method_id else {
                eprintln!("resolve-symbol requires --method-id mN");
                return EXIT_BAD_ARGS;
            };
            let sym = resolver.resolve(&rec, mid, mode);
            (
                json!({ "methodId": format!("m{mid}"), "symbol": sym }),
                Coverage::Complete,
            )
        }
        _ => unreachable!(),
    };

    println!("{}", serde_json::to_string_pretty(&output).unwrap());

    if let Some(req) = require_cap {
        let caps = recording_capabilities(&rec);
        let cap_cov = match req.as_str() {
            "frames" => caps.frames,
            "waits" => caps.waits,
            "render" => caps.render_stats,
            "worker" => caps.worker_stats,
            "hotspots" => caps.hotspots,
            "gc" => caps.gc,
            "system" => caps.system_stats,
            "load" => {
                if rec.spans.iter().any(|s| s.kind == SpanKind::SsoLoadStage) {
                    Coverage::Complete
                } else {
                    Coverage::Unavailable
                }
            }
            "save" => {
                if rec.spans.iter().any(|s| s.kind == SpanKind::SsoSaveStage) {
                    Coverage::Complete
                } else {
                    Coverage::Unavailable
                }
            }
            other => {
                eprintln!("unknown --require capability: {other}");
                return EXIT_BAD_ARGS;
            }
        };
        if cap_cov == Coverage::Unavailable || coverage == Coverage::Unavailable {
            eprintln!("required evidence '{req}' is unavailable");
            return EXIT_MISSING_EVIDENCE;
        }
    }
    EXIT_OK
}

fn run_diff(args: &[String]) -> u8 {
    let mut files: Vec<PathBuf> = Vec::new();
    let mut options = FileOptions::default();
    let mut event_kind = None;
    let mut metric = HotspotMetric::SelfWeight;
    let mut group_sub = false;
    let mut limit: usize = 20;
    let mut i = 0;
    while i < args.len() {
        match args[i].as_str() {
            "--json" => i += 1,
            flag @ ("--mapping" | "--mod-index") => {
                if let Err(message) = options.set_path(flag, args.get(i + 1)) {
                    eprintln!("{message}");
                    return EXIT_BAD_ARGS;
                }
                i += 2;
            }
            "--event" => {
                let Some(v) = args.get(i + 1) else {
                    eprintln!("--event requires value");
                    return EXIT_BAD_ARGS;
                };
                match SampleSource::parse(v) {
                    Some(k) => event_kind = Some(k),
                    None => {
                        eprintln!("unsupported --event: {v}");
                        return EXIT_BAD_ARGS;
                    }
                }
                i += 2;
            }
            "--metric" => {
                let Some(v) = args.get(i + 1) else {
                    eprintln!("--metric requires value");
                    return EXIT_BAD_ARGS;
                };
                metric = match v.as_str() {
                    "self" => HotspotMetric::SelfWeight,
                    "inclusive" => HotspotMetric::InclusiveWeight,
                    _ => {
                        eprintln!("invalid --metric: {v}");
                        return EXIT_BAD_ARGS;
                    }
                };
                i += 2;
            }
            "--group-by" => {
                let Some(v) = args.get(i + 1) else {
                    eprintln!("--group-by requires value");
                    return EXIT_BAD_ARGS;
                };
                group_sub = match v.as_str() {
                    "subsystem" => true,
                    "method" => false,
                    _ => {
                        eprintln!("invalid --group-by: {v}");
                        return EXIT_BAD_ARGS;
                    }
                };
                i += 2;
            }
            "--limit" => {
                let Some(v) = args.get(i + 1) else {
                    eprintln!("--limit requires integer");
                    return EXIT_BAD_ARGS;
                };
                match v.parse::<usize>() {
                    Ok(n) => limit = n,
                    Err(_) => {
                        eprintln!("invalid --limit: {v}");
                        return EXIT_BAD_ARGS;
                    }
                }
                i += 2;
            }
            a if !a.starts_with('-') => {
                files.push(PathBuf::from(a));
                i += 1;
            }
            other => {
                eprintln!("unknown diff option: {other}");
                return EXIT_BAD_ARGS;
            }
        }
    }
    if files.len() != 2 {
        eprintln!("diff requires exactly two files: <before.jfr> <after.jfr>");
        return EXIT_BAD_ARGS;
    }
    let (b_rec, b_res) = match load_recording(&files[0], &options) {
        Ok(v) => v,
        Err(c) => return c,
    };
    let (a_rec, a_res) = match load_recording(&files[1], &options) {
        Ok(v) => v,
        Err(c) => return c,
    };
    let event_kind = event_kind.unwrap_or_else(|| b_rec.default_source());
    let diff = execute_compare(
        &b_rec,
        &a_rec,
        &b_res,
        &a_res,
        SymbolDisplayMode::Named,
        None,
        None,
        None,
        None,
        event_kind,
        metric,
        group_sub,
        limit,
    );
    println!("{}", serde_json::to_string_pretty(&diff).unwrap());
    EXIT_OK
}

fn load_mod_index(rec: &mut Recording, path: &Path) -> Result<(), String> {
    let metadata = std::fs::metadata(path).map_err(|e| format!("cannot access index: {e}"))?;
    if !metadata.is_file() {
        return Err("the mod index must be a regular file".into());
    }
    let file = File::open(path).map_err(|e| format!("cannot open index: {e}"))?;
    let entries = serde_json::from_reader(BufReader::new(file))
        .map_err(|e| format!("invalid mod index JSON: {e}"))?;
    rec.apply_mod_index(entries)
}

fn load_recording(
    path: &Path,
    options: &FileOptions,
) -> Result<(Recording, StarsectorResolver), u8> {
    let mapping = if let Some(mp) = &options.mapping {
        let bytes = std::fs::read(mp).map_err(|e| {
            eprintln!("failed to read mapping {}: {e}", mp.display());
            EXIT_IO_OR_PARSE
        })?;
        Some(TinyMapping::from_bytes(&bytes).map_err(|e| {
            eprintln!("failed to parse mapping: {e}");
            EXIT_IO_OR_PARSE
        })?)
    } else {
        None
    };

    let file = File::open(path).map_err(|e| {
        eprintln!("failed to open {}: {e}", path.display());
        EXIT_IO_OR_PARSE
    })?;
    let mut reader = BufReader::new(file);
    let label = path
        .file_name()
        .and_then(|s| s.to_str())
        .unwrap_or("recording.jfr");
    let mut rec = decode_reader(&mut reader, label, DecodeBudget::default()).map_err(|e| {
        eprintln!("failed to decode JFR: {e}");
        match e {
            DecodeError::ResourceLimit { .. } => EXIT_RESOURCE_LIMIT,
            _ => EXIT_IO_OR_PARSE,
        }
    })?;
    if let Some(path) = &options.mod_index {
        load_mod_index(&mut rec, path).map_err(|e| {
            eprintln!("failed to load mod index {}: {e}", path.display());
            EXIT_IO_OR_PARSE
        })?;
    }
    let resolver = StarsectorResolver::for_recording(&rec, mapping);
    Ok((rec, resolver))
}

fn build_thread_filter(
    rec: &Recording,
    role: Option<ThreadRole>,
    raw: Option<&str>,
) -> Result<Option<HashSet<ThreadId>>, u8> {
    let mut set = HashSet::new();
    let mut active = false;
    if let Some(r) = role {
        active = true;
        set.extend(threads_by_role(rec, r));
    }
    if let Some(s) = raw {
        active = true;
        if let Some(rest) = s.strip_prefix('t') {
            let tid = rest.parse::<ThreadId>().map_err(|_| {
                eprintln!("invalid --thread-id: {s}");
                EXIT_BAD_ARGS
            })?;
            set.insert(tid);
        } else if let Ok(java_tid) = s.parse::<i64>() {
            if let Some(tid) = rec.find_thread_by_java_id(java_tid) {
                set.insert(tid);
            }
        } else {
            eprintln!("invalid --thread-id (expected tN or integer Java thread id): {s}");
            return Err(EXIT_BAD_ARGS);
        }
    }
    Ok(active.then_some(set))
}

fn parse_target_cli(raw: &str) -> Option<TargetSymbolFilter> {
    let (before_desc, descriptor) = if let Some(paren) = raw.find('(') {
        (&raw[..paren], raw[paren..].to_owned())
    } else {
        (raw, String::new())
    };
    let dot = before_desc.rfind('.')?;
    let owner = before_desc[..dot].replace('.', "/");
    let name = before_desc[dot + 1..].to_owned();
    if owner.is_empty() || name.is_empty() {
        return None;
    }
    Some(TargetSymbolFilter {
        owner,
        name,
        descriptor,
    })
}

fn print_usage() {
    eprintln!(
        "sso-profile {} - SSOptimizer JFR Profiler CLI & MCP stdio server\n\
Usage:\n  \
  sso-profile summary <file.jfr> [--mapping <tiny>] [--from-ns N] [--to-ns N] [--json]\n  \
  sso-profile hotspots <file.jfr> [--thread-role ROLE] [--thread-id ID] [--event TYPE] [--metric self|inclusive] [--target SYM] [--limit N] [--json]\n  \
  sso-profile call-tree|callers <file.jfr> [--event TYPE] [--root-method mN] [--depth N] [--limit N] [--json]\n  \
  sso-profile resolve-symbol <file.jfr> --method-id mN [--json]\n  \
  sso-profile timeline <file.jfr> [--event TYPE] [--buckets N] [--json]\n  \
  sso-profile frames <file.jfr> [--worst 1%] [--budget-ms 16.67] [--limit N] [--require frames] [--json]\n  \
  sso-profile frame <file.jfr> --id <frameId> [--context 2] [--json]\n  \
  sso-profile waits <file.jfr> [--thread-role ROLE] [--thread-id ID] [--json]\n  \
  sso-profile render-stats|worker-stats|stages|memory-stats|system-stats <file.jfr> [--json]\n  \
  sso-profile attribution <file.jfr> [--event TYPE] [--json]\n  \
  sso-profile diff <before.jfr> <after.jfr> [--event TYPE] [--group-by method|subsystem] [--limit N] [--json]\n  \
  TYPE: summary.sampleSources[].eventType (default: first source)\n  \
  sso-profile query --input alias=file.jfr [--mod-index alias=mods.json] --request req.json\n  \
  sso-profile mcp --input alias=file.jfr [--mapping alias=file.tiny.gz] [--mod-index alias=mods.json]\n\n\
Recording inputs: .jfr.zst (standard Zstd), .jfr or .ssojfr (experimental).\n\
SSO class origins load automatically. For recordings without sso.ModClass, file commands accept --mod-index <mods.json>.\n\
For query and mcp, repeat --mod-index <input-alias>=<mods.json> for each indexed input.",
        env!("CARGO_PKG_VERSION")
    );
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn index_is_bound_by_input_alias_regardless_of_declaration_order() {
        let args = [
            "--mod-index",
            "alpha=mods=v1.json",
            "--input",
            "beta=b.jfr",
            "--mapping",
            "tiny=symbols.tiny",
            "--input",
            "alpha=a.jfr",
        ]
        .map(str::to_owned);
        for cmd in ["query", "mcp"] {
            let options = parse_server_options(cmd, &args).unwrap();
            assert_eq!(options.input_order, ["beta", "alpha"]);
            assert_eq!(options.default_mapping.as_deref(), Some("tiny"));
            assert_eq!(
                options.mod_indices,
                BTreeMap::from([("alpha".into(), PathBuf::from("mods=v1.json"))])
            );
        }
    }

    #[test]
    fn invalid_or_ambiguous_aliases_are_rejected_before_loading() {
        for args in [
            "--input rec=run.jfr --mod-index orphan=mods.json",
            "--mapping rec=map.tiny --mod-index rec=mods.json",
            "--input rec=run.jfr --mod-index rec=one.json --mod-index rec=two.json",
            "--input rec=a.jfr --input rec=b.jfr --mod-index rec=mods.json",
            "--input rec=run.jfr --mod-index mods.json",
            "--input rec=run.jfr --mod-index rec=",
            "--input rec=run.jfr --mod-index =mods.json",
        ] {
            let args: Vec<_> = args.split_whitespace().map(str::to_owned).collect();
            for cmd in ["query", "mcp"] {
                assert!(parse_server_options(cmd, &args).is_err());
            }
        }
    }
}
