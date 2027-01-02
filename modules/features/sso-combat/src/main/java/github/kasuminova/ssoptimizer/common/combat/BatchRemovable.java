package github.kasuminova.ssoptimizer.common.combat;

/**
 * 支持可重入批量移除作用域的容器接口。
 */
public interface BatchRemovable {

    void ssoptimizer$beginBatchRemove();

    void ssoptimizer$endBatchRemove();

}
