package github.kasuminova.ssoptimizer.common.config;

import github.kasuminova.ssoptimizer.common.profiler.ProfileEvent;
import github.kasuminova.ssoptimizer.common.profiler.ProfilerSettings;
import github.kasuminova.ssoptimizer.common.runtime.FontRole;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static github.kasuminova.ssoptimizer.common.config.ConfigCategory.CAMPAIGN_COMBAT;
import static github.kasuminova.ssoptimizer.common.config.ConfigCategory.DIAGNOSTICS;
import static github.kasuminova.ssoptimizer.common.config.ConfigCategory.FONT_IME;
import static github.kasuminova.ssoptimizer.common.config.ConfigCategory.LOADING;
import static github.kasuminova.ssoptimizer.common.config.ConfigCategory.PROFILER;
import static github.kasuminova.ssoptimizer.common.config.ConfigCategory.RENDER;
import static github.kasuminova.ssoptimizer.common.config.ConfigCategory.SAVE;
import static github.kasuminova.ssoptimizer.common.config.ConfigEffect.LIVE;
import static github.kasuminova.ssoptimizer.common.config.ConfigEffect.RESTART_REQUIRED;

/**
 * 全仓玩家可配置项的唯一注册表，按功能分类有序声明所有选项及其默认值。
 */
public final class SsoConfigSchema {

    // 渲染与性能
    public static final ConfigOption RENDER_SPRITE_INSTANCED         = boolOpt(
            "render.spriteInstanced", RENDER, RESTART_REQUIRED, true,
            "Sprite 实例化合批", "使用 Instanced Shader 合并同类精灵绘制调用，降低 GPU 提交开销。").asAdvanced();
    public static final ConfigOption RENDER_FORCE_MODERN_ON_INTEL    = boolOpt(
            "render.forceModernPipelineOnIntel", RENDER, RESTART_REQUIRED, false,
            "Intel 核显强制现代管线", "在 Windows Intel 驱动上强制启用 GL 3.3 现代着色器管线（跳过兼容 VBO 路径），用于实机验证。").asAdvanced();
    public static final ConfigOption RENDER_SHIP_ENGINE_BATCH        = boolOpt(
            "render.shipEngineBatch", RENDER, RESTART_REQUIRED, true,
            "舰船引擎合批渲染", "批量提交舰船引擎尾焰与光晕几何，减少战斗中大量引擎的绘制开销。").asAdvanced();
    public static final ConfigOption RENDER_SHIELD_OPT               = boolOpt(
            "render.shieldOpt", RENDER, LIVE, true,
            "护盾渲染优化", "合并护盾弧面顶点计算与绘制流程，降低多舰护盾场景的 CPU 耗时。").asAdvanced();
    public static final ConfigOption RENDER_SHIP_MASK_TESS           = boolOpt(
            "render.shipMaskTess", RENDER, RESTART_REQUIRED, true,
            "舰船遮罩三角化缓存", "将舰船轮廓遮罩的耳切三角化结果缓存复用，减少每帧重复计算。").asAdvanced();
    public static final ConfigOption RENDER_WARROOM_TASKS            = boolOpt(
            "render.warroomTasks", RENDER, RESTART_REQUIRED, true,
            "战术界面命令连线合批", "在战术视图中合并舰队命令连线的条带绘制调用。").asAdvanced();
    public static final ConfigOption RENDER_CONTRAIL_LOD             = boolOpt(
            "render.contrailLod", RENDER, LIVE, true,
            "星系尾迹视距分级", "对远离视口的星系舰队尾迹降低更新与渲染频率，提升大地图帧率。").asAdvanced();
    public static final ConfigOption RENDER_CONTRAIL_MAX_POINTS      = intOpt(
            "render.contrailMaxPoints", RENDER, LIVE, 256, 64, 1024, 32,
            "星系尾迹最大点数", "限制单条星系舰队尾迹保留的最大顶点数量，兼顾尾迹长度与绘制开销。").asAdvanced();
    public static final ConfigOption RENDER_COMBAT_CONTRAIL_PARALLEL = boolOpt(
            "render.combatContrailParallel", RENDER, LIVE, true,
            "战斗尾迹并行推进", "在工作线程池中并行更新战斗场景中的大量尾迹段。").asAdvanced();
    public static final ConfigOption RENDER_WEAPON_ATLAS             = boolOpt(
            "render.weaponAtlas", RENDER, RESTART_REQUIRED, true,
            "舰船与武器纹理图集", "将舰船和武器贴图打包为大图集，显著减少纹理切换与批次打断。");
    public static final ConfigOption RENDER_MODERN_ENTITY_PARALLEL   = boolOpt(
            "render.modernEntityParallel", RENDER, LIVE, true,
            "战斗实体现代并行渲染", "使用无副作用 Flare2D 管线在工作线程并行编码战斗实体，并与主线程安全串行实体重叠执行后按序提交。");

