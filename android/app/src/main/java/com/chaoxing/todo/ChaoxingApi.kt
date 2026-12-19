package com.chaoxing.todo

import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.math.abs

/**
 * 学习通客户端（纯客户端抓取，任何人的账号登录后都能用自己的数据）
 *
 * 协议来自 xuexitong-cli 的真实账号实测：
 *  1. POST passport2/fanyalogin，uname/password 用 AES-128-CBC(key=iv) 加密
 *  2. cookie 里直接带 fid（学校统一认证时 /base 会 302 到学校 SSO，别去解析它）
 *  3. mooc2-ans/visit/courselistdata?courseType=1&courseFid=<fid> 拿课程
 *  4. 每门课：stucoursemiddle 页面里抠 workEnc/openc/enc → mooc2/work/list 拿作业
 *  5. 每份未交作业：详情页「作答时间 X 至 Y」拿截止时间
 *  6. 考试：mooc1-api/exam-ans/exam/test/examcode/examlist
 */

const val UA =
    "Mozilla/5.0 (Linux; Android 14; vivo V2309A) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"

private const val URL_LOGIN = "https://passport2.chaoxing.com/fanyalogin"
private const val URL_COURSELIST = "https://mooc2-ans.chaoxing.com/mooc2-ans/visit/courselistdata"
private const val URL_STUMIDDLE = "https://mooc1.chaoxing.com/visit/stucoursemiddle"
private const val URL_WORKLIST = "https://mooc1.chaoxing.com/mooc2/work/list"
private const val URL_EXAMLIST = "https://mooc1-api.chaoxing.com/exam-ans/exam/test/examcode/examlist"

data class Course(
    val name: String,
    val teacher: String,
    val courseid: String,
    val clazzid: String,
    val cpi: String,
)

/** HTTP 会话：手工维护 cookie（HttpURLConnection 不自带 jar）。加锁以便并发抓取。 */
class Session {
    private val lock = Any()
    private val cookies = LinkedHashMap<String, String>()

    fun cookie(name: String): String? = synchronized(lock) { cookies[name] }

    fun clear() = synchronized(lock) { cookies.clear() }

    private fun cookieHeader(): String? = synchronized(lock) {
        if (cookies.isEmpty()) null
        else cookies.entries.joinToString("; ") { "${it.key}=${it.value}" }
    }

    private fun absorb(conn: HttpURLConnection) = synchronized(lock) {
        val sets = conn.headerFields.entries
            .filter { it.key?.equals("Set-Cookie", ignoreCase = true) == true }
            .flatMap { it.value ?: emptyList() }
        for (raw in sets) {
            val kv = raw.substringBefore(';')
            val i = kv.indexOf('=')
            if (i > 0) cookies[kv.substring(0, i).trim()] = kv.substring(i + 1).trim()
        }
    }

    fun request(
        url: String,
        form: Map<String, String>? = null,
        referer: String? = null,
        extraHeaders: Map<String, String> = emptyMap(),
    ): String {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 15000
        conn.readTimeout = 25000
        conn.instanceFollowRedirects = true
        conn.requestMethod = if (form == null) "GET" else "POST"
        conn.setRequestProperty("User-Agent", UA)
        conn.setRequestProperty("Accept-Language", "zh-CN,zh;q=0.9")
        referer?.let { conn.setRequestProperty("Referer", it) }
        cookieHeader()?.let { conn.setRequestProperty("Cookie", it) }
        extraHeaders.forEach { (k, v) -> conn.setRequestProperty(k, v) }

        if (form != null) {
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
            val body = form.entries.joinToString("&") {
                "${URLEncoder.encode(it.key, "UTF-8")}=${URLEncoder.encode(it.value, "UTF-8")}"
            }
            conn.outputStream.use { it.write(body.toByteArray()) }
        }

        try {
            absorb(conn)
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader()?.use { it.readText() } ?: ""
            if (code !in 200..299) {
                throw RuntimeException("HTTP $code ${text.take(100)}")
            }
            return text
        } finally {
            conn.disconnect()
        }
    }

