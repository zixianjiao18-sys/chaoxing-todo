package com.chaoxing.todo

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Locale
import kotlin.math.abs

// ───────────────────────── 数据源 ─────────────────────────
private const val DATA_URL = "https://zixianjiao18-sys.github.io/chaoxing-todo/data.json"
private const val PREFS = "todo"
private const val CACHE_KEY = "cache"

// ───────────────────────── 配色 ─────────────────────────
private val BG = Color(0xFF0B0D12)
private val CARD = Color(0xFF161A22)
private val CARD_ON = Color(0xFF1D222C)
private val LINE = Color(0xFF242A36)
private val LINE_ON = Color(0xFF3A4254)
private val TX = Color(0xFFE8EAED)
private val DIM = Color(0xFF8B93A3)
private val BLUE = Color(0xFF5B9DFF)
private val PURPLE = Color(0xFFA78BFA)
private val RED = Color(0xFFFF4D4F)
private val ORANGE = Color(0xFFFF9F0A)
private val YELLOW = Color(0xFFFFD60A)
private val CHIP = Color(0xFF232936)
private val CHIP_ON = Color(0xFF2A3040)

// ───────────────────────── 模型 ─────────────────────────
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
    val sortMs: Long get() = parseTime(due)
    val targetMs: Long get() = if (end.isNotBlank()) parseTime(end) else parseTime(due)
    val label: String get() = if (course.isNotBlank()) course else if (isExam) "考试" else "作业"
}

data class Payload(val updated: String, val hw: List<Todo>, val exam: List<Todo>)

/** 列表里的一行：待办 + 距离目标的毫秒数 + 是否已过 */
private data class Entry(val t: Todo, val left: Long, val over: Boolean)

private fun parseTime(s: String): Long =
    runCatching { SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.CHINA).parse(s)?.time ?: 0L }
        .getOrDefault(0L)

private fun fmtShort(s: String): String =
    if (s.length >= 16) s.substring(5, 10).replace("-", "/") + " " + s.substring(11) else s

private fun human(ms: Long): String {
    val past = ms < 0
    val s = abs(ms)
    val d = s / 86_400_000L
    val h = (s % 86_400_000L) / 3_600_000L
    val m = (s % 3_600_000L) / 60_000L
    val t = when {
        d == 0L && h == 0L -> "$m 分钟"
        d == 0L -> "$h 小时"
        h == 0L -> "$d 天"
        else -> "$d 天 $h 小时"
    }
    return (if (past) "逾期 " else "剩 ") + t
}

private fun JSONArray?.toTodoList(): List<Todo> {
    if (this == null) return emptyList()
    val out = ArrayList<Todo>(length())
    for (i in 0 until length()) {
        val o = optJSONObject(i) ?: continue
        out.add(
            Todo(
                course = o.optString("course", ""),
                title = o.optString("title", ""),
                due = o.optString("due", ""),
                end = o.optString("end", ""),
                kind = o.optString("kind", "作业"),
                status = o.optString("status", ""),
                url = o.optString("url", ""),
            )
        )
    }
    return out
}

private fun parsePayload(text: String): Payload {
    val o = JSONObject(text)
    return Payload(
        updated = o.optString("updated", ""),
        hw = o.optJSONArray("hw").toTodoList(),
        exam = o.optJSONArray("exam").toTodoList(),
    )
}

private suspend fun fetchJson(url: String): String = withContext(Dispatchers.IO) {
    val conn = URL(url).openConnection() as HttpURLConnection
    conn.connectTimeout = 15000
    conn.readTimeout = 15000
    conn.requestMethod = "GET"
    conn.setRequestProperty("User-Agent", "ChaoxingTodo/1.0")
    conn.setRequestProperty("Cache-Control", "no-cache")
    try {
        conn.inputStream.bufferedReader().use { it.readText() }
    } finally {
        conn.disconnect()
    }
}