    // 战役与战斗
    public static final ConfigOption COMBAT_AI_PARALLEL               = boolOpt(
            "combat.aiParallel", CAMPAIGN_COMBAT, RESTART_REQUIRED, true,
            "战斗 AI 并行计算", "在工作线程池中并行推进多艘舰船的战斗 AI 决策，提升大规模战斗帧率。");
    public static final ConfigOption COMBAT_AUTOFIRE_BATCH            = boolOpt(
            "combat.autofireBatch", CAMPAIGN_COMBAT, LIVE, true,
            "自动开火并行批处理", "按舰船聚合并行推进武器组自动开火 AI，减少主线程耗时。");
    public static final ConfigOption COMBAT_AUTOFIRE_MODE             = enumOpt(
            "combat.autofireMode", CAMPAIGN_COMBAT, LIVE, "all", List.of("all", "vanilla", "off"),
            "自动开火并行范围", "控制参与并行批处理的自动开火插件范围：all 全部插件，vanilla 仅原版插件，off 关闭。").asAdvanced();
    public static final ConfigOption COMBAT_COLLISION_BVH             = boolOpt(
            "combat.collisionBvh", CAMPAIGN_COMBAT, RESTART_REQUIRED, true,
            "碰撞网格 BVH 加速", "使用扁平 BVH 结构加速战斗碰撞查询，降低密集弹幕与舰群的查询开销。").asAdvanced();
    public static final ConfigOption CAMPAIGN_COMBAT_PAIRING          = boolOpt(
            "campaign.combatPairing", CAMPAIGN_COMBAT, LIVE, true,
            "战役交战配对格网剪枝", "使用空间格网裁剪星系内舰队两两交战检测，提升多舰队星系的推进速度。").asAdvanced();
    public static final ConfigOption CAMPAIGN_TACTICAL_PREFILTER      = boolOpt(
            "campaign.tacticalPrefilter", CAMPAIGN_COMBAT, LIVE, false,
            "战役可见性距离预筛选", "在舰队传感器可见性判定前按距离快速排除远距目标（实验性，默认关闭）。").asAdvanced();
    public static final ConfigOption CAMPAIGN_MARKET_ADVANCE_INTERVAL = intOpt(
            "campaign.marketAdvanceInterval", CAMPAIGN_COMBAT, LIVE, 2, 1, 8, 1,
            "市场经济推进间隔", "合并市场经济推进的帧间隔；1 为原版每帧推进，默认每 2 帧合并推进一次。").asAdvanced();
    public static final ConfigOption RUNTIME_WORKER_THREADS           = intOpt(
            "runtime.workerThreads", CAMPAIGN_COMBAT, RESTART_REQUIRED, 0, 0, 32, 1,
            "帧内并行工作线程数", "设置共享帧内任务池的线程数量；0 表示按 CPU 核心数自动决定。").asAdvanced();
    public static final ConfigOption RUNTIME_SUPPRESS_EXPLICIT_GC     = boolOpt(
            "runtime.suppressExplicitGc", CAMPAIGN_COMBAT, LIVE, true,
            "屏蔽游戏主动 GC", "拦截游戏与模组主动调用的 System.gc()/Runtime.gc()，避免主线程在 ZGC 下同步阻塞，同时保留 JDK 堆外内存回收路径。").asAdvanced();

    // 加载与显存
    public static final ConfigOption LOADING_TEX_COMPRESS            = boolOpt(
            "loading.texCompress", LOADING, RESTART_REQUIRED, false,
            "BC 纹理显存压缩", "启用后台 BC 纹理压缩以降低显存占用（可能带来轻微压缩损失，默认关闭）。");
    public static final ConfigOption LOADING_TEX_COMPRESS_FORMAT     = enumOpt(
            "loading.texCompressFormat", LOADING, RESTART_REQUIRED, "auto", List.of("auto", "bc7", "bc3"),
            "纹理压缩格式", "指定显存压缩目标格式：auto 优先 BC7 其次 BC3，或固定为 bc7 / bc3。").asAdvanced();
    public static final ConfigOption LOADING_TEX_COMPRESS_QUALITY    = enumOpt(
            "loading.texCompressQuality", LOADING, RESTART_REQUIRED, "normal", List.of("fast", "normal", "high"),
            "纹理压缩质量", "控制纹理压缩速度与画质权衡：fast 更快，normal 均衡，high 更高画质。");
    public static final ConfigOption LOADING_TEX_COMPRESS_BC1_OPAQUE = boolOpt(
            "loading.texCompressBc1Opaque", LOADING, RESTART_REQUIRED, false,
            "不透明纹理优先 BC1 压缩", "开启 BC 纹理压缩时对无透明通道贴图优先使用 BC1，进一步降低显存占用。").asAdvanced();
    public static final ConfigOption LOADING_TEX_COMPRESS_THREADS    = intOpt(
            "loading.texCompressThreads", LOADING, RESTART_REQUIRED, 0, 0, 32, 1,
            "纹理压缩工作线程数", "设置后台 BC 纹理压缩使用的线程数量；0 表示自动使用设备逻辑核心数的一半。").asAdvanced();
    public static final ConfigOption LOADING_LAZY_TEXTURE            = boolOpt(
            "loading.lazyTexture", LOADING, RESTART_REQUIRED, true,
            "纹理按需驻留与懒加载", "推迟非关键贴图的显存上传时机，加快游戏启动并降低初始显存占用。").asAdvanced();
    public static final ConfigOption LOADING_SCRIPT_CACHE            = boolOpt(
            "loading.scriptCache", LOADING, RESTART_REQUIRED, true,
            "脚本编译磁盘缓存", "缓存 Janino 动态编译生成的模组脚本字节码，加快二次启动速度。").asAdvanced();
    public static final ConfigOption LOADING_DEFERRED_SCRIPT_LOADING = boolOpt(
            "loading.deferredScriptLoading", LOADING, RESTART_REQUIRED, false,
            "脚本分级延迟预热", "启动期仅优先初始化全局插件与模组入口类，其余普通脚本转为后台低优先级预热；依赖普通脚本静态初始化块在启动期注册数据的模组可能出现兼容问题（默认关闭）。").asAdvanced();
    public static final ConfigOption LOADING_SCRIPT_SANDBOX          = boolOpt(
            "loading.scriptSandbox", LOADING, RESTART_REQUIRED, true,
            "模组脚本安全沙盒", "将模组 JAR 类纳入原版 ScriptClassLoader 的反射与文件访问安全检查，便于模组兼容原版游戏；关闭后模组类直接在宿主域加载。").asAdvanced();
    public static final ConfigOption LOADING_PARALLEL_SOUND          = boolOpt(
            "loading.parallelSound", LOADING, RESTART_REQUIRED, true,
            "音频文件异步预加载", "启动期后台并行读取音频流，缩短音效与音乐资源加载耗时。").asAdvanced();
    public static final ConfigOption LOADING_SPEC_PREFETCH_MB        = intOpt(
            "loading.specPrefetchMb", LOADING, RESTART_REQUIRED, 512, 0, 2048, 64,
            "资源预读内存上限 (MB)", "启动期异步预读 data/ 配置文件的内存预算上限；设为 0 可关闭预读。").asAdvanced();

