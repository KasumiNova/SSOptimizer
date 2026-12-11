package github.kasuminova.ssoptimizer.common.config;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 全仓玩家可配置项的唯一注册表，按功能分类有序声明所有选项及其真实默认值。
 */
public final class SsoConfigSchema {
    // 渲染与性能
    public static final ConfigOption RENDER_THREAD_SEPARATION = ConfigOption.boolOption(
            "render.threadSeparation",
            "ssoptimizer.renderthread.enable",
            ConfigCategory.RENDER,
            ConfigEffect.RESTART_REQUIRED,
            "渲染线程分离",
            "将 OpenGL 渲染调用移至独立渲染线程，降低主线程绘制阻塞。",
            true
    );

    public static final ConfigOption RENDER_SPRITE_INSTANCED = ConfigOption.boolOption(
            "render.spriteInstanced",
            "ssoptimizer.render.sprite.instanced",
            ConfigCategory.RENDER,
            ConfigEffect.RESTART_REQUIRED,
            "Sprite 实例化合批",
            "使用 Instanced Shader 合并同类精灵绘制调用，降低 GPU 提交开销。",
            true
    );

    public static final ConfigOption RENDER_SHIP_ENGINE_BATCH = ConfigOption.boolOption(
            "render.shipEngineBatch",
            "ssoptimizer.render.shipengine.enable",
            ConfigCategory.RENDER,
            ConfigEffect.RESTART_REQUIRED,
            "舰船引擎合批渲染",
            "批量提交舰船引擎尾焰与光晕几何，减少战斗中大量引擎的绘制开销。",
            true
    );

    public static final ConfigOption RENDER_SHIELD_OPT = ConfigOption.boolOption(
            "render.shieldOpt",
            "ssoptimizer.render.shield.enable",
            ConfigCategory.RENDER,
            ConfigEffect.LIVE,
            "护盾渲染优化",
            "合并护盾弧面顶点计算与绘制流程，降低多舰护盾场景的 CPU 耗时。",
            true
    );

    public static final ConfigOption RENDER_SHIP_MASK_TESS = ConfigOption.boolOption(
            "render.shipMaskTess",
            "ssoptimizer.render.shipmasktess.enable",
            ConfigCategory.RENDER,
            ConfigEffect.RESTART_REQUIRED,
            "舰船遮罩三角化缓存",
            "将舰船轮廓遮罩的耳切三角化结果缓存复用，减少每帧重复计算。",
            true
    );

    public static final ConfigOption RENDER_WARROOM_TASKS = ConfigOption.boolOption(
            "render.warroomTasks",
            "ssoptimizer.render.warroomtasks.enable",
            ConfigCategory.RENDER,
            ConfigEffect.RESTART_REQUIRED,
            "战术界面命令连线合批",
            "在战术视图中合并舰队命令连线的条带绘制调用。",
            true
    );

    public static final ConfigOption RENDER_CONTRAIL_LOD = ConfigOption.boolOption(
            "render.contrailLod",
            "ssoptimizer.render.contrail.lod",
            ConfigCategory.RENDER,
            ConfigEffect.LIVE,
            "星系尾迹视距分级",
            "对远离视口的星系舰队尾迹降低更新与渲染频率，提升大地图帧率。",
            true
    );

    public static final ConfigOption RENDER_WEAPON_ATLAS = ConfigOption.boolOption(
            "render.weaponAtlas",
            "ssoptimizer.atlas.shipweapon",
            ConfigCategory.RENDER,
            ConfigEffect.RESTART_REQUIRED,
            "舰船与武器纹理图集",
            "将舰船和武器贴图打包为大图集，显著减少纹理切换与批次打断。",
            true
    );

    // 战役与战斗
    public static final ConfigOption COMBAT_AI_PARALLEL = ConfigOption.invertedDisableOption(
            "combat.aiParallel",
            "ssoptimizer.disable.aiparallel",
            ConfigCategory.CAMPAIGN_COMBAT,
            ConfigEffect.RESTART_REQUIRED,
            "战斗 AI 并行计算",
            "在工作线程池中并行推进多艘舰船的战斗 AI 决策，提升大规模战斗帧率。",
            true
    );

    public static final ConfigOption COMBAT_AUTOFIRE_BATCH = ConfigOption.boolOption(
            "combat.autofireBatch",
            "ssoptimizer.autofire.batch",
            ConfigCategory.CAMPAIGN_COMBAT,
            ConfigEffect.LIVE,
            "自动开火并行批处理",
            "按舰船聚合并行推进武器组自动开火 AI，减少主线程耗时。",
            true
    );

    public static final ConfigOption COMBAT_AUTOFIRE_MODE = ConfigOption.enumOption(
            "combat.autofireMode",
            "ssoptimizer.autofire.batch.mode",
            ConfigCategory.CAMPAIGN_COMBAT,
            ConfigEffect.LIVE,
            "自动开火并行范围",
            "控制参与并行批处理的自动开火插件范围：all 全部插件，vanilla 仅原版插件，off 关闭。",
            "all",
            List.of("all", "vanilla", "off")
    );

