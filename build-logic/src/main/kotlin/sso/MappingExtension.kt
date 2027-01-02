package sso

import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.provider.Provider
import java.io.File

/**
 * 根项目映射解析结果与相关配置的公开访问入口。
 */
abstract class MappingExtension {

    /** 当前构建目标的游戏 ABI 标识（例如 windows-rc8）。 */
    abstract val gameAbi: Property<String>

    /** 公开仓库内置的最小映射子集文件路径。 */
    abstract val subsetFile: RegularFileProperty

    /** 是否允许仅使用公开最小子集构建 Standalone dev 运行目录。 */
    abstract val allowSubsetDev: Property<Boolean>

    internal lateinit var resolvedProvider: Provider<ResolvedMapping>

    /** 当前解析得到的映射文件（可能为 .tiny 或 .tiny.gz）。 */
    val mappingFile: Provider<File>
        get() = resolvedProvider.map { it.file }

    /** 当前是否回退到了公开仓库内置的最小映射子集。 */
    val isSubset: Provider<Boolean>
        get() = resolvedProvider.map { it.isSubset }

    /** 映射来源的可读说明，供诊断与提示使用。 */
    val sourceDescription: Provider<String>
        get() = resolvedProvider.map { it.sourceDescription }

}

data class ResolvedMapping(
    val file: File,
    val isSubset: Boolean,
    val sourceDescription: String
)