    // 字体与输入法（精细字体角色与渲染参数均由独立「字体设置」标签页管理）
    public static final ConfigOption FONT_TTF_ENABLE                     = boolOpt(
            "font.ttfEnable", FONT_IME, RESTART_REQUIRED, true,
            "TrueType 动态字体渲染", "使用 TTF 动态字形图集替代原版位图字体，改善清晰度与中文字符回退。");
    public static final ConfigOption FONT_ROLE_GLOBAL_CHAIN              = strOpt(
            "font.role.global.chain", FONT_IME, LIVE, "",
            "全局默认字体链", "所有未单独配置的角色默认继承此首选/备选字体链，留空使用内置默认字体。");
    public static final ConfigOption FONT_ROLE_BODY_REGULAR_CHAIN        = strOpt(
            "font.role.bodyRegular.chain", FONT_IME, LIVE, "",
            "正文常规字体链", "常规界面文本、提示标签与属性列表（Insignia 12/15/16/17）的首选与备选字体链。");
    public static final ConfigOption FONT_ROLE_BODY_REGULAR_SCALE        = intOpt(
            "font.role.bodyRegular.scale", FONT_IME, LIVE, 100, 70, 150, 5,
            "正文常规字号缩放", "正文常规角色字号比例（70% - 150%）。");
    public static final ConfigOption FONT_ROLE_BODY_REGULAR_WEIGHT       = intOpt(
            "font.role.bodyRegular.weight", FONT_IME, LIVE, 0, 0, 900, 50,
            "正文常规目标字重", "0 为跟随字体本身；100 - 900 可驱动可变字体 wght 轴或对静态字体执行字重补偿。");
    public static final ConfigOption FONT_ROLE_BODY_REGULAR_OVERRIDES    = strOpt(
            "font.role.bodyRegular.overrides", FONT_IME, LIVE, "",
            "正文常规渲染微调覆盖", "正文常规角色对全局渲染与排版微调项的独立覆写，留空全部沿用全局配置。");
    public static final ConfigOption FONT_ROLE_BODY_EMPHASIS_CHAIN       = strOpt(
            "font.role.bodyEmphasis.chain", FONT_IME, LIVE, "",
            "正文大号与粗体字体链", "图鉴正文（18pt 缩放）、长段说明、副标题与大号正文（Insignia 12 Bold / 21 / 25 / 42）的首选与备选字体链。");
    public static final ConfigOption FONT_ROLE_BODY_EMPHASIS_SCALE       = intOpt(
            "font.role.bodyEmphasis.scale", FONT_IME, LIVE, 95, 70, 150, 5,
            "正文大号与粗体字号缩放", "正文大号与粗体角色字号比例（70% - 150%）。");
    public static final ConfigOption FONT_ROLE_BODY_EMPHASIS_WEIGHT      = intOpt(
            "font.role.bodyEmphasis.weight", FONT_IME, LIVE, 0, 0, 900, 50,
            "正文大号与粗体目标字重", "0 为跟随字体本身；100 - 900 可驱动可变字体 wght 轴或对静态字体执行字重补偿。");
    public static final ConfigOption FONT_ROLE_BODY_EMPHASIS_OVERRIDES   = strOpt(
            "font.role.bodyEmphasis.overrides", FONT_IME, LIVE, "",
            "正文大号与粗体渲染微调覆盖", "正文大号与粗体角色对全局渲染与排版微调项的独立覆写，留空全部沿用全局配置。");
    public static final ConfigOption FONT_ROLE_TITLE_REGULAR_CHAIN       = strOpt(
            "font.role.titleRegular.chain", FONT_IME, LIVE, "",
            "标题与按钮常规字体链", "导航标签、按钮与常规标题（Orbitron 10/12/16/20/24）的首选与备选字体链。");
    public static final ConfigOption FONT_ROLE_TITLE_REGULAR_SCALE       = intOpt(
            "font.role.titleRegular.scale", FONT_IME, LIVE, 100, 70, 150, 5,
            "标题与按钮常规字号缩放", "标题与按钮常规角色字号比例（70% - 150%）。");
    public static final ConfigOption FONT_ROLE_TITLE_REGULAR_WEIGHT      = intOpt(
            "font.role.titleRegular.weight", FONT_IME, LIVE, 0, 0, 900, 50,
            "标题与按钮常规目标字重", "0 为跟随字体本身；100 - 900 可驱动可变字体 wght 轴或对静态字体执行字重补偿。");
    public static final ConfigOption FONT_ROLE_TITLE_REGULAR_OVERRIDES   = strOpt(
            "font.role.titleRegular.overrides", FONT_IME, LIVE, "",
            "标题与按钮常规渲染微调覆盖", "标题与按钮常规角色对全局渲染与排版微调项的独立覆写，留空全部沿用全局配置。");
    public static final ConfigOption FONT_ROLE_TITLE_BOLD_CHAIN          = strOpt(
            "font.role.titleBold.chain", FONT_IME, LIVE, "",
            "标题粗体字体链", "粗体标题与强调文字（Orbitron 12/20/24 Bold）的首选与备选字体链。");
    public static final ConfigOption FONT_ROLE_TITLE_BOLD_SCALE          = intOpt(
            "font.role.titleBold.scale", FONT_IME, LIVE, 95, 70, 150, 5,
            "标题粗体字号缩放", "标题粗体角色字号比例（70% - 150%）。");
    public static final ConfigOption FONT_ROLE_TITLE_BOLD_WEIGHT         = intOpt(
            "font.role.titleBold.weight", FONT_IME, LIVE, 0, 0, 900, 50,
            "标题粗体目标字重", "0 为跟随字体本身（默认 Bold）；100 - 900 可指定目标字重。");
    public static final ConfigOption FONT_ROLE_TITLE_BOLD_OVERRIDES      = strOpt(
            "font.role.titleBold.overrides", FONT_IME, LIVE, "",
            "标题粗体渲染微调覆盖", "标题粗体角色对全局渲染与排版微调项的独立覆写，留空全部沿用全局配置。");
    public static final ConfigOption FONT_ROLE_COMBAT_FLOATING_CHAIN     = strOpt(
            "font.role.combatFloating.chain", FONT_IME, LIVE, "",
            "战斗伤害飘字字体链", "战斗伤害飘字（Orbitron 20 Bold）的首选与备选字体链。");
    public static final ConfigOption FONT_ROLE_COMBAT_FLOATING_SCALE     = intOpt(
            "font.role.combatFloating.scale", FONT_IME, LIVE, 95, 70, 150, 5,
            "战斗伤害飘字字号缩放", "战斗伤害飘字字号比例（70% - 150%）。");
    public static final ConfigOption FONT_ROLE_COMBAT_FLOATING_WEIGHT    = intOpt(
            "font.role.combatFloating.weight", FONT_IME, LIVE, 0, 0, 900, 50,
            "战斗伤害飘字目标字重", "0 为跟随字体本身（默认 Bold）；100 - 900 可指定目标字重。");
    public static final ConfigOption FONT_ROLE_COMBAT_FLOATING_OVERRIDES = strOpt(
            "font.role.combatFloating.overrides", FONT_IME, LIVE, "",
            "战斗伤害飘字渲染微调覆盖", "战斗伤害飘字角色对全局渲染与排版微调项的独立覆写，留空全部沿用全局配置。");
    public static final ConfigOption FONT_ROLE_TACTICAL_MONO_CHAIN       = strOpt(
            "font.role.tacticalMono.chain", FONT_IME, LIVE, "",
            "战术小字与 HUD 字体链", "战场 HUD 与战术像素小字（Victor 10/12/14/16/21）的首选与备选字体链。");
    public static final ConfigOption FONT_ROLE_TACTICAL_MONO_SCALE       = intOpt(
            "font.role.tacticalMono.scale", FONT_IME, LIVE, 95, 70, 150, 5,
            "战术小字与 HUD 字号缩放", "战术小字与 HUD 角色字号比例（70% - 150%）。");
    public static final ConfigOption FONT_ROLE_TACTICAL_MONO_WEIGHT      = intOpt(
            "font.role.tacticalMono.weight", FONT_IME, LIVE, 0, 0, 900, 50,
            "战术小字与 HUD 目标字重", "0 为跟随字体本身；100 - 900 可指定目标字重。");
    public static final ConfigOption FONT_ROLE_TACTICAL_MONO_OVERRIDES   = strOpt(
            "font.role.tacticalMono.overrides", FONT_IME, LIVE, "",
            "战术小字与 HUD 渲染微调覆盖", "战术小字与 HUD 角色对全局渲染与排版微调项的独立覆写，留空全部沿用全局配置。");
    public static final ConfigOption FONT_ROLE_AUX_SMALL_CHAIN           = strOpt(
            "font.role.auxSmall.chain", FONT_IME, LIVE, "",
            "原版辅助小字字体链", "原版辅助小号字（Arial 10/12B/16B、SmallFonts 8）的首选与备选字体链。");
    public static final ConfigOption FONT_ROLE_AUX_SMALL_SCALE           = intOpt(
            "font.role.auxSmall.scale", FONT_IME, LIVE, 100, 70, 150, 5,
            "原版辅助小字字号缩放", "原版辅助小字字号比例（70% - 150%）。");
    public static final ConfigOption FONT_ROLE_AUX_SMALL_WEIGHT          = intOpt(
            "font.role.auxSmall.weight", FONT_IME, LIVE, 0, 0, 900, 50,
            "原版辅助小字目标字重", "0 为跟随字体本身；100 - 900 可指定目标字重。");
    public static final ConfigOption FONT_ROLE_AUX_SMALL_OVERRIDES       = strOpt(
            "font.role.auxSmall.overrides", FONT_IME, LIVE, "",
            "原版辅助小字渲染微调覆盖", "原版辅助小字角色对全局渲染与排版微调项的独立覆写，留空全部沿用全局配置。");
    public static final ConfigOption FONT_OUTLINE_WIDTH                  = intOpt(
            "font.outlineWidth", FONT_IME, LIVE, 100, 0, 200, 10,
            "文本描边宽度", "UI 文本轮廓描边的逻辑扩张宽度（0.00 - 2.00 px），设为 0 可关闭文本描边。").asAdvanced();
    public static final ConfigOption FONT_OUTLINE_ALPHA                  = intOpt(
            "font.outlineAlpha", FONT_IME, LIVE, 65, 0, 100, 5,
            "文本描边不透明度", "缩放文本黑色轮廓描边的不透明度，适当降低可改善低缩放率下的清晰度。").asAdvanced();
    public static final ConfigOption FONT_GAMMA                          = intOpt(
            "font.gamma", FONT_IME, LIVE, 145, 100, 240, 5,
            "字形抗锯齿伽马", "深底浅字覆盖率亮度补偿（1.00 - 2.40）；适当提高可显著缓解 1x 缩放率下字体发虚与偏细问题。").asAdvanced();
    public static final ConfigOption FONT_WEIGHT                         = intOpt(
            "font.weight", FONT_IME, LIVE, 0, 0, 100, 5,
            "全局笔画微加粗", "通过 FreeType 轮廓微加粗增强细字重字体在小字号下的可读性（0.00 - 1.00 px）。").asAdvanced();
    public static final ConfigOption FONT_CJK_SIZE_SCALE                 = intOpt(
            "font.cjkSizeScale", FONT_IME, LIVE, 100, 75, 135, 5,
            "中文字体相对缩放", "在各角色缩放基础上单独微调中文与西文的相对视觉大小（75% - 135%，不影响战术小字）。");
    public static final ConfigOption FONT_LETTER_SPACING                 = intOpt(
            "font.letterSpacing", FONT_IME, LIVE, 0, -2, 6, 1,
            "字形水平间距微调", "按整数像素增量微调相邻字形的水平间距（-2 - +6 px），保证排版换行、光标定位与绘制严格一致。").asAdvanced();
    public static final ConfigOption FONT_VERTICAL_OFFSET                = intOpt(
            "font.verticalOffset", FONT_IME, LIVE, -3, -20, 20, 1,
            "字形垂直基线偏移", "微调字形相对于基线的垂直偏移量（-4.0 - +4.0 px），用于适配基线偏高或偏低的第三方字体。");
    public static final ConfigOption FONT_HINTING                        = enumOpt(
            "font.hinting", FONT_IME, LIVE, "auto", List.of("auto", "light", "normal", "mono", "none"),
            "TTF 字体微调策略", "控制 FreeType 字形微调方式：auto 默认使用轻度垂直微调以保持跨缩放比例一致，也可显式指定 light / normal / mono / none。").asAdvanced();
    public static final ConfigOption FONT_FILTER_MODE                    = enumOpt(
            "font.filterMode", FONT_IME, LIVE, "auto", List.of("auto", "linear", "nearest"),
            "字形图集纹理滤波", "控制字形图集的 OpenGL 纹理采样模式：auto 自动选择，linear 平滑，nearest 点对点锐利。").asAdvanced();
    public static final ConfigOption FONT_RASTERIZER                     = enumOpt(
            "font.rasterizer", FONT_IME, RESTART_REQUIRED, "auto", List.of("auto", "native"),
            "字体光栅化后端", "选择字形光栅化模式：auto 自动探测 FreeType 原生库，native 强制使用原生库。").asAdvanced();
    public static final ConfigOption IME_ENABLE                          = boolOpt(
            "ime.enable", FONT_IME, RESTART_REQUIRED, true,
            "系统输入法支持", "启用 Fcitx5 / SDL3 文本输入框集成与游戏内候选框，允许在游戏内直接输入中文。");
    public static final ConfigOption IME_BACKEND                         = enumOpt(
            "ime.backend", FONT_IME, RESTART_REQUIRED, "auto", List.of("auto", "fcitx5", "sdl", "none"),
            "输入法后端", "选择系统输入法后端：auto 在 Linux 优先使用 Fcitx5 客户端自绘候选框、其余平台使用 SDL3 原生输入法，或显式指定 fcitx5 / sdl / none。").asAdvanced();