// ───────────────────────── Activity ─────────────────────────
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { App() }
    }
}

@Composable
fun App() {
    val ctx = LocalContext.current
    var data by remember { mutableStateOf<Payload?>(null) }
    var loading by remember { mutableStateOf(true) }
    var note by remember { mutableStateOf<String?>(null) }
    var reload by remember { mutableStateOf(0) }
    var tab by remember { mutableStateOf(0) }

    LaunchedEffect(reload) {
        loading = true
        note = null
        try {
            val text = fetchJson(DATA_URL)
            data = parsePayload(text)
            ctx.getSharedPreferences(PREFS, 0).edit().putString(CACHE_KEY, text).apply()
        } catch (e: Exception) {
            val cache = ctx.getSharedPreferences(PREFS, 0).getString(CACHE_KEY, null)
            if (cache != null) {
                data = parsePayload(cache)
                note = "离线缓存，下拉刷新重试"
            } else {
                note = "加载失败：${e.message ?: "网络错误"}"
            }
        } finally {
            loading = false
        }
    }

    val hw = data?.hw ?: emptyList()
    val exam = data?.exam ?: emptyList()
    val list = if (tab == 0) hw else exam

    Column(Modifier.fillMaxSize().background(BG)) {

        // 标题
        Row(
            Modifier.fillMaxWidth().padding(start = 20.dp, end = 12.dp, top = 20.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text("学习通待办", color = TX, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(5.dp))
                Text(
                    if (data == null) "正在加载…" else "更新于 ${data!!.updated} · 共 ${hw.size + exam.size} 项",
                    color = DIM, fontSize = 12.sp,
                )
            }
            Text(
                "刷新", color = BLUE, fontSize = 14.sp, fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .clickable { reload += 1 }
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            )
        }

        // Tab
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            TabButton("作业", hw.size, tab == 0, BLUE, Modifier.weight(1f)) { tab = 0 }
            TabButton("考试", exam.size, tab == 1, PURPLE, Modifier.weight(1f)) { tab = 1 }
        }

        when {
            loading && data == null -> CenterBox { CircularProgressIndicator(color = BLUE) }

            note != null && data == null -> CenterBox {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(note!!, color = RED, fontSize = 14.sp)
                    Spacer(Modifier.height(14.dp))
                    Text(
                        "重试", color = BLUE, fontSize = 15.sp, fontWeight = FontWeight.Bold,
                        modifier = Modifier
                            .clip(RoundedCornerShape(12.dp))
                            .background(CARD_ON)
                            .clickable { reload += 1 }
                            .padding(horizontal = 24.dp, vertical = 10.dp),
                    )
                }
            }

            else -> TodoList(list, tab, note)
        }
    }
}

