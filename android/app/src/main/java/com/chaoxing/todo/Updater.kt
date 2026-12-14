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

    /** 有新版返回信息，否则 null（网络失败也返回 null，静默） */
    fun check(): Info? {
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
            val asset = j.optJSONArray("assets")?.optJSONObject(0) ?: return null
            val url = asset.optString("browser_download_url")
            if (url.isBlank()) return null
            val size = asset.optLong("size")

            val t = isoToMs(updated) ?: return null
            // 差 2 分钟以上才算新版本，避免时钟误差误报
            if (t <= BuildConfig.BUILD_TIME + 120_000L) return null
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

    suspend fun download(ctx: Context, url: String, onProgress: (Int) -> Unit): File =
        withContext(Dispatchers.IO) {
            val f = File(ctx.cacheDir, "update.apk")
            if (f.exists()) f.delete()
            val conn = URL(url).openConnection() as HttpURLConnection
            conn.connectTimeout = 15000
            conn.readTimeout = 60000
            conn.instanceFollowRedirects = true
            conn.setRequestProperty("User-Agent", "ChaoxingTodo/1.0")
            try {
                val total = conn.contentLengthLong
                conn.inputStream.use { input ->
                    f.outputStream().use { out ->
                        val buf = ByteArray(64 * 1024)
                        var got = 0L
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                            got += n
                            if (total > 0) onProgress(((got * 100) / total).toInt())
                        }
                    }
                }
            } finally {
                conn.disconnect()
            }
            f
        }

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