    // 存档优化
    public static final ConfigOption SAVE_TERRAIN_ZSTD      = boolOpt(
            "save.terrainZstd", SAVE, LIVE, true,
            "地形瓦片 Zstd 压缩", "在 dev 环境下使用 Zstd 加速存档内星云与地形瓦片编解码（obf 模式自动使用原版格式）。").asAdvanced();
    public static final ConfigOption SAVE_QUEUED_XML_WRITER = boolOpt(
            "save.queuedXmlWriter", SAVE, LIVE, true,
            "存档 XML 异步写入", "使用后台缓冲队列异步写出存档 XML 流，降低保存时的主线程等待。").asAdvanced();
    public static final ConfigOption SAVE_PROGRESS_FPS      = intOpt(
            "save.progressFps", SAVE, LIVE, 0, 0, 240, 5,
            "存档进度弹窗刷新帧率", "限制存读档进度界面的最高重绘帧率；0 表示自动跟随游戏刷新率设置。").asAdvanced();

    // 性能分析
    public static final ConfigOption PROFILER_AUTO_STARTUP           = boolOpt(
            "profiler.autoStartup", PROFILER, RESTART_REQUIRED, false,
            "启动期自动分析", "游戏进入启动加载阶段时自动开始性能采样，首次进入主菜单时自动停止并导出报告。");
    public static final ConfigOption PROFILER_AUTO_GAMEPLAY          = boolOpt(
            "profiler.autoGameplay", PROFILER, LIVE, false,
            "战役与战斗自动分段分析", "进入战役或战斗时自动开始性能采样，切换场景或返回主菜单时自动停止并导出分段报告。");
    public static final ConfigOption PROFILER_AUTO_SAVE_LOAD         = boolOpt(
            "profiler.autoSaveLoad", PROFILER, LIVE, false,
            "存读档自动分析", "存档或读档开始时自动开始性能采样，完成时自动停止并导出独立报告。");
    public static final ConfigOption PROFILER_EVENT                  = enumOpt(
            "profiler.event", PROFILER, LIVE, "cpu", ProfileEvent.configValues(),
            "录制模式", "默认标准分析同时采集 CPU、线程经过时间与 JVM 等待，并完整记录帧边界、渲染回放、同步等待与调度统计。仅在专项排查时切换轻量执行、仅记录事件、分配或锁模式。").asAdvanced();
    public static final ConfigOption PROFILER_STRIDE_SLICE_DETAIL    = boolOpt(
            "profiler.strideSliceDetail", PROFILER, LIVE, false,
            "记录并行切片明细", "记录 Stride 逐切片调度与等待事件（stride.Slice / stride.Wait）并取消慢批次阈值过滤。会产生大量高频事件，仅建议短时排查并行调度问题时开启。").asAdvanced();
    public static final ConfigOption PROFILER_COMPRESSION            = enumOpt(
            "profiler.compression", PROFILER, LIVE, "zstd", ProfilerSettings.Compression.configValues(),
            "报告压缩方式", "停止录制后在后台压缩并校验。默认使用标准 Zstd 6（.jfr.zst）。重排压缩（.ssojfr）为实验功能，需手动选择。不压缩或压缩失败时保留原始 .jfr。");
    public static final ConfigOption PROFILER_INTERVAL_MS            = intOpt(
            "profiler.intervalMs", PROFILER, LIVE, 2, 1, 20, 1,
            "执行与等待间隔", "设置 CPU 周期、JVM 等待阈值、锁竞争累计间隔或方法追踪耗时阈值。等待诊断也按此间隔采集 Wall，建议短时录制。").asAdvanced();
    public static final ConfigOption PROFILER_WALL_INTERVAL_MS       = intOpt(
            "profiler.wallIntervalMs", PROFILER, LIVE, 10, 1, 100, 1,
            "标准分析 Wall 间隔", "async-profiler 按此周期观察各线程，包括阻塞和睡眠。线程较多时，增大间隔可降低录制开销。").asAdvanced();
    public static final ConfigOption PROFILER_CPU_INTERVAL_US        = intOpt(
            "profiler.cpuIntervalUs", PROFILER, LIVE, 1000, 100, 10000, 100,
            "高频 CPU 周期", "仅 Linux 高频 CPU 模式使用。通过 perf 采集用户态 cpu-clock，依赖 perf 权限。Wall 周期独立设置，短周期会增加开销。").asAdvanced();
    public static final ConfigOption PROFILER_ALLOCATION_INTERVAL_KB = intOpt(
            "profiler.allocationIntervalKb", PROFILER, LIVE, 512, 16, 4096, 16,
            "分配间隔", "async-profiler 按分配字节采集 Java 分配、存活对象或原生分配。原生分配同时记录释放，建议短时录制。").asAdvanced();
    public static final ConfigOption PROFILER_TRACE_METHOD           = strOpt(
            "profiler.traceMethod", PROFILER, LIVE, "",
            "方法追踪目标", "粘贴当前游戏命名空间的完整签名，例如 example.Engine.update(F)V。仅方法追踪模式启用，建议短时录制。").asAdvanced();
    public static final ConfigOption PROFILER_HARDWARE_EVENT         = enumOpt(
            "profiler.hardwareEvent", PROFILER, LIVE, "cycles", ProfileEvent.HARDWARE_EVENTS,
            "硬件事件", "仅 Linux 硬件计数器模式使用。依赖处理器支持及 perf 权限，每次录制观察一种事件。").asAdvanced();
    public static final ConfigOption PROFILER_HARDWARE_PERIOD        = intOpt(
            "profiler.hardwarePeriod", PROFILER, LIVE, 1000000, 10000, 10000000, 10000,
            "硬件计数周期", "累计指定次数的硬件事件后采集一次调用栈。请根据事件频率调整，单位为事件次数。").asAdvanced();