    /** multipart/form-data 上传单个文件（云盘传图用） */
    fun upload(
        url: String,
        field: String,
        fileName: String,
        contentType: String,
        bytes: ByteArray,
        referer: String? = null,
        fields: Map<String, String> = emptyMap(),
    ): String {
        val boundary = "----CxTodoBoundary" + System.nanoTime()
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 15000
        conn.readTimeout = 30000
        conn.requestMethod = "POST"
        conn.doOutput = true
        conn.setRequestProperty("User-Agent", UA)
        conn.setRequestProperty("Accept-Language", "zh-CN,zh;q=0.9")
        referer?.let { conn.setRequestProperty("Referer", it) }
        cookieHeader()?.let { conn.setRequestProperty("Cookie", it) }
        conn.setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")

        val textParts = fields.entries.joinToString("") { (k, v) ->
            "--$boundary\r\n" +
                    "Content-Disposition: form-data; name=\"$k\"\r\n\r\n" +
                    "$v\r\n"
        }.toByteArray(Charsets.UTF_8)
        val head = ("--$boundary\r\n" +
                "Content-Disposition: form-data; name=\"$field\"; filename=\"$fileName\"\r\n" +
                "Content-Type: $contentType\r\n\r\n").toByteArray(Charsets.UTF_8)
        val tail = "\r\n--$boundary--\r\n".toByteArray(Charsets.UTF_8)

        try {
            conn.outputStream.use { out ->
                out.write(textParts)
                out.write(head)
                out.write(bytes)
                out.write(tail)
            }
            absorb(conn)
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader()?.use { it.readText() } ?: ""
            if (code !in 200..299) {
                throw RuntimeException("HTTP $code ${text.take(100)}")
            }
            return text
        } finally {
            conn.disconnect()
        }
    }
}

// ───────────────────────── 工具 ─────────────────────────

private const val AES_KEY = "u2oh6Vu^HWe4_AES"

fun aesEncrypt(text: String): String {
    val key = AES_KEY.toByteArray(Charsets.UTF_8)
    val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
    cipher.init(
        Cipher.ENCRYPT_MODE,
        SecretKeySpec(key, "AES"),
        IvParameterSpec(key),
    )
    return Base64.encodeToString(cipher.doFinal(text.toByteArray(Charsets.UTF_8)), Base64.NO_WRAP)
}

