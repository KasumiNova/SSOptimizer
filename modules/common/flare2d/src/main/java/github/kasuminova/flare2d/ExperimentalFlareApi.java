package github.kasuminova.flare2d;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 标记尚处于演进阶段的 Flare2D 公开 API。
 *
 * <p>带有该注解的类型、方法、构造器、字段或包可能在次版本更新中调整签名或语义。
 */
@Documented
@Retention(RetentionPolicy.CLASS)
@Target(
    {
            ElementType.TYPE,
            ElementType.METHOD,
            ElementType.CONSTRUCTOR,
            ElementType.FIELD,
            ElementType.PACKAGE
    }
)
public @interface ExperimentalFlareApi {
}
