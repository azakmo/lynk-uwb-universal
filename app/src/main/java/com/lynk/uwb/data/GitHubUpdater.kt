package com.lynk.uwb.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL

data class ReleaseAsset(
    val name: String,
    val downloadUrl: String,
    val sizeBytes: Long,
)

data class GitHubReleaseInfo(
    val tagName: String,
    val title: String,
    val body: String,
    val htmlUrl: String,
    val apkAsset: ReleaseAsset?,
    val moduleZipAsset: ReleaseAsset?,
)

object GitHubUpdater {
    const val REPO_OWNER = "azakmo"
    const val REPO_NAME = "lynk-uwb-universal"
    const val REPO_URL = "https://github.com/$REPO_OWNER/$REPO_NAME"
    const val RELEASES_URL = "$REPO_URL/releases"

    private const val LATEST_API = "https://api.github.com/repos/$REPO_OWNER/$REPO_NAME/releases/latest"
    private const val LIST_API = "https://api.github.com/repos/$REPO_OWNER/$REPO_NAME/releases?per_page=1"
    private const val USER_AGENT = "lynk-uwb-universal-android"

    suspend fun checkLatestRelease(): Result<GitHubReleaseInfo?> = withContext(Dispatchers.IO) {
        runCatching {
            val (code, text) = httpGet(LATEST_API)
            when (code) {
                200 -> parseRelease(JSONObject(text))
                404 -> {
                    // 尚未发布正式 Release 时尝试查列表（兼容预发布），仍无则返回 null
                    val (listCode, listText) = httpGet(LIST_API)
                    if (listCode == 200) {
                        val arr = JSONArray(listText)
                        if (arr.length() > 0) parseRelease(arr.getJSONObject(0)) else null
                    } else {
                        null
                    }
                }
                403 -> throw RuntimeException("GitHub API 访问频率受限，请稍后再试或直接打开网页查看")
                else -> throw RuntimeException("检查更新失败（HTTP $code）")
            }
        }
    }

    fun isNewerVersion(remoteTag: String, localVersion: String): Boolean {
        val r = parseSemver(remoteTag)
        val l = parseSemver(localVersion)
        val maxLen = maxOf(r.size, l.size)
        for (i in 0 until maxLen) {
            val rv = r.getOrElse(i) { 0 }
            val lv = l.getOrElse(i) { 0 }
            if (rv != lv) return rv > lv
        }
        return false
    }

    private fun parseSemver(raw: String): List<Int> {
        val cleaned = raw.trim().removePrefix("v").removePrefix("V").substringBefore("-")
        return cleaned.split('.').map { it.filter(Char::isDigit).toIntOrNull() ?: 0 }
    }

    /**
     * 下载 Release 附件到应用临时目录后通过 Root 复制到 /sdcard/Download/，
     * 避免 Android 11+ 存储分区权限弹窗；支持下载进度回调。
     */
    suspend fun downloadAssetToDownloads(
        cacheDir: File,
        asset: ReleaseAsset,
        onProgress: (Int) -> Unit,
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val safeName = asset.name.replace(Regex("[^a-zA-Z0-9._-]"), "_")
            val tmpFile = File(cacheDir, safeName)
            if (tmpFile.exists()) tmpFile.delete()

            var conn = openConnection(asset.downloadUrl, timeoutMs = 20_000)
            var redirects = 0
            while (conn.responseCode in listOf(301, 302, 303, 307, 308) && redirects < 5) {
                val loc = conn.getHeaderField("Location") ?: break
                conn.disconnect()
                conn = openConnection(loc, timeoutMs = 20_000)
                redirects++
            }
            if (conn.responseCode !in 200..299) {
                val code = conn.responseCode
                conn.disconnect()
                throw RuntimeException("下载失败（HTTP $code）")
            }

            val total = conn.contentLengthLong.takeIf { it > 0 } ?: asset.sizeBytes
            conn.inputStream.use { input ->
                FileOutputStream(tmpFile).use { output ->
                    val buf = ByteArray(16 * 1024)
                    var copied = 0L
                    var lastPct = -1
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        output.write(buf, 0, n)
                        copied += n
                        if (total > 0) {
                            val pct = ((copied * 100) / total).toInt().coerceIn(0, 100)
                            if (pct != lastPct) {
                                lastPct = pct
                                onProgress(pct)
                            }
                        }
                    }
                }
            }
            conn.disconnect()
            onProgress(100)

            val destPath = "/sdcard/Download/$safeName"
            val copyRes = RootShell.run(
                "mkdir -p /sdcard/Download && cp -f '${tmpFile.absolutePath}' '$destPath' && chmod 0644 '$destPath'",
                timeoutSec = 15L,
            )
            if (!copyRes.isSuccess) {
                // 无 Root 时保留在 cacheDir 并返回实际路径
                return@runCatching tmpFile.absolutePath
            }
            tmpFile.delete()
            destPath
        }
    }

    /**
     * 使用 Root 静默覆盖安装下载好的客户端 APK（无需手动找文件）。
     */
    suspend fun installApkViaRoot(apkPath: String): Result<String> = withContext(Dispatchers.IO) {
        val res = RootShell.run(
            "pm install -r '$apkPath' 2>&1",
            timeoutSec = 45L,
        )
        val out = (res.stdout + "\n" + res.stderr).trim()
        if (res.isSuccess && out.contains("Success", ignoreCase = true)) {
            Result.success("安装成功")
        } else {
            Result.failure(RuntimeException(out.ifBlank { "pm install 返回失败，请前往 $apkPath 手动点击安装" }))
        }
    }

    private fun parseRelease(obj: JSONObject): GitHubReleaseInfo {
        val tag = obj.optString("tag_name", "").trim()
        val name = obj.optString("name", tag).ifBlank { tag }
        val body = obj.optString("body", "").trim()
        val htmlUrl = obj.optString("html_url", RELEASES_URL).ifBlank { RELEASES_URL }
        val assetsArr = obj.optJSONArray("assets") ?: JSONArray()
        var apk: ReleaseAsset? = null
        var zip: ReleaseAsset? = null
        for (i in 0 until assetsArr.length()) {
            val a = assetsArr.optJSONObject(i) ?: continue
            val aName = a.optString("name", "")
            val aUrl = a.optString("browser_download_url", "")
            val aSize = a.optLong("size", 0L)
            if (aName.isBlank() || aUrl.isBlank()) continue
            val lower = aName.lowercase()
            if (lower.endsWith(".apk") && apk == null) {
                apk = ReleaseAsset(aName, aUrl, aSize)
            } else if (lower.endsWith(".zip") && zip == null) {
                zip = ReleaseAsset(aName, aUrl, aSize)
            }
        }
        return GitHubReleaseInfo(
            tagName = tag,
            title = name,
            body = body,
            htmlUrl = htmlUrl,
            apkAsset = apk,
            moduleZipAsset = zip,
        )
    }

    private fun openConnection(url: String, timeoutMs: Int = 10_000): HttpURLConnection {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = timeoutMs
        conn.readTimeout = timeoutMs
        conn.instanceFollowRedirects = true
        conn.setRequestProperty("User-Agent", USER_AGENT)
        conn.setRequestProperty("Accept", "application/vnd.github+json")
        return conn
    }

    private fun httpGet(url: String): Pair<Int, String> {
        val conn = openConnection(url)
        return try {
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            code to text
        } finally {
            conn.disconnect()
        }
    }
}
