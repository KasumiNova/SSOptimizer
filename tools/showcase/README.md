# SSOptimizer 展示页

[项目介绍](https://kasuminova.github.io/SSOptimizer/showcase/) · [逐机曲线](https://kasuminova.github.io/SSOptimizer/showcase/#full) · [三平台对照](https://kasuminova.github.io/SSOptimizer/showcase/#compare) · [测试条件与模组](https://kasuminova.github.io/SSOptimizer/showcase/#mods)

论坛内嵌页和独立页面共用一个静态入口。仅独立打开时显示两个下载按钮及「更新记录」。所有指向 GitHub Releases 的入口均放在 `<template data-standalone>` 中，内嵌或禁用脚本时不会启用。论坛无需添加参数，首屏主按钮自动变为「安装指南」。

下载按钮指向 GitHub 的最新正式发行包。实测区使用采集当时的 SSO 版本，当前数据来自 2026 年 12 月 29 日的 0.9.1 BC7 测试。

## 开发与验证

使用 Node.js 26 和 pnpm 12。在仓库根目录执行以下命令。

```bash
cd tools/showcase
pnpm install --frozen-lockfile
pnpm run dev
```

默认入口为 [localhost:4321/SSOptimizer/showcase/](http://localhost:4321/SSOptimizer/showcase/)。部署到其他目录时，在开发、构建、预览和测试阶段设定相同的 `SHOWCASE_BASE`，例如 `/SSOptimizer/showcase/`。路径以斜杠开头和结尾。

```bash
pnpm run check
pnpm run build
pnpm exec playwright install --only-shell chromium
pnpm run test:browser
pnpm run preview
```

浏览器测试在 5197 端口提供刚刚生成的 `dist/`。修改代码后先重新构建。测试覆盖首屏资源、对照组、交互曲线、模组检索、动效开关、平台安装步骤、窄屏布局以及带论坛沙盒权限的跨源 iframe。需要覆盖三种引擎时，执行以下命令。

```bash
pnpm exec playwright install chromium firefox webkit
pnpm exec playwright test
```

## 页面结构

- Astro 在构建时生成正文、导航、安装步骤和三台设备的概览图。Rubik 字体和授权文件复用 `../bench/chart/`，站标复用 `../../docs/assets/logo-64.png`。所有资源随站点打包。
- `src/art/` 在 Web Worker 中按显示尺寸生成行星、星环和星云。主线程只合成轨道、微粒、卫星和视差。离屏、标签页隐藏或打开横评时暂停连续绘制。首屏按钮可控制持续动效，默认遵循系统的减少动态效果设置。
- `src/components/` 包含分区内容、四组 SVG 插画以及可逐帧查看的帧耗时示例。该示例截取工作站测量窗口中最慢帧前后的真实记录。分析自己的 JFR 请使用独立的 [SSO Profiler](../profile/README.md)。
- `src/report/` 只在访问完整横评时加载 Preact、横评样式与明细数据。移动指针可预览，点击或拖动可固定读数，方向键逐点调整。设备可直接分享为 `#full`、`#full-rtx-3060-laptop`、`#full-iris-xe`。
- `src/links.ts` 统一维护下载、论坛、交流群、仓库和分析器链接。

## 更新三平台实测

普通构建直接使用 `src/data/` 下的四份公开 JSON，无需游戏安装、原始测试目录或 Python。更新一批数据时，在仓库根目录执行导入脚本。三个正式报告目录依次为笔记本核显、笔记本独显和工作站。`--before` 指向停用冲突模组前的初测报告，用来找回原始模组名称和版本。

```bash
python3 tools/showcase/import_bench.py --version 0.9.1 \
  --before .dev/bench-results/bench_091_workstation_20261229_170126/vanilla/warm/sectorbench-report.json \
  .dev/bench_intel_20261229_193425 \
  .dev/bench_nvidia_20261229_183322 \
  .dev/bench-results/bench_091_workstation_20261229_173033
```

导入与[宣传图工具](../bench/README.md)共用 `read_multi_results`。脚本检查游戏版本、分辨率、战斗场景、采样窗口、模组清单和指纹。每份正式报告需包含 `report.json`、SSO BC7 组的 `warm/sectorbench-report.json` 和各完赛组的逐帧 CSV。

| 文件 | 内容 |
| --- | --- |
| `bench.json` | 设备、测试条件、各组指标与未完赛标记 |
| `traces.json` | 每半秒记录一次的滑动窗口帧数。除以窗口秒数得到 FPS |
| `frames.json` | 工作站 SSO BC7 组的连续 81 帧及起始帧号 |
| `mods.json` | 模组清单指纹，以及启用、停用模组的名称、ID 和版本 |

首页各设备曲线独立缩放。切换到「最快的其他方案」后，以同机平均帧率最高的其他优化方案为对照，战斗推进速度也取该方案。三平台对照表则按当前所选指标分别比较。异卡数据只在对应设备明细中列出，未完赛组没有倍率。倍率使用展示舍入前的原始数值。

更新数据后，请核对版本、显卡、停用原因、未完赛说明和各组配置，更新测试期望值及根 README 的对照表，再执行检查与浏览器测试。不要将原始报告、日志或游戏目录打包到站点。

## 发布

[Showcase CI](../../.github/workflows/showcase-ci.yml) 单独验证构建和 Chromium 交互。[Profiler Release & Pages](../../.github/workflows/profiler-release.yml) 在手动触发或推送 Profiler 版本标签时分别构建两个前端，合并 `/showcase/` 和 `/profile/` 后发布。根入口继续跳转至 Profiler。单独更新网页时手动运行该工作流即可，无需创建发布标签。

论坛保留原入口地址。嵌入容器需要允许脚本和同源资源，外部链接使用新窗口。仓库 `docs/showcase/` 中的三张历史宣传图仍供 GitHub README 使用，网页构建不读取这些图片。
