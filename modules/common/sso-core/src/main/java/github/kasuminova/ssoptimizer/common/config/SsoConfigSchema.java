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
            ConfigCategory.RENDER,
            ConfigEffect.RESTART_REQUIRED,
            "渲染线程分离",
            "将 OpenGL 渲染调用移至独立渲染线程，降低主线程绘制阻塞。",
            true
    );

    public static final ConfigOption RENDER_SPRITE_INSTANCED = ConfigOption.boolOption(
            "render.spriteInstanced",
            ConfigCategory.RENDER,
            ConfigEffect.RESTART_REQUIRED,
            "Sprite 实例化合批",
            "使用 Instanced Shader 合并同类精灵绘制调用，降低 GPU 提交开销。",
            true
    ).asAdvanced();

    public static final ConfigOption RENDER_SHIP_ENGINE_BATCH = ConfigOption.boolOption(
            "render.shipEngineBatch",
            ConfigCategory.RENDER,
            ConfigEffect.RESTART_REQUIRED,
            "舰船引擎合批渲染",
            "批量提交舰船引擎尾焰与光晕几何，减少战斗中大量引擎的绘制开销。",
            true
    ).asAdvanced();

    public static final ConfigOption RENDER_SHIELD_OPT = ConfigOption.boolOption(
            "render.shieldOpt",
            ConfigCategory.RENDER,
            ConfigEffect.LIVE,
            "护盾渲染优化",
            "合并护盾弧面顶点计算与绘制流程，降低多舰护盾场景的 CPU 耗时。",
            true
    ).asAdvanced();

    public static final ConfigOption RENDER_SHIP_MASK_TESS = ConfigOption.boolOption(
            "render.shipMaskTess",
            ConfigCategory.RENDER,
            ConfigEffect.RESTART_REQUIRED,
            "舰船遮罩三角化缓存",
            "将舰船轮廓遮罩的耳切三角化结果缓存复用，减少每帧重复计算。",
            true
    ).asAdvanced();

    public static final ConfigOption RENDER_WARROOM_TASKS = ConfigOption.boolOption(
            "render.warroomTasks",
            ConfigCategory.RENDER,
            ConfigEffect.RESTART_REQUIRED,
            "战术界面命令连线合批",
            "在战术视图中合并舰队命令连线的条带绘制调用。",
            true
    ).asAdvanced();

    public static final ConfigOption RENDER_CONTRAIL_LOD = ConfigOption.boolOption(
            "render.contrailLod",
            ConfigCategory.RENDER,
            ConfigEffect.LIVE,
            "星系尾迹视距分级",
            "对远离视口的星系舰队尾迹降低更新与渲染频率，提升大地图帧率。",
            true
    );

    public static final ConfigOption RENDER_CONTRAIL_MAX_POINTS = ConfigOption.intOption(
            "render.contrailMaxPoints",
            ConfigCategory.RENDER,
            ConfigEffect.LIVE,
            "星系尾迹最大点数",
            "限制单条星系舰队尾迹保留的最大顶点数量，兼顾尾迹长度与绘制开销。",
            256,
            64,
            1024,
            32
    );

    public static final ConfigOption RENDER_COMBAT_CONTRAIL_PARALLEL = ConfigOption.boolOption(
            "render.combatContrailParallel",
            ConfigCategory.RENDER,
            ConfigEffect.LIVE,
            "战斗尾迹并行推进",
            "在工作线程池中并行更新战斗场景中的大量尾迹段。",
            true
    ).asAdvanced();

    public static final ConfigOption RENDER_WEAPON_ATLAS = ConfigOption.boolOption(
            "render.weaponAtlas",
            ConfigCategory.RENDER,
            ConfigEffect.RESTART_REQUIRED,
            "舰船与武器纹理图集",
            "将舰船和武器贴图打包为大图集，显著减少纹理切换与批次打断。",
            true
    );

    // 战役与战斗
    public static final ConfigOption COMBAT_AI_PARALLEL = ConfigOption.boolOption(
            "combat.aiParallel",
            ConfigCategory.CAMPAIGN_COMBAT,
            ConfigEffect.RESTART_REQUIRED,
            "战斗 AI 并行计算",
            "在工作线程池中并行推进多艘舰船的战斗 AI 决策，提升大规模战斗帧率。",
            true
    );

    public static final ConfigOption COMBAT_AUTOFIRE_BATCH = ConfigOption.boolOption(
            "combat.autofireBatch",
            ConfigCategory.CAMPAIGN_COMBAT,
            ConfigEffect.LIVE,
            "自动开火并行批处理",
            "按舰船聚合并行推进武器组自动开火 AI，减少主线程耗时。",
            true
    );

    public static final ConfigOption COMBAT_AUTOFIRE_MODE = ConfigOption.enumOption(
            "combat.autofireMode",
            ConfigCategory.CAMPAIGN_COMBAT,
            ConfigEffect.LIVE,
            "自动开火并行范围",
            "控制参与并行批处理的自动开火插件范围：all 全部插件，vanilla 仅原版插件，off 关闭。",
            "all",
            List.of("all", "vanilla", "off")
    ).asAdvanced();

    public static final ConfigOption COMBAT_COLLISION_BVH = ConfigOption.boolOption(
            "combat.collisionBvh",
            ConfigCategory.CAMPAIGN_COMBAT,
            ConfigEffect.RESTART_REQUIRED,
            "碰撞网格 BVH 加速",
            "使用扁平 BVH 结构加速战斗碰撞查询，降低密集弹幕与舰群的查询开销。",
            true
    ).asAdvanced();

    public static final ConfigOption CAMPAIGN_COMBAT_PAIRING = ConfigOption.boolOption(
            "campaign.combatPairing",
            ConfigCategory.CAMPAIGN_COMBAT,
            ConfigEffect.LIVE,
            "战役交战配对格网剪枝",
            "使用空间格网裁剪星系内舰队两两交战检测，提升多舰队星系的推进速度。",
            true
    ).asAdvanced();

    public static final ConfigOption CAMPAIGN_TACTICAL_PREFILTER = ConfigOption.boolOption(
            "campaign.tacticalPrefilter",
            ConfigCategory.CAMPAIGN_COMBAT,
            ConfigEffect.LIVE,
            "战役可见性距离预筛选",
            "在舰队传感器可见性判定前按距离快速排除远距目标（实验性，默认关闭）。",
            false
    ).asAdvanced();

    public static final ConfigOption CAMPAIGN_MARKET_ADVANCE_INTERVAL = ConfigOption.intOption(
            "campaign.marketAdvanceInterval",
            ConfigCategory.CAMPAIGN_COMBAT,
            ConfigEffect.LIVE,
            "市场经济推进间隔",
            "合并市场经济推进的帧间隔；1 为原版每帧推进，默认每 2 帧合并推进一次。",
            2,
            1,
            8,
            1
    ).asAdvanced();

    public static final ConfigOption RUNTIME_WORKER_THREADS = ConfigOption.intOption(
            "runtime.workerThreads",
            ConfigCategory.CAMPAIGN_COMBAT,
            ConfigEffect.RESTART_REQUIRED,
            "帧内并行工作线程数",
            "设置共享帧内任务池的线程数量；0 表示按 CPU 核心数自动决定。",
            0,
            0,
            32,
            1
    );

    public static final ConfigOption RUNTIME_SUPPRESS_EXPLICIT_GC = ConfigOption.boolOption(
            "runtime.suppressExplicitGc",
            ConfigCategory.CAMPAIGN_COMBAT,
            ConfigEffect.LIVE,
            "屏蔽游戏主动 GC",
            "拦截游戏与模组主动调用的 System.gc()/Runtime.gc()，避免主线程在 ZGC 下同步阻塞，同时保留 JDK 堆外内存回收路径。",
            true
    ).asAdvanced();

    // 加载与显存
    public static final ConfigOption LOADING_TEX_COMPRESS = ConfigOption.boolOption(
            "loading.texCompress",
            ConfigCategory.LOADING,
            ConfigEffect.RESTART_REQUIRED,
            "BC 纹理显存压缩",
            "启用后台 BC 纹理压缩以降低显存占用（可能带来轻微压缩损失，默认关闭）。",
            false
    );

    public static final ConfigOption LOADING_TEX_COMPRESS_FORMAT = ConfigOption.enumOption(
            "loading.texCompressFormat",
            ConfigCategory.LOADING,
            ConfigEffect.RESTART_REQUIRED,
            "纹理压缩格式",
            "指定显存压缩目标格式：auto 优先 BC7 其次 BC3，或固定为 bc7 / bc3。",
            "auto",
            List.of("auto", "bc7", "bc3")
    ).asAdvanced();

    public static final ConfigOption LOADING_TEX_COMPRESS_QUALITY = ConfigOption.enumOption(
            "loading.texCompressQuality",
            ConfigCategory.LOADING,
            ConfigEffect.RESTART_REQUIRED,
            "纹理压缩质量",
            "控制纹理压缩速度与画质权衡：fast 更快，normal 均衡，high 更高画质。",
            "normal",
            List.of("fast", "normal", "high")
    );

    public static final ConfigOption LOADING_TEX_COMPRESS_BC1_OPAQUE = ConfigOption.boolOption(
            "loading.texCompressBc1Opaque",
            ConfigCategory.LOADING,
            ConfigEffect.RESTART_REQUIRED,
            "不透明纹理优先 BC1 压缩",
            "开启 BC 纹理压缩时对无透明通道贴图优先使用 BC1，进一步降低显存占用。",
            false
    ).asAdvanced();

    public static final ConfigOption LOADING_LAZY_TEXTURE = ConfigOption.boolOption(
            "loading.lazyTexture",
            ConfigCategory.LOADING,
            ConfigEffect.RESTART_REQUIRED,
            "纹理按需驻留与懒加载",
            "推迟非关键贴图的显存上传时机，加快游戏启动并降低初始显存占用。",
            true
    );

    public static final ConfigOption LOADING_TEX_CONVERSION_CACHE = ConfigOption.boolOption(
            "loading.texConversionCache",
            ConfigCategory.LOADING,
            ConfigEffect.RESTART_REQUIRED,
            "纹理磁盘转换缓存",
            "将解码后的贴图缓存至磁盘，显著缩短后续启动时的纹理加载时间。",
            true
    );

    public static final ConfigOption LOADING_SCRIPT_CACHE = ConfigOption.boolOption(
            "loading.scriptCache",
            ConfigCategory.LOADING,
            ConfigEffect.RESTART_REQUIRED,
            "脚本编译磁盘缓存",
            "缓存 Janino 动态编译生成的模组脚本字节码，加快二次启动速度。",
            true
    ).asAdvanced();

    public static final ConfigOption LOADING_DEFERRED_SCRIPT_LOADING = ConfigOption.boolOption(
            "loading.deferredScriptLoading",
            ConfigCategory.LOADING,
            ConfigEffect.RESTART_REQUIRED,
            "脚本分级延迟预热",
            "启动期优先加载全局插件与模组入口类，其余普通脚本转为后台低优先级预热，缩短启动等待时间。",
            true
    ).asAdvanced();

    public static final ConfigOption LOADING_SCRIPT_SANDBOX = ConfigOption.boolOption(
            "loading.scriptSandbox",
            ConfigCategory.LOADING,
            ConfigEffect.RESTART_REQUIRED,
            "模组脚本安全沙盒",
            "将模组 JAR 类纳入原版 ScriptClassLoader 的反射与文件访问安全检查，便于模组兼容原版游戏；关闭后模组类直接在宿主域加载。",
            true
    ).asAdvanced();

    public static final ConfigOption LOADING_PARALLEL_SOUND = ConfigOption.boolOption(
            "loading.parallelSound",
            ConfigCategory.LOADING,
            ConfigEffect.RESTART_REQUIRED,
            "音频文件异步预加载",
            "启动期后台并行读取音频流，缩短音效与音乐资源加载耗时。",
            true
    ).asAdvanced();

    public static final ConfigOption LOADING_SPEC_PREFETCH_MB = ConfigOption.intOption(
            "loading.specPrefetchMb",
            ConfigCategory.LOADING,
            ConfigEffect.RESTART_REQUIRED,
            "资源预读内存上限 (MB)",
            "启动期异步预读 data/ 配置文件的内存预算上限；设为 0 可关闭预读。",
            512,
            0,
            2048,
            64
    ).asAdvanced();

    // 字体与输入法
    public static final ConfigOption FONT_TTF_ENABLE = ConfigOption.boolOption(
            "font.ttfEnable",
            ConfigCategory.FONT_IME,
            ConfigEffect.RESTART_REQUIRED,
            "TrueType 动态字体渲染",
            "使用 TTF 动态字形图集替代原版位图字体，改善清晰度与中文字符回退。",
            true
    );

    public static final ConfigOption FONT_CJK_FONT = ConfigOption.stringOption(
            "font.cjkFont",
            ConfigCategory.FONT_IME,
            ConfigEffect.LIVE,
            "中文字体（全局）",
            "选择用于渲染中文与扩展字符的字体，支持扫描 fonts 目录与操作系统字体，保存后即时生效。",
            "default"
    );

    public static final ConfigOption FONT_UI_FONT = ConfigOption.stringOption(
            "font.uiFont",
            ConfigCategory.FONT_IME,
            ConfigEffect.LIVE,
            "西文字体（界面与正文）",
            "选择界面与正文西文字体；保持默认时使用原版匹配字族，也可指定 fonts 目录或系统字体。",
            "default"
    );

    public static final ConfigOption FONT_TITLE_FONT = ConfigOption.stringOption(
            "font.titleFont",
            ConfigCategory.FONT_IME,
            ConfigEffect.LIVE,
            "标题西文字体",
            "单独覆盖 Orbitron 标题字族的西文字体；默认跟随原版风格或西文字体设置。",
            "default"
    ).asAdvanced();

    public static final ConfigOption FONT_MONO_FONT = ConfigOption.stringOption(
            "font.monoFont",
            ConfigCategory.FONT_IME,
            ConfigEffect.LIVE,
            "战术等宽西文字体",
            "单独覆盖 Victor 战术等宽字族的西文字体；默认使用 Oxanium。",
            "default"
    ).asAdvanced();

    public static final ConfigOption FONT_OUTLINE_STYLE = ConfigOption.enumOption(
            "font.outlineStyle",
            ConfigCategory.FONT_IME,
            ConfigEffect.LIVE,
            "文本描边样式",
            "控制 UI 文本边框效果：auto 在 1x 缩放下自动采用轻投影避免黑边吃笔画，stroke 轮廓描边，shadow 单向投影，off 关闭。",
            "auto",
            List.of("auto", "stroke", "shadow", "off")
    ).asAdvanced();

    public static final ConfigOption FONT_OUTLINE_WIDTH = ConfigOption.intOption(
            "font.outlineWidth",
            ConfigCategory.FONT_IME,
            ConfigEffect.LIVE,
            "文本描边宽度",
            "轮廓描边模式下的逻辑扩张宽度（0.00 - 2.00 px），设为 0 可关闭轮廓扩张。",
            60,
            0,
            200,
            10
    ).asAdvanced();

    public static final ConfigOption FONT_OUTLINE_ALPHA = ConfigOption.intOption(
            "font.outlineAlpha",
            ConfigCategory.FONT_IME,
            ConfigEffect.LIVE,
            "文本描边不透明度",
            "缩放文本黑色描边与边框投影的不透明度，适当降低可改善低缩放率下的清晰度。",
            65,
            0,
            100,
            5
    ).asAdvanced();

    public static final ConfigOption FONT_GAMMA = ConfigOption.intOption(
            "font.gamma",
            ConfigCategory.FONT_IME,
            ConfigEffect.LIVE,
            "字形抗锯齿伽马",
            "深底浅字覆盖率亮度补偿（1.00 - 2.40）；适当提高可显著缓解 1x 缩放率下字体发虚与偏细问题。",
            145,
            100,
            240,
            5
    ).asAdvanced();

    public static final ConfigOption FONT_WEIGHT = ConfigOption.intOption(
            "font.weight",
            ConfigCategory.FONT_IME,
            ConfigEffect.LIVE,
            "字形笔画加粗补偿",
            "通过 FreeType 轮廓微加粗增强细字重字体在小字号下的可读性（0.00 - 1.00 px）。",
            20,
            0,
            100,
            5
    ).asAdvanced();

    public static final ConfigOption FONT_SIZE_SCALE = ConfigOption.intOption(
            "font.sizeScale",
            ConfigCategory.FONT_IME,
            ConfigEffect.LIVE,
            "全局字号缩放",
            "微调常规与标题 TTF 字体的整体字号比例（75% - 135%，不影响小字家族）。",
            100,
            75,
            135,
            5
    ).asAdvanced();

    public static final ConfigOption FONT_CJK_SIZE_SCALE = ConfigOption.intOption(
            "font.cjkSizeScale",
            ConfigCategory.FONT_IME,
            ConfigEffect.LIVE,
            "中文字体相对缩放",
            "在全局字号缩放基础上单独调整常规中文/回退字体的视觉大小（75% - 135%）。",
            105,
            75,
            135,
            5
    ).asAdvanced();

    public static final ConfigOption FONT_SMALL_SIZE_SCALE = ConfigOption.intOption(
            "font.smallSizeScale",
            ConfigCategory.FONT_IME,
            ConfigEffect.LIVE,
            "小字字体独立缩放",
            "独立控制 Victor/像素 小字家族的字号比例（75% - 135%），不受全局与中文缩放连带影响。",
            100,
            75,
            135,
            5
    ).asAdvanced();

    public static final ConfigOption FONT_LETTER_SPACING = ConfigOption.intOption(
            "font.letterSpacing",
            ConfigCategory.FONT_IME,
            ConfigEffect.LIVE,
            "字形水平间距微调",
            "按整数像素增量微调相邻字形的水平间距（-2 - +6 px），保证排版换行、光标定位与绘制严格一致。",
            0,
            -2,
            6,
            1
    ).asAdvanced();

    public static final ConfigOption FONT_VERTICAL_OFFSET = ConfigOption.intOption(
            "font.verticalOffset",
            ConfigCategory.FONT_IME,
            ConfigEffect.LIVE,
            "字形垂直基线偏移",
            "微调字形相对于基线的垂直偏移量（-4.0 - +4.0 px），用于适配基线偏高或偏低的第三方字体。",
            0,
            -20,
            20,
            1
    ).asAdvanced();

    public static final ConfigOption FONT_HINTING = ConfigOption.enumOption(
            "font.hinting",
            ConfigCategory.FONT_IME,
            ConfigEffect.LIVE,
            "TTF 字体微调策略",
            "控制 FreeType 字形微调方式：auto 在小字号自动强化对齐，或显式指定 light / normal / mono / none。",
            "auto",
            List.of("auto", "light", "normal", "mono", "none")
    ).asAdvanced();

    public static final ConfigOption FONT_FILTER_MODE = ConfigOption.enumOption(
            "font.filterMode",
            ConfigCategory.FONT_IME,
            ConfigEffect.LIVE,
            "字形图集纹理滤波",
            "控制字形图集的 OpenGL 纹理采样模式：auto 自动选择，linear 平滑，nearest 点对点锐利。",
            "auto",
            List.of("auto", "linear", "nearest")
    ).asAdvanced();

    public static final ConfigOption FONT_RASTERIZER = ConfigOption.enumOption(
            "font.rasterizer",
            ConfigCategory.FONT_IME,
            ConfigEffect.RESTART_REQUIRED,
            "字体光栅化后端",
            "选择字形光栅化模式：auto 自动探测 FreeType 原生库，native 强制使用原生库。",
            "auto",
            List.of("auto", "native")
    ).asAdvanced();

    public static final ConfigOption IME_ENABLE = ConfigOption.boolOption(
            "ime.enable",
            ConfigCategory.FONT_IME,
            ConfigEffect.RESTART_REQUIRED,
            "系统输入法支持",
            "启用 Fcitx5 / SDL3 文本输入框集成与游戏内候选框，允许在游戏内直接输入中文。",
            true
    );

    public static final ConfigOption IME_BACKEND = ConfigOption.enumOption(
            "ime.backend",
            ConfigCategory.FONT_IME,
            ConfigEffect.RESTART_REQUIRED,
            "输入法后端",
            "选择系统输入法后端：auto 在 Linux 优先使用 Fcitx5 客户端自绘候选框、其余平台使用 SDL3 原生输入法，或显式指定 fcitx5 / sdl / none。",
            "auto",
            List.of("auto", "fcitx5", "sdl", "none")
    ).asAdvanced();

    // 存档优化
    public static final ConfigOption SAVE_TERRAIN_ZSTD = ConfigOption.boolOption(
            "save.terrainZstd",
            ConfigCategory.SAVE,
            ConfigEffect.LIVE,
            "地形瓦片 Zstd 压缩",
            "在 dev 环境下使用 Zstd 加速存档内星云与地形瓦片编解码（obf 模式自动使用原版格式）。",
            true
    ).asAdvanced();

    public static final ConfigOption SAVE_QUEUED_XML_WRITER = ConfigOption.boolOption(
            "save.queuedXmlWriter",
            ConfigCategory.SAVE,
            ConfigEffect.LIVE,
            "存档 XML 异步写入",
            "使用后台缓冲队列异步写出存档 XML 流，降低保存时的主线程等待。",
            true
    );

    public static final ConfigOption SAVE_PROGRESS_OVERLAY = ConfigOption.boolOption(
            "save.progressOverlay",
            ConfigCategory.SAVE,
            ConfigEffect.LIVE,
            "轻量存读档进度条",
            "在存读档期间使用低开销进度条更新机制，减少 UI 重绘阻塞。",
            true
    );

    public static final ConfigOption SAVE_PROGRESS_FPS = ConfigOption.intOption(
            "save.progressFps",
            ConfigCategory.SAVE,
            ConfigEffect.LIVE,
            "存档进度弹窗刷新帧率",
            "限制存读档进度界面的最高重绘帧率；0 表示自动跟随游戏刷新率设置。",
            0,
            0,
            240,
            5
    ).asAdvanced();

    // 性能分析
    public static final ConfigOption PROFILER_AUTO_STARTUP = ConfigOption.boolOption(
            "profiler.autoStartup",
            ConfigCategory.PROFILER,
            ConfigEffect.RESTART_REQUIRED,
            "启动期自动分析",
            "游戏进入启动加载阶段时自动开始性能采样，首次进入主菜单时自动停止并导出报告。",
            false
    );

    public static final ConfigOption PROFILER_AUTO_GAMEPLAY = ConfigOption.boolOption(
            "profiler.autoGameplay",
            ConfigCategory.PROFILER,
            ConfigEffect.LIVE,
            "战役与战斗自动分段分析",
            "进入战役或战斗时自动开始性能采样，切换场景或返回主菜单时自动停止并导出分段报告。",
            false
    );

    public static final ConfigOption PROFILER_AUTO_SAVE_LOAD = ConfigOption.boolOption(
            "profiler.autoSaveLoad",
            ConfigCategory.PROFILER,
            ConfigEffect.LIVE,
            "存读档自动分析",
            "存档或读档开始时自动开始性能采样，完成时自动停止并导出独立报告。",
            false
    );

    public static final ConfigOption PROFILER_EVENT = ConfigOption.enumOption(
            "profiler.event",
            ConfigCategory.PROFILER,
            ConfigEffect.LIVE,
            "采样事件类型",
            "选择性能分析采样事件：cpu 计算耗时、wall 挂钟时间、alloc 内存分配、lock 锁竞争。",
            "cpu",
            List.of("cpu", "wall", "alloc", "lock")
    ).asAdvanced();

    public static final ConfigOption PROFILER_INTERVAL_MS = ConfigOption.intOption(
            "profiler.intervalMs",
            ConfigCategory.PROFILER,
            ConfigEffect.LIVE,
            "采样间隔",
            "设置性能分析采样周期（毫秒），数值越小精度越高，采样开销也略微增加。",
            1,
            1,
            20,
            1
    ).asAdvanced();

    public static final ConfigOption PROFILER_FORMAT = ConfigOption.enumOption(
            "profiler.format",
            ConfigCategory.PROFILER,
            ConfigEffect.LIVE,
            "报告导出格式",
            "设置性能报告格式：jfr 标准记录、html 交互式火焰图、jfr+collapsed 同时导出折叠栈文本。",
            "jfr",
            List.of("jfr", "html", "jfr+collapsed")
    ).asAdvanced();

    // 诊断与日志
    public static final ConfigOption LOG_VERBOSE = ConfigOption.boolOption(
            "log.verbose",
            ConfigCategory.DIAGNOSTICS,
            ConfigEffect.LIVE,
            "详细调试日志",
            "将 SSOptimizer 自身日志级别提升至 DEBUG，便于排查运行期问题。",
            false
    ).asAdvanced();

    public static final ConfigOption LOG_SPRITE_STATS = ConfigOption.boolOption(
            "log.spriteStats",
            ConfigCategory.DIAGNOSTICS,
            ConfigEffect.LIVE,
            "Sprite 管线统计日志",
            "每 10 秒输出现代 Sprite 渲染管线的合批数量、实例占比与回退统计。",
            false
    ).asAdvanced();

    public static final ConfigOption LOG_BIND_STATS = ConfigOption.boolOption(
            "log.bindStats",
            ConfigCategory.DIAGNOSTICS,
            ConfigEffect.LIVE,
            "纹理绑定统计日志",
            "每 10 秒输出纹理绑定次数、去重命中率与图集命中统计。",
            false
    ).asAdvanced();

    private static final List<ConfigOption> ALL_OPTIONS = List.of(
            RENDER_THREAD_SEPARATION,
            RENDER_SPRITE_INSTANCED,
            RENDER_SHIP_ENGINE_BATCH,
            RENDER_SHIELD_OPT,
            RENDER_SHIP_MASK_TESS,
            RENDER_WARROOM_TASKS,
            RENDER_CONTRAIL_LOD,
            RENDER_CONTRAIL_MAX_POINTS,
            RENDER_COMBAT_CONTRAIL_PARALLEL,
            RENDER_WEAPON_ATLAS,
            COMBAT_AI_PARALLEL,
            COMBAT_AUTOFIRE_BATCH,
            COMBAT_AUTOFIRE_MODE,
            COMBAT_COLLISION_BVH,
            CAMPAIGN_COMBAT_PAIRING,
            CAMPAIGN_TACTICAL_PREFILTER,
            CAMPAIGN_MARKET_ADVANCE_INTERVAL,
            RUNTIME_WORKER_THREADS,
            RUNTIME_SUPPRESS_EXPLICIT_GC,
            LOADING_TEX_COMPRESS,
            LOADING_TEX_COMPRESS_FORMAT,
            LOADING_TEX_COMPRESS_QUALITY,
            LOADING_TEX_COMPRESS_BC1_OPAQUE,
            LOADING_LAZY_TEXTURE,
            LOADING_TEX_CONVERSION_CACHE,
            LOADING_SCRIPT_CACHE,
            LOADING_DEFERRED_SCRIPT_LOADING,
            LOADING_SCRIPT_SANDBOX,
            LOADING_PARALLEL_SOUND,
            LOADING_SPEC_PREFETCH_MB,
            FONT_TTF_ENABLE,
            FONT_CJK_FONT,
            FONT_UI_FONT,
            FONT_TITLE_FONT,
            FONT_MONO_FONT,
            FONT_OUTLINE_STYLE,
            FONT_OUTLINE_WIDTH,
            FONT_OUTLINE_ALPHA,
            FONT_GAMMA,
            FONT_WEIGHT,
            FONT_SIZE_SCALE,
            FONT_CJK_SIZE_SCALE,
            FONT_SMALL_SIZE_SCALE,
            FONT_LETTER_SPACING,
            FONT_VERTICAL_OFFSET,
            FONT_HINTING,
            FONT_FILTER_MODE,
            FONT_RASTERIZER,
            IME_ENABLE,
            IME_BACKEND,
            SAVE_TERRAIN_ZSTD,
            SAVE_QUEUED_XML_WRITER,
            SAVE_PROGRESS_OVERLAY,
            SAVE_PROGRESS_FPS,
            PROFILER_AUTO_STARTUP,
            PROFILER_AUTO_GAMEPLAY,
            PROFILER_AUTO_SAVE_LOAD,
            PROFILER_EVENT,
            PROFILER_INTERVAL_MS,
            PROFILER_FORMAT,
            LOG_VERBOSE,
            LOG_SPRITE_STATS,
            LOG_BIND_STATS
    );

    private static final Map<String, ConfigOption> BY_KEY = buildKeyIndex(ALL_OPTIONS);
    private static final Map<ConfigCategory, List<ConfigOption>> BY_CATEGORY = buildCategoryIndex(ALL_OPTIONS, null);
    private static final Map<ConfigCategory, List<ConfigOption>> STANDARD_BY_CATEGORY = buildCategoryIndex(ALL_OPTIONS, false);
    private static final Map<ConfigCategory, List<ConfigOption>> ADVANCED_BY_CATEGORY = buildCategoryIndex(ALL_OPTIONS, true);
    private static final List<ConfigOption> ADVANCED_OPTIONS = ALL_OPTIONS.stream()
            .filter(ConfigOption::advanced)
            .toList();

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

    public static List<ConfigOption> standardOptionsInCategory(final ConfigCategory category) {
        return STANDARD_BY_CATEGORY.getOrDefault(category, List.of());
    }

    public static List<ConfigOption> advancedOptionsInCategory(final ConfigCategory category) {
        return ADVANCED_BY_CATEGORY.getOrDefault(category, List.of());
    }

    public static List<ConfigOption> advancedOptions() {
        return ADVANCED_OPTIONS;
    }

    public static int advancedOptionCount() {
        return ADVANCED_OPTIONS.size();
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

    private static Map<ConfigCategory, List<ConfigOption>> buildCategoryIndex(final List<ConfigOption> options,
                                                                              final Boolean advancedFilter) {
        final EnumMap<ConfigCategory, List<ConfigOption>> grouped = new EnumMap<>(ConfigCategory.class);
        for (final ConfigCategory category : ConfigCategory.values()) {
            grouped.put(category, new ArrayList<>());
        }
        for (final ConfigOption option : options) {
            if (advancedFilter != null && option.advanced() != advancedFilter) {
                continue;
            }
            grouped.get(option.category()).add(option);
        }
        final EnumMap<ConfigCategory, List<ConfigOption>> frozen = new EnumMap<>(ConfigCategory.class);
        for (final Map.Entry<ConfigCategory, List<ConfigOption>> entry : grouped.entrySet()) {
            frozen.put(entry.getKey(), List.copyOf(entry.getValue()));
        }
        return Collections.unmodifiableMap(frozen);
    }
}
