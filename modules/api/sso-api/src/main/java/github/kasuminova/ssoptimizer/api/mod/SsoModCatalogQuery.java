package github.kasuminova.ssoptimizer.api.mod;

import java.nio.file.Path;
import java.util.List;

/**
 * 供游戏内设置界面和诊断模块查询当前 SSO 模组扫描与激活状态的只读接口。
 * 由宿主在启动期注册进共享服务表，线程安全。
 */
public interface SsoModCatalogQuery {

    /**
     * 返回 SSO 模组存放目录（即 {@code ssoptimizer/mods/}）。
     */
    Path modsDirectory();

    /**
     * 返回用于持久化用户手动禁用模组列表的文件路径。
     */
    Path disabledModsFile();

    /**
     * 返回本次启动扫描到的全部 SSO 模组记录快照。
     */
    List<SsoModRecord> records();

}
