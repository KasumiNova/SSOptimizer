package github.kasuminova.ssoptimizer.api.loading;

import java.nio.ByteBuffer;

/**
 * 建立舰船与武器图集页的 GL 纹理。由装配模块注册，缺少服务属于装配错误。
 * 仅限启动期加载线程调用。渲染线程分离时按录制顺序提交并等待完成。
 */
public interface WeaponAtlasTextureUpload {
    /**
     * 创建开启 mipmap 的 RGBA 图集页。成功后该纹理绑定在当前纹理单元。
     * 调用期间调用方必须独占直接缓冲区，返回或抛出后可释放缓冲区。
     * 执行或提交异常会传给调用方。
     *
     * @param size 正方形图集页的边长，单位为像素
     * @param pixels 自左下角起按行排列的 RGBA 字节
     * @return 新建纹理的 GL ID
     */
    int upload(int size, ByteBuffer pixels);

    /**
     * 删除本次构建已创建的图集页，等待删除命令执行。零值表示尚未创建的页。
     *
     * @param textureIds 本次构建创建的纹理 ID
     */
    void delete(int[] textureIds);
}
