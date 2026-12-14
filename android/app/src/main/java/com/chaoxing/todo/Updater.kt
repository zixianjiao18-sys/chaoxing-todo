package com.chaoxing.todo

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/**
 * 自更新：读 GitHub release 的 apk-latest，
 * 和本包编译时间（BuildConfig.BUILD_TIME）比，新就下载 + 拉起安装器。
 *
 * 没有版本号可用——这个项目每次 push 都直接覆盖同一个 release tag，
 * 所以用「release 的 updated_at > 本包编译时间」判断最准。
 */
object Updater {
    private const val OWNER = "zixianjiao18-sys"
    private const val REPO = "chaoxing-todo"
    private const val TAG = "apk-latest"
    private const val API = "https://api.github.com/repos/$OWNER/$REPO/releases/tags/$TAG"

    data class Info(val url: String, val sizeMb: Double, val releasedAt: String)

    /**
     * 有新版返回信息，否则 null（网络失败也返回 null，静默）
     *
     * 不能拿「编译时间」比 release 的 updated_at —— 上传总比编译晚几分钟，
     * 刚装完就会判定落后，于是永远提示有更新。
     * 应该比「本机这个包的安装时间」：release 传得比安装时间晚，才是真有新包。
     */
    fun check(ctx: Context): Info? {
        val conn = URL(API).openConnection() as HttpURLConnection
        conn.connectTimeout = 10000
        conn.readTimeout = 12000
        conn.setRequestProperty("User-Agent", "ChaoxingTodo/1.0")
        conn.setRequestProperty("Accept", "application/vnd.github+json")
        try {
            if (conn.responseCode !in 200..299) return null
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            val j = JSONObject(body)
            val updated = j.optString("updated_at")
            val assets = j.optJSONArray("assets") ?: return null

            // 优先 app-release.apk（R8 压到 1MB）；没有就退回第一个
            var asset: JSONObject? = null
            for (i in 0 until assets.length()) {
                val a = assets.optJSONObject(i) ?: continue
                if (a.optString("name").startsWith("app-release")) {
                    asset = a
                    break
                }
            }
            if (asset == null) asset = assets.optJSONObject(0) ?: return null

            val url = asset.optString("browser_download_url")
            if (url.isBlank()) return null
            val size = asset.optLong("size")

            val t = isoToMs(updated) ?: return null
            val lastUpdate = runCatching {
                ctx.packageManager.getPackageInfo(ctx.packageName, 0).lastUpdateTime
            }.getOrNull() ?: 0L
            // release 比本机安装还新才算有更新；60 秒容差避免时钟误差
            if (t <= lastUpdate + 60_000L) return null
            return Info(url, size / 1024.0 / 1024.0, updated)
        } catch (e: Exception) {
            return null
        } finally {
            conn.disconnect()
        }
    }

    private fun isoToMs(s: String): Long? = runCatching {
        val f = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)
        f.timeZone = TimeZone.getTimeZone("UTC")
        f.parse(s)?.time
    }.getOrNull()

    /**
     * 下载 APK。GitHub 直连在国内只有 20KB/s 量级，这里按顺序试加速镜像，
     * 第一个能出数据且不慢的就用它；每个源 8 秒内读不到 100KB 就换下一个。
     */
    suspend fun download(
        ctx: Context,
        url: String,
        onProgress: (pct: Int, kbPerSec: Long) -> Unit,
    ): File = withContext(Dispatchers.IO) {
        var last: Exception? = null
        for (prefix in MIRRORS) {
            val real = if (prefix.isEmpty()) url else prefix + url
            try {
                return@withContext fetch(ctx, real, onProgress)
            } catch (e: Exception) {
                last = e
            }
        }
        throw last ?: RuntimeException("下载失败：所有源都没响应")
    }

    private fun fetch(
        ctx: Context,
        url: String,
        onProgress: (Int, Long) -> Unit,
    ): File {
        val f = File(ctx.cacheDir, "update.apk")
        if (f.exists()) f.delete()
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 10000
        conn.readTimeout = 20000
        conn.instanceFollowRedirects = true
        conn.setRequestProperty("User-Agent", "ChaoxingTodo/1.0")
        try {
            val total = conn.contentLengthLong
            val t0 = System.currentTimeMillis()
            conn.inputStream.use { input ->
                f.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    var got = 0L
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        got += n
                        val elapsed = (System.currentTimeMillis() - t0).coerceAtLeast(1)
                        // got 字节 / elapsed 毫秒 = KB/s（近似，够显示用）
                        val kb = got / elapsed
                        if (total > 0) onProgress(((got * 100) / total).toInt(), kb)
                        // 8 秒还没下到 100KB → 这个源太慢，换下一个
                        if (elapsed > 8000 && got < 100 * 1024) {
                            throw RuntimeException("源太慢，换下一个")
                        }
                    }
                }
            }
        } finally {
            conn.disconnect()
        }
        return f
    }

    /** 加速镜像，按实测速度排序；空串 = 直连兜底 */
    private val MIRRORS = listOf(
        "https://gh-proxy.com/",
        "https://ghfast.top/",
        "",
    )

    /** 拉起系统安装器 */
    fun install(ctx: Context, file: File) {
        val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", file)
        val i = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        ctx.startActivity(i)
    }
}
