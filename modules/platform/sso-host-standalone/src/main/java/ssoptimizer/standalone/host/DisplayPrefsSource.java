package ssoptimizer.standalone.host;

/**
 * 启动器显示偏好只读来源，由 {@code LauncherSettings} 混入实现。
 * 在启动器进程点击开始游戏且尚未记录覆盖值时按需读取。
 */
public interface DisplayPrefsSource {

    float ssoptimizer$readScreenScale();

    int ssoptimizer$readAASamples();

}