    public static final ConfigOption COMBAT_COLLISION_BVH = ConfigOption.boolOption(
            "combat.collisionBvh",
            "ssoptimizer.collisionGridBvh",
            ConfigCategory.CAMPAIGN_COMBAT,
            ConfigEffect.RESTART_REQUIRED,
            "碰撞网格 BVH 加速",
            "使用扁平 BVH 结构加速战斗碰撞查询，降低密集弹幕与舰群的查询开销。",
            true
    );

    public static final ConfigOption CAMPAIGN_COMBAT_PAIRING = ConfigOption.boolOption(
            "campaign.combatPairing",
            "ssoptimizer.campaign.combatPairing",
            ConfigCategory.CAMPAIGN_COMBAT,
            ConfigEffect.LIVE,
            "战役交战配对格网剪枝",
            "使用空间格网裁剪星系内舰队两两交战检测，提升多舰队星系的推进速度。",
            true
    );

    public static final ConfigOption CAMPAIGN_TACTICAL_PREFILTER = ConfigOption.boolOption(
            "campaign.tacticalPrefilter",
            "ssoptimizer.campaign.tacticalPrefilter",
            ConfigCategory.CAMPAIGN_COMBAT,
            ConfigEffect.LIVE,
            "战役可见性距离预筛选",
            "在舰队传感器可见性判定前按距离快速排除远距目标（实验性，默认关闭）。",
            false
    );

    public static final ConfigOption RUNTIME_WORKER_THREADS = ConfigOption.intOption(
            "runtime.workerThreads",
            "ssoptimizer.workers.threads",
            ConfigCategory.CAMPAIGN_COMBAT,
            ConfigEffect.RESTART_REQUIRED,
            "帧内并行工作线程数",
            "设置共享帧内任务池的线程数量；0 表示按 CPU 核心数自动决定。",
            0,
            0,
            32,
            1
    );

    // 加载与显存
    public static final ConfigOption LOADING_TEX_COMPRESS = ConfigOption.boolOption(
            "loading.texCompress",
            "ssoptimizer.texcompress.enable",
            ConfigCategory.LOADING,
            ConfigEffect.RESTART_REQUIRED,
            "BC 纹理显存压缩",
            "启用后台 BC 纹理压缩以降低显存占用（可能带来轻微压缩损失，默认关闭）。",
            false
    );

    public static final ConfigOption LOADING_TEX_COMPRESS_FORMAT = ConfigOption.enumOption(
            "loading.texCompressFormat",
            "ssoptimizer.texcompress.format",
            ConfigCategory.LOADING,
            ConfigEffect.RESTART_REQUIRED,
            "纹理压缩格式",
            "指定显存压缩目标格式：auto 优先 BC7 其次 BC3，或固定为 bc7 / bc3。",
            "auto",
            List.of("auto", "bc7", "bc3")
    );

    public static final ConfigOption LOADING_TEX_COMPRESS_QUALITY = ConfigOption.enumOption(
            "loading.texCompressQuality",
            "ssoptimizer.texcompress.quality",
            ConfigCategory.LOADING,
            ConfigEffect.RESTART_REQUIRED,
            "纹理压缩质量",
            "控制纹理压缩速度与画质权衡：fast 更快，normal 均衡，high 更高画质。",
            "normal",
            List.of("fast", "normal", "high")
    );

    public static final ConfigOption LOADING_SPEC_PREFETCH_MB = ConfigOption.intOption(
            "loading.specPrefetchMb",
            "ssoptimizer.spec.prefetch.mb",
            ConfigCategory.LOADING,
            ConfigEffect.RESTART_REQUIRED,
            "资源预读内存上限 (MB)",
            "启动期异步预读 data/ 配置文件的内存预算上限；设为 0 可关闭预读。",
            512,
            0,
            2048,
            64
    );

    // 字体与输入法
    public static final ConfigOption FONT_TTF_ENABLE = ConfigOption.boolOption(
            "font.ttfEnable",
            "ssoptimizer.font.ttf.enable",
            ConfigCategory.FONT_IME,
            ConfigEffect.RESTART_REQUIRED,
            "TrueType 动态字体渲染",
            "使用 TTF 动态字形图集替代原版位图字体，改善清晰度与中文字符回退。",
            true
    );

    public static final ConfigOption IME_ENABLE = ConfigOption.invertedDisableOption(
            "ime.enable",
            "ssoptimizer.disable.ime",
            ConfigCategory.FONT_IME,
            ConfigEffect.RESTART_REQUIRED,
            "系统输入法支持",
            "启用 Linux XIM / Windows IMM 文本输入框集成，允许在游戏内直接输入中文。",
            true
    );

