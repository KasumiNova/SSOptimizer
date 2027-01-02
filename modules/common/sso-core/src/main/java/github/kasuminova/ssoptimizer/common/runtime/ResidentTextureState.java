package github.kasuminova.ssoptimizer.common.runtime;

import org.jspecify.annotations.Nullable;

import java.awt.Color;

/**
 * 供并行渲染工作线程以纯只读方式查询已驻留显存纹理句柄与已解析像素颜色的最小接口。
 * 实现方不得触发纹理上传、磁盘解码、上下文切换或录制任何 GL 命令。
 */
public interface ResidentTextureState {

    /**
     * 返回在指定上下文世代内已确认驻留的 OpenGL 纹理句柄。
     * 未就绪或上下文世代不匹配时返回 0。
     */
    int ssoptimizer$peekResidentTextureId(long expectedContextGen);

    /**
     * 纯只读返回已解析的平均色；尚未解析时返回 {@code null}，不触发磁盘解码。
     */
    @Nullable
    Color ssoptimizer$peekAverageColor();

    /**
     * 纯只读返回已解析的上半区平均色；尚未解析时返回 {@code null}，不触发磁盘解码。
     */
    @Nullable
    Color ssoptimizer$peekUpperHalfColor();

}