fun hiddenValue(html: String, id: String): String {
    val a = Regex("""id="$id"[^>]*value="([^"]*)"""").find(html)
    if (a != null) return a.groupValues[1]
    val b = Regex("""value="([^"]*)"[^>]*id="$id"""").find(html)
    return b?.groupValues?.get(1) ?: ""
}

fun stripTags(html: String): String =
    html.replace(Regex("""<script[\s\S]*?</script>|<style[\s\S]*?</style>"""), " ")
        .replace(Regex("<[^>]+>"), " ")
        .replace("&nbsp;", " ")
        .replace("&amp;", "&")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace(Regex("\\s+"), " ")
        .trim()

/** "12-31 23:59"（详情页没有年份）→ 补一个离今天最近的年份 */
fun fixYear(mdhm: String): String {
    val m = Regex("""(\d{1,2})-(\d{1,2})\s+(\d{1,2}):(\d{2})""").find(mdhm) ?: return ""
    val mo = m.groupValues[1].toInt()
    val d = m.groupValues[2].toInt()
    val hh = m.groupValues[3].toInt()
    val mm = m.groupValues[4].toInt()
    val nowMs = System.currentTimeMillis()
    val year = Calendar.getInstance().get(Calendar.YEAR)

    var best: Long = 0
    var bestDiff = Long.MAX_VALUE
    for (y in intArrayOf(year - 1, year, year + 1)) {
        val cal = Calendar.getInstance().apply {
            set(y, mo - 1, d, hh, mm, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val t = cal.timeInMillis
        val diff = abs(t - nowMs)
        if (diff < bestDiff) {
            bestDiff = diff
            best = t
        }
    }
    return SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.CHINA).format(best)
}

// ───────────────────────── 抓取结果 ─────────────────────────

data class FetchResult(
    val homework: List<Todo>,
    val exams: List<Todo>,
    val courseCount: Int = 0,
)

/** 一条待办（作业或考试） */
data class Todo(
    val course: String = "",
    val title: String = "",
    val due: String = "",
    val end: String = "",
    val kind: String = "作业",
    val status: String = "",
    val url: String = "",
) {
    val isExam: Boolean get() = kind == "考试"
    /** 老师批完了 —— App 里直接不显示 */
    val isFinished: Boolean get() = statusFinished(status)
    /** 交了但还没批 —— 单独折叠一栏 */
    val isSubmitted: Boolean get() = statusSubmitted(status)
    /** 还没交 —— 主列表 */
    val isTodo: Boolean get() = statusTodo(status)
    /** 排序用：作业看截止，考试看开考 */
    val sortMs: Long get() = parseTime(due)
    /** 倒计时用：考试看结束，作业看截止 */
    val targetMs: Long get() = if (end.isNotBlank()) parseTime(end) else parseTime(due)
    val label: String get() = if (course.isNotBlank()) course else if (isExam) "考试" else "作业"
}

fun parseTime(s: String): Long =
    runCatching { SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.CHINA).parse(s)?.time ?: 0L }
        .getOrDefault(0L)

class ChaoxingApi {

    val session = Session()

    /** 登录，成功返回 fid；失败抛异常（消息可直接展示给用户） */
    fun login(phone: String, password: String): String {
        val body = session.request(
            URL_LOGIN,
            form = mapOf(
                "fid" to "-1",
                "uname" to aesEncrypt(phone.trim()),
                "password" to aesEncrypt(password),
                "refer" to "https%3A%2F%2Fi.chaoxing.com",
                "t" to "true",
                "forbidotherlogin" to "0",
                "validate" to "",
                "doubleFactorLogin" to "0",
                "independentId" to "0",
            ),
            referer = "https://passport2.chaoxing.com/login?fid=&refer=http://i.chaoxing.com",
        )
        val j = runCatching { JSONObject(body) }.getOrNull()
            ?: throw RuntimeException("登录响应异常：${body.take(100)}")
        if (!j.optBoolean("status", false)) {
            val msg = j.optString("msg2").ifBlank { j.optString("msg") }.ifBlank { "账号或密码错误" }
            throw RuntimeException(msg)
        }
        return session.cookie("fid") ?: ""
    }

    /**
     * 课程列表，只保留「最新的一批」。
     *
     * courselistdata 会返回你**所有学期**的课（实测 55 门，一学期通常十几门）。
     * 挨个抓作业纯属浪费——真正要盯的只有本学期那十几门。
     *
     * 学习通的 courseid 是全局自增的，越大越新；实测本学期和新学期之间有
     * 明显断档（2658xxxxx → 2607xxxxx），所以按 id 降序取前 limit 门。
     * limit <= 0 表示全抓。
     *
     * （课表接口 kb.chaoxing.com/pc/curriculum/getMyLessons 在本校返回 0 节课，
     * 页面 HTML 里也没有学期分组，所以只能靠 id 排序这个信号。）
     */
    fun courses(limit: Int = DEFAULT_COURSE_LIMIT): List<Course> {
        val fid = session.cookie("fid") ?: ""
        if (fid.isBlank()) throw RuntimeException("登录态丢失，请重新登录")
        val html = session.request("$URL_COURSELIST?courseType=1&courseFid=$fid")
        val all = ArrayList<Course>()
        val seen = HashSet<String>()
        for (m in Regex("""stucoursemiddle\?courseid=(\d+)&clazzid=(\d+)&cpi=(\d+)""").findAll(html)) {
            val (cid, clazz, cpi) = m.destructured
            val key = "$cid|$clazz|$cpi"
            if (!seen.add(key)) continue
            val seg = html.substring(m.range.last, minOf(html.length, m.range.last + 2500))
            val nm = Regex("""course-name[^>]*title="([^"]+)"""").find(seg)?.groupValues?.get(1)
            val teacher = Regex("""<p class="line2 color3"[^>]*title="([^"]+)"""")
                .find(seg)?.groupValues?.get(1)?.trim() ?: ""
            all.add(Course(nm ?: "?", teacher, cid, clazz, cpi))
        }

        val sorted = all.sortedByDescending { it.courseid.toLongOrNull() ?: 0L }
        return if (limit <= 0 || sorted.size <= limit) sorted else sorted.take(limit)
    }

    /** 单门课的未交作业（带截止时间） */
    fun homeworkOf(c: Course): List<Todo> {
        val page = session.request(
            "$URL_STUMIDDLE?courseid=${c.courseid}&clazzid=${c.clazzid}&cpi=${c.cpi}&ismooc2=1&v=2"
        )
        val workEnc = hiddenValue(page, "workEnc")
        if (workEnc.isBlank()) return emptyList()          // 这门课没开作业功能
        val openc = hiddenValue(page, "openc")
        val pageEnc = hiddenValue(page, "enc")

        val html = session.request(
            "$URL_WORKLIST?courseId=${c.courseid}&classId=${c.clazzid}&cpi=${c.cpi}" +
                    "&ut=s&openc=$openc&enc=$workEnc&t=${System.currentTimeMillis()}" +
                    "&stuenc=$pageEnc&isdisplaytable=2",
            referer = "https://mooc1.chaoxing.com/visit/stucoursemiddle",
        )
        if ("没有此页面访问权限" in html) return emptyList()

        val re = Regex(
            """<li onclick="goTask\(this\);" data="([^"]+)"[\s\S]*?""" +
                    """<p class="overHidden2 fl">([^<]+)</p>[\s\S]*?""" +
                    """<p class="status fl">([^<]*)</p>"""
        )
        val out = ArrayList<Todo>()
        for (m in re.findAll(html)) {
            val url = java.net.URLDecoder.decode(m.groupValues[1], "UTF-8")
            val title = stripTags(m.groupValues[2])
            val status = stripTags(m.groupValues[3])
            val pending = statusTodo(status)

            // 已完成的也收着（App 里折叠起来），但不再为它请求详情页：
            // 26 门课 × 一堆旧作业 = 几百次请求，会拖慢到无法用。
            var due = ""
            if (pending && url.startsWith("http")) {
                due = runCatching { deadlineOf(url) }.getOrDefault("")
            }
            out.add(
                Todo(
                    course = c.name,
                    title = title,
                    due = due,
                    end = "",
                    kind = "作业",
                    status = status,
                    url = url,
                )
            )
        }
        return out
    }

    /**
     * 泛雅3 的 AI 实践（activeType = 77）。
     *
     * 它不出现在 mooc2/work/list 的作业列表里，得单独走
     * fanya3/s/activityList 拿 data.activeList。
     * aiEvaluateAnswerStatus == 2 表示已完成。
     */
    fun aiPracticesOf(c: Course): List<Todo> {
        val url = "https://mooc2-ans.chaoxing.com/mooc2-ans/fanya3/s/activityList" +
                "?courseId=${c.courseid}&clazzId=${c.clazzid}&cpi=${c.cpi}"
        val body = runCatching { session.request(url) }.getOrNull() ?: return emptyList()
        val root = runCatching { JSONObject(body) }.getOrNull() ?: return emptyList()
        val list = root.optJSONObject("data")?.optJSONArray("activeList") ?: return emptyList()
        val out = ArrayList<Todo>()
        val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.CHINA)
        for (i in 0 until list.length()) {
            val a = list.optJSONObject(i) ?: continue
            val activeType = a.optInt("activeType", a.optInt("type", 0))
            if (activeType != 77) continue
            val title = a.optString("nameOne").ifBlank { a.optString("name") }
                .ifBlank { a.optString("title") }
            if (title.isBlank()) continue

            val content = runCatching { JSONObject(a.optString("content")) }.getOrNull()
            var link = content?.optString("stuUrl").orEmpty()
            if (link.isBlank()) {
                val sc = runCatching {
                    JSONObject(content?.optString("sourceConfig").orEmpty())
                }.getOrNull()
                val uuid = sc?.optString("publishRelationUuid").orEmpty()
                if (uuid.isNotBlank()) {
                    link = "https://mooc2-ans.chaoxing.com/mooc2-ans/ai-evaluate/v2/answer" +
                            "?courseid=${c.courseid}&clazzid=${c.clazzid}&cpi=${c.cpi}" +
                            "&publishRelationUuid=$uuid"
                }
            }
            val endMs = a.optLong("endTime", 0L)
            val due = if (endMs > 0L) fmt.format(Date(endMs)) else ""
            val done = a.optInt("aiEvaluateAnswerStatus", 0) == 2
            out.add(
                Todo(
                    course = c.name,
                    title = title,
                    due = due,
                    end = "",
                    kind = "AI实践",
                    status = if (done) "已完成" else "AI实践",
                    url = link,
                )
            )
        }
        return out
    }

    /** 作业详情页里的「作答时间 A 至 B」→ B 就是截止时间 */
    private fun deadlineOf(url: String): String {
        val text = stripTags(session.request(url))
        val m = Regex(
            """作答时间[:：]\s*(\d{1,2}-\d{1,2}\s+\d{1,2}:\d{2})\s*至\s*(\d{1,2}-\d{1,2}\s+\d{1,2}:\d{2})"""
        ).find(text) ?: return ""
        return fixYear(m.groupValues[2])
    }

    fun exams(): List<Todo> {
        val html = session.request(URL_EXAMLIST, referer = "https://mooc1.chaoxing.com/")
        val out = ArrayList<Todo>()
        for (tr in Regex("""<tr[^>]*class="dataTr"[^>]*>([\s\S]*?)</tr>""").findAll(html)) {
            val tds = Regex("""<td[^>]*>([\s\S]*?)</td>""").findAll(tr.groupValues[1])
                .map { stripTags(it.groupValues[1]) }.toList()
            if (tds.size < 8) continue
            val name = tds[1]
            val timeS = tds[2]
            if (name.isBlank()) continue

            val startM = Regex("""(\d{4}-\d{2}-\d{2})\s+(\d{1,2}:\d{2})""").find(timeS) ?: continue
            val start = "${startM.groupValues[1]} ${startM.groupValues[2]}"
            val endM = Regex("""至\s*(\d{4}-\d{2}-\d{2})\s+(\d{1,2}:\d{2})""").find(timeS)
            val end = if (endM != null) "${endM.groupValues[1]} ${endM.groupValues[2]}" else start

            val answer = tds.getOrElse(5) { "" }
            out.add(
                Todo(
                    course = "",
                    title = name,
                    due = start,
                    end = end,
                    kind = "考试",
                    status = answer,
                    url = "https://mooc1.chaoxing.com/",
                )
            )
        }
        return out
    }

    /**
     * 全量抓一遍；onProgress(已完成课程数, 总课程数, 当前课程名)
     *
     * 26 门课串行要 1~3 分钟，这里 4 路并发，压到 30~60 秒。
     * 每门课内部仍然是串行（课程页 → 作业列表 → 详情），不会被学习通判成异常并发。
     */
    suspend fun fetchAll(
        courseLimit: Int = DEFAULT_COURSE_LIMIT,
        onProgress: (Int, Int, String) -> Unit,
    ): FetchResult = coroutineScope {
        val cs = courses(courseLimit)
        val total = cs.size
        val counter = AtomicInteger(0)
        val sem = Semaphore(PARALLEL)

        val parts = cs.map { c ->
            async(Dispatchers.IO) {
                sem.withPermit {
                    val rows = runCatching { homeworkOf(c) }.getOrDefault(emptyList()) +
                            runCatching { aiPracticesOf(c) }.getOrDefault(emptyList())
                    onProgress(counter.incrementAndGet(), total, c.name)
                    rows
                }
            }
        }.awaitAll()

        onProgress(total, total, "考试")
        val ex = runCatching { exams() }.getOrDefault(emptyList())
        FetchResult(parts.flatten(), ex, total)
    }

    companion object {
        /** 并发课程数：太大容易被学习通限流，4 是实测比较稳的值 */
        private const val PARALLEL = 4

        /** 默认只抓最新的这么多门课（一学期通常十几门，20 留足余量） */
        const val DEFAULT_COURSE_LIMIT = 20
    }
}

// 学习通作业状态：未交 / 已提交 / 已完成 / 已批阅 / 已通过 …
// 用户要求：批完的（已完成）不管；已提交但还没批的（待批阅）要留着看
private val FINISHED_WORDS = listOf("已完成", "已批阅", "已通过", "已评分", "已阅", "已结束")
private val SUBMITTED_WORDS = listOf("已提交", "待批阅", "已交")

fun statusFinished(s: String): Boolean {
    val t = s.trim()
    if (t.isEmpty()) return false
    if (t.matches(Regex("""\d+(\.\d+)?"""))) return true      // 考试出分了
    return FINISHED_WORDS.any { t.contains(it) }
}

fun statusSubmitted(s: String): Boolean {
    val t = s.trim()
    return t.isNotEmpty() && !statusFinished(t) && SUBMITTED_WORDS.any { t.contains(it) }
}

/** 还需要动手做（没交 / 未开始） */
fun statusTodo(s: String): Boolean = !statusFinished(s) && !statusSubmitted(s)