    // 诊断与日志
    public static final ConfigOption DIAGNOSTICS_CRASH_REPORT_EXPORT      = boolOpt(
            "diagnostics.crashReportExport", DIAGNOSTICS, LIVE, true,
            "崩溃报告自动打包导出", "游戏崩溃或存读档失败时，自动收集日志、运行时、模组与设备信息并打包到 crash-reports 目录。");
    public static final ConfigOption DIAGNOSTICS_CRASH_PROTECTION         = boolOpt(
            "diagnostics.crashProtection", DIAGNOSTICS, LIVE, true,
            "可恢复场景崩溃保护", "在生涯、战斗与存读档发生可恢复异常时，优先导出崩溃报告并弹窗引导备份存档、中止战斗或返回主菜单，避免直接闪退。");
    public static final ConfigOption DIAGNOSTICS_FREEZE_WATCHDOG          = boolOpt(
            "diagnostics.freezeWatchdog", DIAGNOSTICS, LIVE, true,
            "长时间无响应自动诊断", "进入主菜单后，若逻辑线程或渲染线程持续无响应超过阈值，自动输出线程堆栈、设备信息与近期日志到 logs/ssoptimizer-freeze 目录。");
    public static final ConfigOption DIAGNOSTICS_FREEZE_THRESHOLD_SECONDS = intOpt(
            "diagnostics.freezeThresholdSeconds", DIAGNOSTICS, LIVE, 15, 5, 120, 5,
            "无响应触发阈值 (秒)", "逻辑线程或渲染线程连续无响应达到该时长后触发诊断报告，默认 15 秒。");
    public static final ConfigOption LOG_VERBOSE                          = boolOpt(
            "log.verbose", DIAGNOSTICS, LIVE, false,
            "详细调试日志", "将 SSOptimizer 自身日志级别提升至 DEBUG，便于排查运行期问题。").asAdvanced();
    public static final ConfigOption LOG_LOADING_DETAIL                   = boolOpt(
            "log.loadingDetail", DIAGNOSTICS, LIVE, false,
            "完整加载日志", "关闭加载期单文件日志折叠，完整输出每条 JSON、CSV 与 Spec 的加载记录；关闭时仍会在加载报错时自动回放报错线程的近期记录。").asAdvanced();
    public static final ConfigOption LOG_SPRITE_STATS                     = boolOpt(
            "log.spriteStats", DIAGNOSTICS, LIVE, false,
            "Sprite 管线统计日志", "每 10 秒输出现代 Sprite 渲染管线的合批数量、实例占比与回退统计。").asAdvanced();
    public static final ConfigOption LOG_BIND_STATS                       = boolOpt(
            "log.bindStats", DIAGNOSTICS, LIVE, false,
            "纹理绑定统计日志", "每 10 秒输出纹理绑定次数、去重命中率与图集命中统计。").asAdvanced();

