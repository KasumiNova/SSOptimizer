# 基准报告与宣传长图

在仓库根目录执行 `chart`，直接读取已有跑分结果。导出不启动游戏，也不会重新跑分。可以把另一台设备的完整结果目录复制到出图机器上。

## 双设备宣传长图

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

把示例中的两个目录换成实际跑分目录。默认输出到台式机结果目录，三个文件共用前缀 `benchmark-<版本>-dual`。

| 文件 | 用途 |
| --- | --- |
| `.png` | 无损长图，默认宽 2160 像素 |
| `.jpg` | 发布版，质量 94，宽度不超过 1440 像素 |
| `.html` | 本地离线预览，内嵌图标、背景、Rubik 和测量数据 |

每份结果需要 `report.json`，以及各参测组的 `<组名>/warm/frametimes.csv` 和 `<组名>/warm/sectorbench-report.json`。两边都需要 `vanilla` 和 `sso_bc`，用于首屏同机对比。其他方案按组名对齐，未测项目显示为「—」。请使用同一游戏版本、分辨率、固定规模 SectorBench 任务和 DP 设置。模组数量可以不同。导出会检查采样有效性、帧数、采样时长和原始记录与总报告的一致性。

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
- `--title-suffix <文字>` 指定单设备报告副标题或双设备海报标题。
- `--width` 与 `--scale` 的乘积决定 PNG 像素宽度。双设备默认 1080 × 2，单设备默认 1440 × 2，图片高度由内容决定。

模板与字体位于 `tools/bench/chart/`。运行 `python -m unittest discover -s tools/bench/src/test -v` 验证数据解析和计算。
