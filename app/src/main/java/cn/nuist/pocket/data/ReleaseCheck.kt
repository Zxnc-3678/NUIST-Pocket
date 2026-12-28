package cn.nuist.pocket.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

internal const val RELEASES_URL = "https://github.com/Zxnc-3678/NUIST-Pocket/releases"
private const val API_URL = "https://api.github.com/repos/Zxnc-3678/NUIST-Pocket/releases/latest"
private val stableVersion = Regex("v?[0-9]+[.][0-9]+[.][0-9]+")

internal data class ReleaseCheck(val tag: String, val newer: Boolean)

internal fun compareRelease(current: String, response: String): ReleaseCheck {
    val release = Json.parseToJsonElement(response).jsonObject
    require(release["draft"] == JsonPrimitive(false) && release["prerelease"] == JsonPrimitive(false))
    val tag = release.getValue("tag_name").jsonPrimitive.content
    fun parts(version: String): List<Int> {
        require(stableVersion.matches(version))
        return version.removePrefix("v").split('.').map { it.toInt() }
    }
    val local = parts(current)
    val remote = parts(tag)
    val index = local.indices.firstOrNull { local[it] != remote[it] }
    return ReleaseCheck(tag, index != null && remote[index] > local[index])
}

internal suspend fun checkRelease(current: String): ReleaseCheck = withContext(Dispatchers.IO) {
    val connection = URL(API_URL).openConnection() as HttpURLConnection
    try {
        connection.apply {
            connectTimeout = 6000
            readTimeout = 8000
            useCaches = false
            instanceFollowRedirects = false
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("User-Agent", "NUIST-Pocket")
        }
        if (connection.responseCode != 200) throw IOException("GitHub HTTP ${connection.responseCode}")
        val response = connection.inputStream.bufferedReader().use { input ->
            val buffer = CharArray(8192)
            buildString {
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    require(length + count <= 512 * 1024)
                    append(buffer, 0, count)
                }
            }
        }
        compareRelease(current, response)
    } finally {
        connection.disconnect()
    }
}