    private static final List<ConfigOption> ALL_OPTIONS = List.of(
            RENDER_SPRITE_INSTANCED, RENDER_FORCE_MODERN_ON_INTEL, RENDER_SHIP_ENGINE_BATCH,
            RENDER_SHIELD_OPT, RENDER_SHIP_MASK_TESS, RENDER_WARROOM_TASKS,
            RENDER_CONTRAIL_LOD, RENDER_CONTRAIL_MAX_POINTS, RENDER_COMBAT_CONTRAIL_PARALLEL,
            RENDER_WEAPON_ATLAS, RENDER_MODERN_ENTITY_PARALLEL,
            COMBAT_AI_PARALLEL, COMBAT_AUTOFIRE_BATCH, COMBAT_AUTOFIRE_MODE, COMBAT_COLLISION_BVH,
            CAMPAIGN_COMBAT_PAIRING, CAMPAIGN_TACTICAL_PREFILTER, CAMPAIGN_MARKET_ADVANCE_INTERVAL,
            RUNTIME_WORKER_THREADS, RUNTIME_SUPPRESS_EXPLICIT_GC,
            LOADING_TEX_COMPRESS, LOADING_TEX_COMPRESS_FORMAT, LOADING_TEX_COMPRESS_QUALITY,
            LOADING_TEX_COMPRESS_BC1_OPAQUE, LOADING_TEX_COMPRESS_THREADS, LOADING_LAZY_TEXTURE,
            LOADING_SCRIPT_CACHE, LOADING_DEFERRED_SCRIPT_LOADING, LOADING_SCRIPT_SANDBOX,
            LOADING_PARALLEL_SOUND, LOADING_SPEC_PREFETCH_MB,
            FONT_TTF_ENABLE,
            FONT_ROLE_GLOBAL_CHAIN,
            FONT_ROLE_BODY_REGULAR_CHAIN, FONT_ROLE_BODY_REGULAR_SCALE, FONT_ROLE_BODY_REGULAR_WEIGHT, FONT_ROLE_BODY_REGULAR_OVERRIDES,
            FONT_ROLE_BODY_EMPHASIS_CHAIN, FONT_ROLE_BODY_EMPHASIS_SCALE, FONT_ROLE_BODY_EMPHASIS_WEIGHT, FONT_ROLE_BODY_EMPHASIS_OVERRIDES,
            FONT_ROLE_TITLE_REGULAR_CHAIN, FONT_ROLE_TITLE_REGULAR_SCALE, FONT_ROLE_TITLE_REGULAR_WEIGHT, FONT_ROLE_TITLE_REGULAR_OVERRIDES,
            FONT_ROLE_TITLE_BOLD_CHAIN, FONT_ROLE_TITLE_BOLD_SCALE, FONT_ROLE_TITLE_BOLD_WEIGHT, FONT_ROLE_TITLE_BOLD_OVERRIDES,
            FONT_ROLE_COMBAT_FLOATING_CHAIN, FONT_ROLE_COMBAT_FLOATING_SCALE, FONT_ROLE_COMBAT_FLOATING_WEIGHT, FONT_ROLE_COMBAT_FLOATING_OVERRIDES,
            FONT_ROLE_TACTICAL_MONO_CHAIN, FONT_ROLE_TACTICAL_MONO_SCALE, FONT_ROLE_TACTICAL_MONO_WEIGHT, FONT_ROLE_TACTICAL_MONO_OVERRIDES,
            FONT_ROLE_AUX_SMALL_CHAIN, FONT_ROLE_AUX_SMALL_SCALE, FONT_ROLE_AUX_SMALL_WEIGHT, FONT_ROLE_AUX_SMALL_OVERRIDES,
            FONT_OUTLINE_WIDTH, FONT_OUTLINE_ALPHA, FONT_GAMMA, FONT_WEIGHT, FONT_CJK_SIZE_SCALE,
            FONT_LETTER_SPACING, FONT_VERTICAL_OFFSET, FONT_HINTING, FONT_FILTER_MODE, FONT_RASTERIZER,
            IME_ENABLE, IME_BACKEND,
            SAVE_TERRAIN_ZSTD, SAVE_QUEUED_XML_WRITER, SAVE_PROGRESS_FPS,
            PROFILER_AUTO_STARTUP, PROFILER_AUTO_GAMEPLAY, PROFILER_AUTO_SAVE_LOAD,
            PROFILER_EVENT, PROFILER_STRIDE_SLICE_DETAIL, PROFILER_COMPRESSION, PROFILER_INTERVAL_MS, PROFILER_WALL_INTERVAL_MS,
            PROFILER_CPU_INTERVAL_US, PROFILER_ALLOCATION_INTERVAL_KB, PROFILER_TRACE_METHOD, PROFILER_HARDWARE_EVENT, PROFILER_HARDWARE_PERIOD,
            DIAGNOSTICS_CRASH_REPORT_EXPORT, DIAGNOSTICS_CRASH_PROTECTION,
            DIAGNOSTICS_FREEZE_WATCHDOG, DIAGNOSTICS_FREEZE_THRESHOLD_SECONDS,
            LOG_VERBOSE, LOG_LOADING_DETAIL, LOG_SPRITE_STATS, LOG_BIND_STATS
    );