@Composable
private fun TabButton(
    text: String,
    count: Int,
    selected: Boolean,
    accent: Color,
    modifier: Modifier,
    onClick: () -> Unit,
) {
    Column(
        modifier
            .clip(RoundedCornerShape(14.dp))
            .background(if (selected) CARD_ON else CARD)
            .border(1.dp, if (selected) LINE_ON else LINE, RoundedCornerShape(14.dp))
            .clickable { onClick() }
            .padding(vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text,
                color = if (selected) accent else DIM,
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold,
            )
            Spacer(Modifier.width(6.dp))
            Box(
                Modifier
                    .clip(RoundedCornerShape(9.dp))
                    .background(if (selected) accent.copy(alpha = 0.22f) else CHIP_ON)
                    .padding(horizontal = 7.dp, vertical = 1.dp),
            ) {
                Text(
                    count.toString(),
                    color = if (selected) accent else TX,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        Box(
            Modifier
                .width(36.dp)
                .height(3.dp)
                .clip(RoundedCornerShape(2.dp))
                .background(if (selected) accent else Color.Transparent),
        )
    }
}

@Composable
private fun CenterBox(content: @Composable () -> Unit) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { content() }
}

@Composable
private fun TodoList(list: List<Todo>, tab: Int, note: String?) {
    val now = System.currentTimeMillis()

    if (list.isEmpty()) {
        CenterBox {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text("🎉", fontSize = 44.sp)
                Spacer(Modifier.height(14.dp))
                Text(
                    if (tab == 0) "没有没交的作业" else "没有要考的试",
                    color = DIM, fontSize = 15.sp,
                )
            }
        }
        return
    }

    val rows = list
        .sortedBy { it.sortMs }
        .map { Entry(it, it.targetMs - now, it.targetMs - now < 0) }

    val groups = listOf(
        "已过期" to rows.filter { it.over },
        "今天之内" to rows.filter { !it.over && it.left < 86_400_000L },
        "3 天内" to rows.filter { !it.over && it.left >= 86_400_000L && it.left < 259_200_000L },
        "一周内" to rows.filter { !it.over && it.left >= 259_200_000L && it.left < 604_800_000L },
        "更远" to rows.filter { !it.over && it.left >= 604_800_000L },
    ).filter { it.second.isNotEmpty() }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 28.dp),
    ) {
        if (note != null) {
            item {
                Text(note, color = ORANGE, fontSize = 12.sp, modifier = Modifier.padding(vertical = 6.dp))
            }
        }
        groups.forEach { (name, sub) ->
            item(key = "h_$name") { GroupHeader(name, sub.size) }
            // 用 index 兜底：同名同截止的作业不会撞 key 崩掉
            itemsIndexed(sub, key = { i, e -> "${e.t.course}|${e.t.title}|${e.t.due}|$i" }) { _, e ->
                TodoCard(e.t, e.left, e.over)
            }
        }
    }
}

@Composable
private fun GroupHeader(name: String, count: Int) {
    Row(
        Modifier.fillMaxWidth().padding(top = 14.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("$name（$count）", color = DIM, fontSize = 12.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.width(8.dp))
        Box(Modifier.weight(1f).height(1.dp).background(LINE))
    }
}

@Composable
private fun TodoCard(t: Todo, left: Long, over: Boolean) {
    val ctx = LocalContext.current
    val accent = when {
        over -> RED
        left < 86_400_000L -> ORANGE
        left < 259_200_000L -> YELLOW
        else -> if (t.isExam) PURPLE else BLUE
    }

    Box(
        Modifier
            .fillMaxWidth()
            .padding(bottom = 10.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(CARD)
            .border(1.dp, LINE, RoundedCornerShape(16.dp))
            .drawBehind { drawRect(color = accent, size = Size(4.dp.toPx(), size.height)) }
            .clickable(enabled = t.url.isNotBlank()) {
                runCatching {
                    ctx.startActivity(
                        Intent(Intent.ACTION_VIEW, Uri.parse(t.url))
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                }
            }
            .padding(start = 16.dp, end = 14.dp, top = 14.dp, bottom = 13.dp),
    ) {
        Column {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    t.label,
                    color = accent,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Text(human(left), color = accent, fontSize = 13.sp, fontWeight = FontWeight.Bold)
            }
            Spacer(Modifier.height(7.dp))
            Text(
                t.title,
                color = TX,
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(9.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    (if (t.isExam) "考试 " else "截止 ") + fmtShort(t.due),
                    color = DIM,
                    fontSize = 12.sp,
                )
                Spacer(Modifier.width(8.dp))
                if (over) Chip("已过期", RED, RED.copy(alpha = 0.16f))
                if (t.status.isNotBlank()) {
                    Spacer(Modifier.width(6.dp))
                    Chip(t.status, DIM, CHIP)
                }
            }
        }
    }
}

@Composable
private fun Chip(text: String, fg: Color, bg: Color) {
    Box(
        Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(bg)
            .padding(horizontal = 6.dp, vertical = 1.dp),
    ) {
        Text(text, color = fg, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
    }
}
