# SSOptimizer 展示页

[项目介绍](https://kasuminova.github.io/SSOptimizer/showcase/) · [版本更新日志](https://kasuminova.github.io/SSOptimizer/showcase/#changelog) · [逐机曲线](https://kasuminova.github.io/SSOptimizer/showcase/#full) · [双平台对照](https://kasuminova.github.io/SSOptimizer/showcase/#compare) · [测试条件与模组](https://kasuminova.github.io/SSOptimizer/showcase/#mods)

论坛内嵌页和独立页面共用一个静态入口。仅独立打开时显示两个下载按钮及「GitHub 发行版」。所有指向 GitHub Releases 的入口均放在 `<template data-standalone>` 中，内嵌或禁用脚本时不会启用。论坛无需添加参数，首屏主按钮自动变为「安装指南」。两种模式均可直接阅读和分享版本更新日志。

下载按钮指向 GitHub 的最新正式发行包。实测区使用采集当时的 SSO 版本，当前数据来自 2027 年 1 月 2 日的 0.9.11 BC7 双工作站测试（i9-13900HX (Q1HY) + RX 7600 XT 与 Ryzen 9 9950X + RX 7900 XT）。

## 开发与验证

使用 Node.js 26 和 pnpm 12。在仓库根目录执行以下命令。

```bash
cd tools/showcase
pnpm install --frozen-lockfile
pnpm run dev
```

默认入口为 [localhost:4321/SSOptimizer/showcase/](http://localhost:4321/SSOptimizer/showcase/)。部署到其他目录时，在开发、构建、预览和测试阶段设定相同的 `SHOWCASE_BASE`，例如 `/SSOptimizer/showcase/`。路径以斜杠开头和结尾。

```bash
node --test tests/changelog.test.mjs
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

## 维护版本更新日志

项目根目录的 [CHANGELOG.md](../../CHANGELOG.md) 是展示页和 SSO 发行说明的共同来源。按发布时间倒序排列，日期用北京时间。每个版本用二级标题标明完整标签与日期，正文先写一行摘要，再逐行列出分类和面向玩家的变化。摘要和分类后的文字使用纯文本。

```markdown
## v0.9.8 - 2027-01-01

分别查看逻辑线程和渲染线程的空闲率

- **性能显示** 帧率旁新增 Logic Idle 和 Render Idle，可对照两个线程的空闲率。
```

1. 准备中的内容可以集中放在顶部的 `## 未发布` 下。打标签前，将这个标题换成正式标签与日期，一并提交。预发行标签保留完整后缀，例如 `v1.0.0-rc1`。
2. 在仓库根目录执行 `node tools/showcase/release-notes.mjs v0.9.8` 可预览对应标签的 Markdown。命令只依赖 Node.js，找不到精确匹配的版本时退出码为 2，格式错误会报错。
3. [Release 工作流](../../.github/workflows/release.yml) 创建新发行版时将对应正文放在 GitHub 自动生成的贡献记录之前。未收录的标签会产生通知，仍使用 GitHub 的自动说明。重传已有发行版的附件时保留原说明。
4. 确认发行成功后运行 Pages 工作流。展示页在构建时读取 Markdown，不查询 GitHub API，也不展示「未发布」区。首屏「更新日志」按钮和日志中的「最新」标记都取首个正式版，跳过预发行标签。默认显示最近三版并确保当前正式版可见，可通过 `#changelog` 或 `#v0.9.8` 直接分享。

## 更新多平台实测

普通构建直接使用 `src/data/` 下的四份公开 JSON，无需游戏安装、原始测试目录或 Python。更新一批数据时，在仓库根目录执行导入脚本，通过 2 到 3 个 `--device 标签=目录` 参数指定设备报告（最后一台设备作为首屏默认展示平台）。`--before` 指向停用冲突模组前的初测报告，用来找回原始模组名称和版本。

```bash
python3 tools/showcase/import_bench.py --version 0.9.11 \
  --before .dev/bench-results/bench_091_workstation_20261229_170126/vanilla/warm/sectorbench-report.json \
  --device 中端工作站=.dev/bench-results/bench_0911_mclans_desktop_20270102_034059 \
  --device 旗舰工作站=.dev/bench-results/bench_0911_workstation_20270102_010725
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