    private static final Map<String, ConfigOption> BY_KEY = buildKeyIndex(ALL_OPTIONS);

    private static final Map<ConfigCategory, List<ConfigOption>> STANDARD_BY_CATEGORY = buildStandardCategoryIndex(ALL_OPTIONS);

    private static final List<ConfigOption> ADVANCED_OPTIONS = ALL_OPTIONS.stream().filter(ConfigOption::advanced).toList();

    private SsoConfigSchema() {
    }

    public static List<ConfigOption> allOptions() {
        return ALL_OPTIONS;
    }

    public static @Nullable ConfigOption findByKey(final @Nullable String key) {
        return key == null ? null : BY_KEY.get(key);
    }

    public static List<ConfigOption> standardOptionsInCategory(final ConfigCategory category) {
        return STANDARD_BY_CATEGORY.getOrDefault(category, List.of());
    }

    public static List<ConfigOption> advancedOptions() {
        return ADVANCED_OPTIONS;
    }

    /**
     * 属于独立「字体设置」标签页管理的精细字体配置项（不含总开关 font.ttfEnable）。
     */
    public static boolean isDedicatedFontOption(final @Nullable ConfigOption option) {
        return option != null
                && option.key().startsWith("font.")
                && option != FONT_TTF_ENABLE;
    }

