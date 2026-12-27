# P0 Rust JFR 解析库探针报告与选型定案

**测试日期**：2026-12-27  
**测试环境**：Linux x86_64，OpenJDK 25.0.5.1，Rust 1.91.1（`x86_64-unknown-linux-gnu` 与 `wasm32-unknown-unknown`）  
**对照基线**：OpenJDK 25 `jdk.jfr.consumer.RecordingFile`

## 1. 测试样本与 JDK 25 黄金基线

| 样本 | 大小 | Chunks | 时钟频率 | 总事件数 | 关键验证特征 |
| --- | ---: | ---: | ---: | ---: | --- |
| `manual_campaign_20261227_130041.jfr` | 1,425,709 B | 1 | 2.5 GHz（Windows） | 18,889 | 异频时钟换算、Windows `obf` 关键字描述符（`util/A/new`） |
| `startup_20261227_070951.jfr` | 2,460,636 B | 1 | 1.0 GHz（Linux） | 22,928 | 1,259 个线程含大量匿名虚拟线程 |
| `combat_20261227_205645.jfr` | 29,050,380 B | 3 | 1.0 GHz（Linux） | 684,122 | 多 Chunk、W1 `308/2985`、W2 `710/3661` |
| `synth_custom.jfr`（JDK 25 合成） | 127,470 B | 1 | 1.0 GHz（Linux） | 含自定义事件 | 自定义 `sso.Frame` / `flare2d.Stats` 与 `jdk.ThreadPark` / `ObjectAllocationSample` / `GCPhasePause` |

## 2. 候选解析库对比矩阵（29 MiB 战斗样本，Release 模式）

| 候选方案 | 许可证 | 外部依赖 | `wasm32` 编译 | 总事件 / W1 / W2 / Top3 准确性 | 耗时 | 峰值内存（VmHWM / 线性内存） | 损坏与截断容错 |
| --- | --- | --- | --- | --- | ---: | ---: | --- |
| `jfrview 0.2.0`（旧试验基线） | MIT | 多 | 通过 | 仅样本栈，缺时间与自定义事件 | 3,134 ms | 909.5 MiB | 有限 |
| `jfrs 0.2.5` | Apache-2.0 | `serde`, `rustc-hash` | 通过 | 与 JDK 25 100% 一致 | 523.9 ms | 159.90 MiB | 返回 `Err` |
| `jfr 0.1.0`（整文件全展开） | MIT | 0 | 通过 | 与 JDK 25 100% 一致 | 558.2 ms | 37.53 MiB（CP 索引 2.39 MiB） | 带偏移 `Truncated` / `Corrupt` |
| **`jfr 0.1.0`（单 Chunk 切片 + CP ID 快路径）** | **MIT** | **0** | **通过** | **与 JDK 25 100% 一致** | **93.6 ms** | **25.07 MiB** | **带偏移 `Truncated` / `Corrupt`，零 panic** |

三份真实样本全量明细：
- `manual_campaign`（1.4 MiB）：`jfr 0.1.0` 用时 15.6 ms，峰值 6.54 MiB（CP 索引 0.36 MiB）；`jfrs 0.2.5` 用时 16.7 ms，峰值 19.49 MiB。
- `startup`（2.4 MiB）：`jfr 0.1.0` 用时 17.6 ms，峰值 7.85 MiB（CP 索引 0.92 MiB）；`jfrs 0.2.5` 用时 30.6 ms，峰值 36.44 MiB。
- `combat`（29.0 MiB）：`jfr 0.1.0` 单 Chunk 流式快路径用时 93.6 ms，峰值 25.07 MiB；自定义事件合成样本 `sso.Frame` 与 `flare2d.Stats` 的全部基本类型、字符串与 `duration_nanos` 均精确还原。

## 3. 选型定案

**正式选用 `jfr = "0.1.0"` 作为 `crates/jfr` 的底层解码实现，无需从零自研物理格式解析器。**

关键工程约束：
1. **浏览器与原生统一走单 Chunk 流式切片**：先按 68 字节 `ChunkHeader::parse` 扫描偏移，每次仅向 `JfrFile::from_bytes` 传入单个 Chunk 的字节切片，解码并直写列式索引后立即释放该 Chunk，确保 256 MiB 大文件也保持极低峰值内存。
2. **常量池预索引 + `get_raw` 快路径**：每个 Chunk 先用 `pool_entries` 一次性将线程、方法、调用栈转换为录制内稳定整数 ID，事件遍历时通过 `Obj::get_raw` 读取整数引用，避免在 68 万条事件上重复解析嵌套对象路径。
3. **128 位整数时钟换算**：实测 Windows 样本频率为 2.5 GHz、Linux 为 1.0 GHz，统一采用 `i128` 整数公式 `((ticks - start_ticks) * 1_000_000_000i128) / ticks_per_second`，消除 64 位乘法溢出与浮点误差。
4. **严格校验与错误映射**：`jfr::Error::BadMagic`、`Truncated { what, at }`、`Corrupt { what, at }` 直接映射为分析器 `CORRUPT_INPUT` 错误并附带精确字节偏移。
