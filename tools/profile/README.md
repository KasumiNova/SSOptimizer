# SSOptimizer JFR Profiler (`tools/profile`)

面向 Starsector 与 SSOptimizer 的专用离线 JFR 性能分析器，与主 Gradle 构建完全解耦，由同一份 Rust 核心驱动原生 CLI、MCP stdio 与浏览器 Web/WASM 前端。

## 目录结构

- `crates/core`：列式索引、时间窗口统计、采样热点、调用树、帧时间与 1%/0.1% Low、等待互斥拆解、GC 并集与录制对比。
- `crates/jfr`：基于 `jfr 0.1.0` 的单 Chunk 流式 JFR 解码器与预算守卫。
- `crates/starsector`：Tiny v2 映射读取（兼容 `JvmMemberNames` 非法名别名）、三维语义归类、可信模组归属与跨帧反压因果链分析。
- `crates/cli`：`sso-profile` 原生 CLI 与 MCP `2025-11-25` stdio 服务器。
- `crates/wasm`：面向浏览器 Web Worker 的 `wasm-bindgen` 多录制工作区。
- `web/`：Vite + React + TypeScript 静态前端（纯本地分析、不上传文件、内置中英双语与离线 PWA）。

## 原生 CLI 与 MCP stdio

```bash
cd tools/profile
cargo build --release -p sso-profile-cli

# 常用 CLI 子命令
./target/release/sso-profile summary recording.jfr
./target/release/sso-profile hotspots recording.jfr --thread-role main --metric inclusive --limit 20
./target/release/sso-profile frames recording.jfr --worst 1% --require frames
./target/release/sso-profile frame recording.jfr --id 42 --context 2
./target/release/sso-profile waits recording.jfr --thread-role main
./target/release/sso-profile render-stats recording.jfr
./target/release/sso-profile worker-stats recording.jfr
./target/release/sso-profile stages recording.jfr
./target/release/sso-profile attribution recording.jfr
./target/release/sso-profile diff before.jfr after.jfr --group-by subsystem

# 启动 MCP stdio 服务（严格白名单别名）
./target/release/sso-profile mcp \
  --input before=/path/to/before.jfr \
  --input after=/path/to/after.jfr \
  --mapping rc8=../../mappings/windows-rc8-subset.tiny.gz
```

## Web 前端本地构建

前置条件：Rust `wasm32-unknown-unknown` target、`wasm-bindgen-cli 0.2.100`、Node.js 与 `pnpm`。

```bash
cd tools/profile/web
pnpm install
pnpm run build:wasm
mkdir -p public/mappings && cp ../../../mappings/*-subset.tiny.gz public/mappings/
pnpm run typecheck
pnpm run build
```

如需验证 GitHub Pages 子路径部署，设置环境变量 `VITE_BASE_PATH=/SSOptimizer/profile/` 后运行 `pnpm run build`。