    public static ConfigOption fontChainOption(final FontRole role) {
        return switch (role) {
            case GLOBAL_DEFAULT -> FONT_ROLE_GLOBAL_CHAIN;
            case BODY_REGULAR -> FONT_ROLE_BODY_REGULAR_CHAIN;
            case BODY_EMPHASIS -> FONT_ROLE_BODY_EMPHASIS_CHAIN;
            case TITLE_REGULAR -> FONT_ROLE_TITLE_REGULAR_CHAIN;
            case TITLE_BOLD -> FONT_ROLE_TITLE_BOLD_CHAIN;
            case COMBAT_FLOATING -> FONT_ROLE_COMBAT_FLOATING_CHAIN;
            case TACTICAL_MONO -> FONT_ROLE_TACTICAL_MONO_CHAIN;
            case AUX_SMALL -> FONT_ROLE_AUX_SMALL_CHAIN;
        };
    }

    public static @Nullable ConfigOption fontScaleOption(final FontRole role) {
        return switch (role) {
            case GLOBAL_DEFAULT -> null;
            case BODY_REGULAR -> FONT_ROLE_BODY_REGULAR_SCALE;
            case BODY_EMPHASIS -> FONT_ROLE_BODY_EMPHASIS_SCALE;
            case TITLE_REGULAR -> FONT_ROLE_TITLE_REGULAR_SCALE;
            case TITLE_BOLD -> FONT_ROLE_TITLE_BOLD_SCALE;
            case COMBAT_FLOATING -> FONT_ROLE_COMBAT_FLOATING_SCALE;
            case TACTICAL_MONO -> FONT_ROLE_TACTICAL_MONO_SCALE;
            case AUX_SMALL -> FONT_ROLE_AUX_SMALL_SCALE;
        };
    }

    public static @Nullable ConfigOption fontWeightOption(final FontRole role) {
        return switch (role) {
            case GLOBAL_DEFAULT -> null;
            case BODY_REGULAR -> FONT_ROLE_BODY_REGULAR_WEIGHT;
            case BODY_EMPHASIS -> FONT_ROLE_BODY_EMPHASIS_WEIGHT;
            case TITLE_REGULAR -> FONT_ROLE_TITLE_REGULAR_WEIGHT;
            case TITLE_BOLD -> FONT_ROLE_TITLE_BOLD_WEIGHT;
            case COMBAT_FLOATING -> FONT_ROLE_COMBAT_FLOATING_WEIGHT;
            case TACTICAL_MONO -> FONT_ROLE_TACTICAL_MONO_WEIGHT;
            case AUX_SMALL -> FONT_ROLE_AUX_SMALL_WEIGHT;
        };
    }

    public static @Nullable ConfigOption fontOverridesOption(final FontRole role) {
        return switch (role) {
            case GLOBAL_DEFAULT -> null;
            case BODY_REGULAR -> FONT_ROLE_BODY_REGULAR_OVERRIDES;
            case BODY_EMPHASIS -> FONT_ROLE_BODY_EMPHASIS_OVERRIDES;
            case TITLE_REGULAR -> FONT_ROLE_TITLE_REGULAR_OVERRIDES;
            case TITLE_BOLD -> FONT_ROLE_TITLE_BOLD_OVERRIDES;
            case COMBAT_FLOATING -> FONT_ROLE_COMBAT_FLOATING_OVERRIDES;
            case TACTICAL_MONO -> FONT_ROLE_TACTICAL_MONO_OVERRIDES;
            case AUX_SMALL -> FONT_ROLE_AUX_SMALL_OVERRIDES;
        };
    }

    private static ConfigOption boolOpt(final String key, final ConfigCategory category, final ConfigEffect effect,
                                        final boolean defaultValue, final String title, final String description) {
        return ConfigOption.boolOption(key, category, effect, title, description, defaultValue);
    }

    private static ConfigOption intOpt(final String key, final ConfigCategory category, final ConfigEffect effect,
                                       final int defaultValue, final int min, final int max, final int step,
                                       final String title, final String description) {
        return ConfigOption.intOption(key, category, effect, title, description, defaultValue, min, max, step);
    }

    private static ConfigOption enumOpt(final String key, final ConfigCategory category, final ConfigEffect effect,
                                        final String defaultValue, final List<String> values,
                                        final String title, final String description) {
        return ConfigOption.enumOption(key, category, effect, title, description, defaultValue, values);
    }

    private static ConfigOption strOpt(final String key, final ConfigCategory category, final ConfigEffect effect,
                                       final String defaultValue, final String title, final String description) {
        return ConfigOption.stringOption(key, category, effect, title, description, defaultValue);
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

    private static Map<ConfigCategory, List<ConfigOption>> buildStandardCategoryIndex(final List<ConfigOption> options) {
        final EnumMap<ConfigCategory, List<ConfigOption>> grouped = new EnumMap<>(ConfigCategory.class);
        for (final ConfigCategory category : ConfigCategory.values()) {
            grouped.put(category, new ArrayList<>());
        }
        for (final ConfigOption option : options) {
            if (!option.advanced()) {
                final List<ConfigOption> bucket = grouped.get(option.category());
                if (bucket != null) {
                    bucket.add(option);
                }
            }
        }
        final EnumMap<ConfigCategory, List<ConfigOption>> frozen = new EnumMap<>(ConfigCategory.class);
        for (final Map.Entry<ConfigCategory, List<ConfigOption>> entry : grouped.entrySet()) {
            frozen.put(entry.getKey(), List.copyOf(entry.getValue()));
        }
        return Collections.unmodifiableMap(frozen);
    }

}
