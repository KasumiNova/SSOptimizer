package github.kasuminova.flare2d.bench;

import org.jspecify.annotations.Nullable;

import java.nio.file.Path;
import java.util.Locale;

/**
 * 离线 OpenGL 基准测试运行参数。
 */
public record BenchConfig(
        String suite,
        int width,
        int height,
        int warmupFrames,
        int measureFrames,
        int drawsPerFrame,
        int overdrawFactor,
        boolean visible,
        boolean swapPerFrame,
        boolean disablePersistent,
        int ringBufferMb,
        @Nullable Path jsonOutput
) {

    public static final BenchConfig DEFAULTS = new BenchConfig(
            "all",
            1920,
            1080,
            40,
            240,
            3800,
            4,
            false,
            false,
            false,
            0,
            null
    );

    public static BenchConfig parse(final String[] args) {
        String suite = DEFAULTS.suite;
        int width = DEFAULTS.width;
        int height = DEFAULTS.height;
        int warmup = DEFAULTS.warmupFrames;
        int frames = DEFAULTS.measureFrames;
        int draws = DEFAULTS.drawsPerFrame;
        int overdraw = DEFAULTS.overdrawFactor;
        boolean visible = DEFAULTS.visible;
        boolean swap = DEFAULTS.swapPerFrame;
        boolean disablePersistent = DEFAULTS.disablePersistent;
        int ringMb = DEFAULTS.ringBufferMb;
        Path jsonOut = null;

        for (int i = 0; i < args.length; i++) {
            final String arg = args[i];
            switch (arg) {
                case "-h", "--help" -> {
                    printUsage();
                    System.exit(0);
                }
                case "--suite" -> suite = validateSuite(nextValue(args, ++i, arg));
                case "--width" -> width = parsePositiveInt(nextValue(args, ++i, arg), arg);
                case "--height" -> height = parsePositiveInt(nextValue(args, ++i, arg), arg);
                case "--warmup" -> warmup = parseNonNegativeInt(nextValue(args, ++i, arg), arg);
                case "--frames" -> frames = parsePositiveInt(nextValue(args, ++i, arg), arg);
                case "--draws" -> draws = parsePositiveInt(nextValue(args, ++i, arg), arg);
                case "--overdraw" -> overdraw = parsePositiveInt(nextValue(args, ++i, arg), arg);
                case "--visible" -> visible = true;
                case "--swap" -> swap = true;
                case "--no-persistent" -> disablePersistent = true;
                case "--ring-mb" -> {
                    ringMb = parsePositiveInt(nextValue(args, ++i, arg), arg);
                    if (ringMb > 1024) {
                        throw new IllegalArgumentException("--ring-mb 不能超过 1024 MiB: " + ringMb);
                    }
                }
                case "--json" -> jsonOut = Path.of(nextValue(args, ++i, arg));
                default -> throw new IllegalArgumentException("未知参数: " + arg + "（使用 --help 查看用法）");
            }
        }
        return new BenchConfig(suite, width, height, warmup, frames, draws, overdraw, visible, swap, disablePersistent, ringMb, jsonOut);
    }

    public boolean includesSuite(final String name) {
        return "all".equals(suite) || suite.equals(name);
    }

    private static String validateSuite(final String raw) {
        final String normalized = raw.toLowerCase(Locale.ROOT);
        return switch (normalized) {
            case "all", "multitex", "upload", "legacy", "prices" -> normalized;
            default -> throw new IllegalArgumentException(
                    "未知 --suite 取值: " + raw + "（可选: all, multitex, upload, legacy, prices）"
            );
        };
    }

    private static String nextValue(final String[] args, final int index, final String flag) {
        if (index >= args.length) {
            throw new IllegalArgumentException("参数缺少取值: " + flag);
        }
        return args[index];
    }

    private static int parsePositiveInt(final String raw, final String flag) {
        final int value = Integer.parseInt(raw);
        if (value <= 0) {
            throw new IllegalArgumentException(flag + " 必须大于 0: " + raw);
        }
        return value;
    }

    private static int parseNonNegativeInt(final String raw, final String flag) {
        final int value = Integer.parseInt(raw);
        if (value < 0) {
            throw new IllegalArgumentException(flag + " 不能为负数: " + raw);
        }
        return value;
    }

    public static void printUsage() {
        System.out.println("""
                Flare2D 离线 OpenGL 基准工具
                用法: run-bench [选项]
                  --suite <all|multitex|upload|legacy|prices>  选择要执行的基准套件（默认 all）
                  --width <px>       渲染目标宽度（默认 1920）
                  --height <px>      渲染目标高度（默认 1080）
                  --warmup <N>       每组预热帧数（默认 40）
                  --frames <N>       每组正式采样帧数（默认 240）
                  --draws <N>        每帧模拟绘制条目数（默认 3800）
                  --overdraw <N>     像素过绘倍率（默认 4，用于控制片段填充率压力）
                  --visible          显示测试窗口并每帧将离屏画布刷新至窗口（隐含 blit 与交换）
                  --swap             每帧额外执行 blit 与 SwapBuffers（测交换链路开销）
                  --no-persistent    在 multitex/legacy 套件中禁用持久映射（模拟核显非持久路径）
                  --ring-mb <MiB>    覆盖 Flare2D 流缓冲总容量（默认使用宿主默认值 24 MiB）
                  --json <path>      将完整结果写出为 JSON 文件
                  -h, --help         显示帮助信息
                """);
    }

}
