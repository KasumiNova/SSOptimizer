package sso

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import org.gradle.api.GradleException
import java.io.IOException
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.charset.StandardCharsets
import java.time.Duration
import java.util.Locale

/**
 * 通过 FOSSIC 论坛公开 API (https://api.fossic.org/) 解析原版 Starsector Windows 安装包与模组归档的镜像直链。
 */
internal object FossicMirrorResolver {

    private const val GAMES_API_URL = "https://api.fossic.org/games"
    private const val MODS_API_URL = "https://api.fossic.org/mods"
    private const val MAX_ATTEMPTS = 3

    fun resolveGameInstallerUrl(client: HttpClient, installerFileName: String): String? {
        val json = fetchJsonText(client, GAMES_API_URL)
        return parseGameInstallerUrl(json, installerFileName)
    }

    fun resolveModZipUrl(client: HttpClient, modId: String, modVersion: String): String? {
        val json = fetchJsonText(client, MODS_API_URL)
        return parseModZipUrl(json, modId, modVersion)
    }

    internal fun parseGameInstallerUrl(gamesJson: String, installerFileName: String): String? {
        val root = JsonParser.parseString(gamesJson)
        if (!root.isJsonArray) return null
        for (item in root.asJsonArray) {
            if (!item.isJsonObject) continue
            val game = item.asJsonObject
            if (!game.getBooleanOrFalse("game_allow_direct_download")) continue
            val releases = game.get("game_releases")
            if (releases == null || !releases.isJsonArray) continue
            for (relElem in releases.asJsonArray) {
                if (!relElem.isJsonObject) continue
                val rel = relElem.asJsonObject
                if (!rel.getBooleanOrFalse("is_full_game")) continue
                if (!"windows".equals(rel.getStringOrNull("platform"), ignoreCase = true)) continue
                if (!"en".equals(rel.getStringOrNull("language"), ignoreCase = true)) continue
                if (!"self_extracting".equals(rel.getStringOrNull("package_type"), ignoreCase = true)) continue
                if (!installerFileName.equals(rel.getStringOrNull("file_name"), ignoreCase = true)) continue
                val url = rel.getStringOrNull("download_url")
                if (url != null && url.startsWith("https://")) {
                    return url
                }
            }
        }
        return null
    }

    internal fun parseModZipUrl(modsJson: String, modId: String, modVersion: String): String? {
        val root = JsonParser.parseString(modsJson)
        if (!root.isJsonArray) return null
        for (item in root.asJsonArray) {
            if (!item.isJsonObject) continue
            val mod = item.asJsonObject
            if (!modId.equals(mod.getStringOrNull("mod_id"), ignoreCase = true)) continue
            if (!mod.getBooleanOrFalse("mod_allow_direct_download")) continue
            val releases = mod.get("mod_releases")
            if (releases == null || !releases.isJsonArray) continue
            for (relElem in releases.asJsonArray) {
                if (!relElem.isJsonObject) continue
                val rel = relElem.asJsonObject
                if (!modVersion.equals(rel.getStringOrNull("mod_version"), ignoreCase = true)) continue
                val fileName = rel.getStringOrNull("file_name").orEmpty().lowercase(Locale.ROOT)
                if (!fileName.endsWith(".zip")) continue
                val url = rel.getStringOrNull("download_url")
                if (url != null && url.startsWith("https://")) {
                    return url
                }
            }
        }
        return null
    }

    private fun fetchJsonText(client: HttpClient, url: String): String {
        var lastError: Exception? = null
        for (attempt in 1..MAX_ATTEMPTS) {
            try {
                val request = HttpRequest.newBuilder(URI.create(url))
                    .header("User-Agent", "SSOptimizer-Gradle-Build")
                    .header("Accept", "application/json")
                    .timeout(Duration.ofSeconds(25))
                    .GET()
                    .build()
                val response = client.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8))
                if (response.statusCode() !in 200..299) {
                    throw IOException("HTTP 状态码 ${response.statusCode()}")
                }
                return response.body()
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                throw GradleException("请求 FOSSIC API 被中断（$url）", e)
            } catch (e: Exception) {
                lastError = e
                if (attempt < MAX_ATTEMPTS) {
                    try {
                        Thread.sleep(1000L * attempt)
                    } catch (ie: InterruptedException) {
                        Thread.currentThread().interrupt()
                        throw GradleException("请求 FOSSIC API 重试等待被中断（$url）", ie)
                    }
                }
            }
        }
        throw GradleException("请求 FOSSIC API 失败（$url）：${lastError?.message}", lastError)
    }

    private fun JsonObject.getStringOrNull(key: String): String? {
        val elem: JsonElement = get(key) ?: return null
        return if (elem.isJsonPrimitive && elem.asJsonPrimitive.isString) elem.asString else null
    }

    private fun JsonObject.getBooleanOrFalse(key: String): Boolean {
        val elem: JsonElement = get(key) ?: return false
        return elem.isJsonPrimitive && elem.asJsonPrimitive.isBoolean && elem.asBoolean
    }

}