    // 存档优化
    public static final ConfigOption SAVE_PROGRESS_FPS = ConfigOption.intOption(
            "save.progressFps",
            "ssoptimizer.save.progress.fps",
            ConfigCategory.SAVE,
            ConfigEffect.LIVE,
            "存档进度弹窗刷新帧率",
            "限制存读档进度界面的最高重绘帧率；0 表示自动跟随游戏刷新率设置。",
            0,
            0,
            240,
            5
    );

    // 诊断与日志
    public static final ConfigOption LOG_VERBOSE = ConfigOption.boolOption(
            "log.verbose",
            "ssoptimizer.log.verbose",
            ConfigCategory.DIAGNOSTICS,
            ConfigEffect.LIVE,
            "详细调试日志",
            "将 SSOptimizer 自身日志级别提升至 DEBUG，便于排查运行期问题。",
            false
    );

    public static final ConfigOption LOG_SPRITE_STATS = ConfigOption.boolOption(
            "log.spriteStats",
            "ssoptimizer.render.sprite.stats",
            ConfigCategory.DIAGNOSTICS,
            ConfigEffect.LIVE,
            "Sprite 管线统计日志",
            "每 10 秒输出现代 Sprite 渲染管线的合批数量、实例占比与回退统计。",
            false
    );

    public static final ConfigOption LOG_BIND_STATS = ConfigOption.boolOption(
            "log.bindStats",
            "ssoptimizer.render.bindstats",
            ConfigCategory.DIAGNOSTICS,
            ConfigEffect.LIVE,
            "纹理绑定统计日志",
            "每 10 秒输出纹理绑定次数、去重命中率与图集命中统计。",
            false
    );

    private static final List<ConfigOption> ALL_OPTIONS = List.of(
            RENDER_THREAD_SEPARATION,
            RENDER_SPRITE_INSTANCED,
            RENDER_SHIP_ENGINE_BATCH,
            RENDER_SHIELD_OPT,
            RENDER_SHIP_MASK_TESS,
            RENDER_WARROOM_TASKS,
            RENDER_CONTRAIL_LOD,
            RENDER_WEAPON_ATLAS,
            COMBAT_AI_PARALLEL,
            COMBAT_AUTOFIRE_BATCH,
            COMBAT_AUTOFIRE_MODE,
            COMBAT_COLLISION_BVH,
            CAMPAIGN_COMBAT_PAIRING,
            CAMPAIGN_TACTICAL_PREFILTER,
            RUNTIME_WORKER_THREADS,
            LOADING_TEX_COMPRESS,
            LOADING_TEX_COMPRESS_FORMAT,
            LOADING_TEX_COMPRESS_QUALITY,
            LOADING_SPEC_PREFETCH_MB,
            FONT_TTF_ENABLE,
            IME_ENABLE,
            SAVE_PROGRESS_FPS,
            LOG_VERBOSE,
            LOG_SPRITE_STATS,
            LOG_BIND_STATS
    );

    private static final Map<String, ConfigOption> BY_KEY = buildKeyIndex(ALL_OPTIONS);
    private static final Map<ConfigCategory, List<ConfigOption>> BY_CATEGORY = buildCategoryIndex(ALL_OPTIONS);

    private SsoConfigSchema() {
    }

    public static List<ConfigOption> allOptions() {
        return ALL_OPTIONS;
    }

    public static ConfigOption findByKey(final String key) {
        return key == null ? null : BY_KEY.get(key);
    }

    public static List<ConfigOption> optionsInCategory(final ConfigCategory category) {
        return BY_CATEGORY.getOrDefault(category, List.of());
    }

    private static Map<String, ConfigOption> buildKeyIndex(final List<ConfigOption> options) {
        final Map<String, ConfigOption> index = new LinkedHashMap<>(options.size() * 2);
        for (final ConfigOption option : options) {
            if (index.put(option.key(), option) != null) {
                throw new IllegalStateException("重复注册的配置项 key: " + option.key());
            }
        }
        return Collections.unmodifiableMap(index);
    }

    private static Map<ConfigCategory, List<ConfigOption>> buildCategoryIndex(final List<ConfigOption> options) {
        final EnumMap<ConfigCategory, List<ConfigOption>> grouped = new EnumMap<>(ConfigCategory.class);
        for (final ConfigCategory category : ConfigCategory.values()) {
            grouped.put(category, new ArrayList<>());
        }
        for (final ConfigOption option : options) {
            grouped.get(option.category()).add(option);
        }
        final EnumMap<ConfigCategory, List<ConfigOption>> frozen = new EnumMap<>(ConfigCategory.class);
        for (final Map.Entry<ConfigCategory, List<ConfigOption>> entry : grouped.entrySet()) {
            frozen.put(entry.getKey(), List.copyOf(entry.getValue()));
        }
        return Collections.unmodifiableMap(frozen);
    }
}
