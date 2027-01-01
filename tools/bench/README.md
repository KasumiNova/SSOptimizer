# 基准报告与宣传长图

在仓库根目录执行 `chart`，直接读取已有跑分结果。导出不启动游戏，也不会重新跑分。可以把另一台设备的完整结果目录复制到出图机器上。

## 双平台与三平台宣传图

按首图从左到右的顺序传入两到三份报告。每个 `--device` 对应一个平台，标签可以区分同一台笔记本上的两种显卡。

```bash
tools/bench/bench.sh chart \
  --device 笔记本核显=tools/bench/results/intel \
  --device 笔记本独显=tools/bench/results/nvidia \
  --device 台式工作站=tools/bench/results/workstation \
  --sso-version 0.9.1 \
  --out-png tools/bench/results/benchmark-0.9.1-triple.png
```

仅比较笔记本和台式机时也可用一对具名参数。

```bash
tools/bench/bench.sh chart \
  --laptop-dir tools/bench/results/laptop \
  --desktop-dir tools/bench/results/desktop \
  --sso-version 0.6.0
```

Windows PowerShell 使用同一组参数。

```powershell
.\tools\bench\bench.ps1 chart --laptop-dir .\tools\bench\results\laptop --desktop-dir .\tools\bench\results\desktop --sso-version 0.6.0
```

将示例目录换成实际跑分目录。默认输出到最后一份报告的目录，文件共用前缀 `benchmark-<版本>-dual` 或 `benchmark-<版本>-multi3`。

| 文件 | 用途 |
| --- | --- |
| `-overview.png` | 可单独分享的首图，含实测帧率、趋势、同平台倍率和战斗推进速度 |
| `.png` | 无损长图，双平台默认宽 2160 像素，三平台 2400 像素 |
| `.jpg` | 发布版，质量 94，宽度不超过 1440 像素 |
| `.html` | 本地离线预览，内嵌图标、背景、Rubik 和测量数据 |

每份结果需要 `report.json`，以及各完赛组的 `<组名>/warm/frametimes.csv` 和 `<组名>/warm/sectorbench-report.json`。各平台都需要 `vanilla` 与 `sso_bc` 两项，SSO BC7 必须在指定显卡上完赛。请使用同一游戏版本、分辨率、固定规模 SectorBench 任务和 DP 设置。模组数量可以不同。导出会检查采样有效性、帧数、采样时长和原始记录与总报告的一致性。

- 首图大字为 SSO BC7 的实测值。对照取同平台其他优化方案中平均帧率最高的一组，以及保留基础模组的无优化基线。战斗推进速度沿用这两组对照。趋势图按各平台独立缩放。
- 综合战斗指数是本图的自定义指标，计算为 `avgFps × simSeconds / wallSeconds`。指数对比单独按得分选出最高的其他优化方案。倍率按报告数值计算后再舍入，不能将指数倍率解读为帧率倍率。
- 未测项目显示为「—」。未完赛项目保留原因，不折算为零或更换基线。实际显卡不符的记录仅在明细表标注，排除在该平台曲线、指数、启动排名及倍率之外。
- 战斗推进速度取自 SectorBench。每现实分钟推进的战斗秒数按 `60 × simSeconds / wallSeconds` 计算，避免从已舍入的百分比反推。
- 帧率曲线统计滑动窗口内完成的帧数，每半秒取一点。采样至少 180 秒时窗口为 3 秒，否则为 1 秒。
- 首次等待计入冷启动和必要的离线预处理。SSO BC7 的后台烘焙单列，二次启动使用已有缓存。
- 显存根据采集来源标注。SectorBench 的驱动读数只反映开局和结束时的占用，不能当作进程全程峰值。

## 单设备交互报告

```bash
tools/bench/bench.sh chart --report-dir tools/bench/results/desktop
```

生成同名 HTML、PNG 长图和 `-overview.png` 首屏图。HTML 支持切换配置、筛选帧率曲线和查看详细指标。也可直接调用 `python tools/bench/render_benchmark_chart.py`，参数与 `chart` 相同。

## 环境与输出选项

出图需要 Python 3.9+、Node.js 18+、Chrome 和中文字体。无需安装 npm 包或第三方 Python 库。Linux 默认调用 `google-chrome-stable`，Windows 默认使用 `%ProgramFiles%\Google\Chrome\Application\chrome.exe`。安装路径不同时，将环境变量 `CHROME_BIN` 设为浏览器可执行文件的路径。

- `--out-png <路径.png>` 指定输出目录和文件名前缀，其他文件随之生成。再次执行会更新同名文件。
- `--sso-version <版本>` 指定本轮测试版本。默认读取当前仓库版本，重绘历史数据时请显式传入当时的版本。
- `--title-suffix <文字>` 指定单设备报告副标题或多平台海报标题。
- `--width` 与 `--scale` 的乘积决定 PNG 像素宽度。双平台默认 1080 × 2，三平台默认 1200 × 2，单设备默认 1440 × 2，图片高度由内容决定。

模板与字体位于 `tools/bench/chart/`。运行 `python -m unittest discover -s tools/bench/src/test -v` 验证数据解析和计算。

## 增量复测与分目标 Java

`bench.sh` / `bench.ps1` 支持在已有隔离基准目录和基线报告的基础上只重跑部分目标：

- `--refresh-targets`：仅热更新本次 `--targets` 对应的程序包，保留已有基础模组与离线缓存。
- `--java-override <目标>=<Java路径或JDK目录>`：为特定目标单独指定 Java 运行时（Java 21/22 使用 ZGC 时自动附加 `-XX:+ZGenerational`，Windows 双显卡模式会同步写入对应显卡偏好）。例如 `ct_fr_vopt_hn` 需要 Java 21 以启用 Combat Turbo 的 6 核并行 AI。
- `--base-report <历史报告目录>`：从已有完整报告继承未重跑目标的原始数据并合并输出到 `--out-dir`（校验场景、分辨率与排除模组集一致，不修改原报告）。

```bash
tools/bench/bench.sh run \
  --bench-dir /path/to/bench_game \
  --targets ct_fr_vopt_hn sso_bc \
  --refresh-targets \
  --java-override ct_fr_vopt_hn=/usr/lib/jvm/java-21-openjdk/bin/java \
  --base-report /path/to/base_report \
  --out-dir /path/to/new_report
```
