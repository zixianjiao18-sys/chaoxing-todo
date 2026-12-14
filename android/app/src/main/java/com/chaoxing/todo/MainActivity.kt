package com.chaoxing.todo

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs

// ───────────────────────── 本地存储 ─────────────────────────
private const val PREFS = "todo"
private const val K_PHONE = "phone"
private const val K_PWD = "pwd"
private const val K_CACHE = "cache"
private const val K_LAST_FETCH = "last_fetch"

/** 缓存新鲜多久就不再自动重抓（用户下拉仍会强制刷新） */
private const val FRESH_MS = 30 * 60 * 1000L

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
private val GREEN = Color(0xFF4ADE80)

// ───────────────────────── 模型 ─────────────────────────
data class Payload(val updated: String, val hw: List<Todo>, val exam: List<Todo>)

private data class Entry(val t: Todo, val left: Long, val over: Boolean)

private fun fmtShort(s: String): String =
    if (s.length >= 16) s.substring(5, 10).replace("-", "/") + " " + s.substring(11) else s

private fun human(ms: Long): String {
    val past = ms < 0
    val total = abs(ms)
    val d = total / 86_400_000L
    val h = (total % 86_400_000L) / 3_600_000L
    val m = (total % 3_600_000L) / 60_000L
    val t = when {
        d == 0L && h == 0L -> "$m 分钟"
        d == 0L -> "$h 小时"
        h == 0L -> "$d 天"
        else -> "$d 天 $h 小时"
    }
    return (if (past) "逾期 " else "剩 ") + t
}

private fun Payload.toJson(): String {
    fun arr(l: List<Todo>): JSONArray {
        val a = JSONArray()
        l.forEach { t ->
            a.put(
                JSONObject().apply {
                    put("course", t.course); put("title", t.title); put("due", t.due)
                    put("end", t.end); put("kind", t.kind); put("status", t.status)
                    put("url", t.url)
                }
            )
        }
        return a
    }
    return JSONObject().apply {
        put("updated", updated); put("hw", arr(hw)); put("exam", arr(exam))
    }.toString()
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

// ───────────────────────── 打开学习通 ─────────────────────────
private fun openChaoxing(ctx: Context, url: String) {
    if (url.isBlank()) return
    val view = Intent(Intent.ACTION_VIEW, Uri.parse(url))
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    // 装了学习通就优先交给它，点进去直接是那份作业
    val pkg = "com.chaoxing.mobile"
    val installed = runCatching { ctx.packageManager.getPackageInfo(pkg, 0) }.isSuccess
    if (installed) {
        view.setPackage(pkg)
        if (view.resolveActivity(ctx.packageManager) != null) {
            runCatching { ctx.startActivity(view) }
            return
        }
        view.setPackage(null)
    }
    runCatching { ctx.startActivity(Intent.createChooser(view, "打开作业")) }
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
    val scope = rememberCoroutineScope()
    val prefs = remember { ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE) }

    var phone by remember { mutableStateOf(prefs.getString(K_PHONE, "") ?: "") }
    var pwd by remember { mutableStateOf(prefs.getString(K_PWD, "") ?: "") }

    var loggedIn by remember { mutableStateOf(false) }
    var data by remember { mutableStateOf<Payload?>(null) }
    var busy by remember { mutableStateOf(false) }
    var progress by remember { mutableStateOf(0f) }
    var progressText by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var note by remember { mutableStateOf<String?>(null) }
    var tab by remember { mutableStateOf(0) }
    var showLogout by remember { mutableStateOf(false) }

    var calOk by remember { mutableStateOf(CalendarSync.hasPermission(ctx)) }
    var calNote by remember { mutableStateOf<String?>(null) }

    var updateInfo by remember { mutableStateOf<Updater.Info?>(null) }
    var updating by remember { mutableStateOf(false) }
    var updatePct by remember { mutableStateOf(0) }

    val calPermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { res ->
        val ok = res.values.all { it }
        calOk = ok
        if (ok) {
            scope.launch {
                calNote = withContext(Dispatchers.IO) {
                    CalendarSync.sync(ctx, data?.hw.orEmpty() + data?.exam.orEmpty())
                }
            }
        } else {
            calNote = "没给日历权限，到期不会提醒你"
        }
    }

    fun fetchAll(p: String, pw: String) {
        if (busy) return
        busy = true
        error = null
        note = null
        progress = 0f
        progressText = "正在登录…"
        scope.launch {
            val api = ChaoxingApi()
            try {
                withContext(Dispatchers.IO) { api.login(p, pw) }
                loggedIn = true
                progressText = "正在获取课程…"
                val res = withContext(Dispatchers.IO) {
                    api.fetchAll { done, total, name ->
                        // 并发抓取时这个回调来自多个线程，切回主线程改状态
                        scope.launch {
                            progress = if (total == 0) 0f else done.toFloat() / total
                            progressText = "抓取 $done/$total · $name"
                        }
                    }
                }
                val payload = Payload(
                    updated = SimpleDateFormat("MM-dd HH:mm", Locale.CHINA).format(Date()),
                    hw = res.homework,
                    exam = res.exams,
                )
                data = payload
                prefs.edit()
                    .putString(K_CACHE, payload.toJson())
                    .putLong(K_LAST_FETCH, System.currentTimeMillis())
                    .apply()
                loggedIn = true
                note = "本学期 ${res.courseCount} 门课 · " +
                        "${res.homework.size} 项作业、${res.exams.size} 场考试"

                // 顺手写进系统日历（提前 24h / 2h 提醒）
                if (CalendarSync.hasPermission(ctx)) {
                    calNote = withContext(Dispatchers.IO) {
                        CalendarSync.sync(ctx, res.homework + res.exams)
                    }
                }
            } catch (e: Exception) {
                error = e.message ?: "抓取失败"
                if (data == null) loggedIn = false
            } finally {
                busy = false
                progressText = ""
            }
        }
    }

    // 有缓存凭据 → 先渲染缓存，再自动登录并抓一次
    LaunchedEffect(Unit) {
        prefs.getString(K_CACHE, null)?.let {
            runCatching { parsePayload(it) }.getOrNull()?.let { p -> data = p }
        }
        val p0 = prefs.getString(K_PHONE, "").orEmpty()
        val pw0 = prefs.getString(K_PWD, "").orEmpty()
        if (p0.isNotBlank() && pw0.isNotBlank()) {
            loggedIn = true
            val last = prefs.getLong(K_LAST_FETCH, 0L)
            val fresh = System.currentTimeMillis() - last < FRESH_MS
            if (fresh && data != null) {
                // 半小时内刚抓过，直接看缓存，别每次都白等一轮
                note = "缓存于 ${data?.updated} · 下拉可立即刷新"
            } else {
                fetchAll(p0, pw0)
            }
        }
    }

    // 静默检查有没有新版（失败就算了，不打扰）
    LaunchedEffect(Unit) {
        updateInfo = withContext(Dispatchers.IO) { Updater.check() }
    }

    if (!loggedIn) {
        LoginScreen(
            phone = phone,
            pwd = pwd,
            onPhone = { phone = it },
            onPwd = { pwd = it },
            busy = busy,
            error = error,
            onLogin = {
                val p = phone.trim()
                if (p.length < 5) {
                    error = "手机号看起来不对"
                    return@LoginScreen
                }
                if (pwd.isBlank()) {
                    error = "请输入密码"
                    return@LoginScreen
                }
                prefs.edit().putString(K_PHONE, p).putString(K_PWD, pwd).apply()
                fetchAll(p, pwd)
            },
        )
        return
    }

    val hw = data?.hw ?: emptyList()
    val exam = data?.exam ?: emptyList()
    val list = if (tab == 0) hw else exam
    // tab 和标题只算「没批完的」，已完成的作业不占数字
    val hwOpen = hw.count { !it.isFinished }
    val examOpen = exam.count { !it.isFinished }

    Column(Modifier.fillMaxSize().background(BG)) {

        Row(
            Modifier
                .fillMaxWidth()
                .padding(start = 20.dp, end = 12.dp, top = 20.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(
                Modifier
                    .weight(1f)
                    .pointerInput(Unit) {
                        detectTapGestures(onLongPress = { showLogout = true })
                    },
            ) {
                Text("学习通待办", color = TX, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(5.dp))
                Text(
                    if (data == null) "还没有数据"
                    else "更新于 ${data!!.updated} · 共 ${hwOpen + examOpen} 项",
                    color = DIM, fontSize = 12.sp,
                )
            }
            Text(
                if (busy) "抓取中…" else "刷新",
                color = if (busy) DIM else BLUE,
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .clickable(enabled = !busy) { fetchAll(phone, pwd) }
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            )
        }

        if (busy) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp)) {
                LinearProgressIndicator(
                    progress = { progress },
                    modifier = Modifier.fillMaxWidth(),
                    color = BLUE,
                )
                Spacer(Modifier.height(6.dp))
                Text(progressText, color = DIM, fontSize = 11.sp)
            }
        } else if (note != null || error != null) {
            Text(
                error ?: note!!,
                color = if (error != null) RED else ORANGE,
                fontSize = 12.sp,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp),
            )
        }

        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            TabButton("作业", hwOpen, tab == 0, BLUE, Modifier.weight(1f)) { tab = 0 }
            TabButton("考试", examOpen, tab == 1, PURPLE, Modifier.weight(1f)) { tab = 1 }
        }

        // 日历提醒：没授权就给个明显的入口，授权了就报一句同步结果
        if (!calOk) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 2.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(Color(0xFF1B2430))
                    .border(1.dp, LINE, RoundedCornerShape(10.dp))
                    .clickable {
                        calPermLauncher.launch(
                            arrayOf(
                                android.Manifest.permission.READ_CALENDAR,
                                android.Manifest.permission.WRITE_CALENDAR,
                            )
                        )
                    }
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("📅", fontSize = 15.sp)
                Spacer(Modifier.width(9.dp))
                Column(Modifier.weight(1f)) {
                    Text("开启日历提醒", color = TX, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                    Text("把截止时间写进手机日历，提前 24 小时 / 2 小时提醒", color = DIM, fontSize = 11.sp)
                }
                Text("开启", color = BLUE, fontSize = 13.sp, fontWeight = FontWeight.Bold)
            }
        } else if (calNote != null) {
            Text(
                "📅 $calNote",
                color = DIM, fontSize = 11.sp,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 2.dp),
            )
        }

        // 新版提示
        updateInfo?.let { info ->
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 2.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(Color(0xFF17251C))
                    .border(1.dp, LINE, RoundedCornerShape(10.dp))
                    .clickable(enabled = !updating) {
                        scope.launch {
                            updating = true
                            updatePct = 0
                            try {
                                val f = Updater.download(ctx, info.url) { p -> updatePct = p }
                                Updater.install(ctx, f)
                                updateInfo = null
                            } catch (e: Exception) {
                                calNote = "更新失败：${e.message ?: "未知错误"}"
                                updateInfo = null
                            } finally {
                                updating = false
                            }
                        }
                    }
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("⬆️", fontSize = 15.sp)
                Spacer(Modifier.width(9.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        if (updating) "正在下载 $updatePct%" else "有新版本",
                        color = TX, fontSize = 13.sp, fontWeight = FontWeight.Bold,
                    )
                    Text(
                        if (updating) "下载完会自动打开安装器"
                        else String.format(Locale.US, "%.1f MB · 点击下载并安装", info.sizeMb),
                        color = DIM, fontSize = 11.sp,
                    )
                }
                if (!updating) {
                    Text("更新", color = GREEN, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                }
            }
        }

        Refreshable(busy, { fetchAll(phone, pwd) }, Modifier.weight(1f).fillMaxWidth()) {
            when {
                data == null && busy -> CenterBox {
                    CircularProgressIndicator(color = BLUE)
                }

                data == null -> CenterBox {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("还没有数据", color = DIM, fontSize = 15.sp)
                        Spacer(Modifier.height(14.dp))
                        Text(
                            "重试", color = BLUE, fontSize = 15.sp, fontWeight = FontWeight.Bold,
                            modifier = Modifier
                                .clip(RoundedCornerShape(12.dp))
                                .background(CARD_ON)
                                .clickable { fetchAll(phone, pwd) }
                                .padding(horizontal = 24.dp, vertical = 10.dp),
                        )
                    }
                }

                else -> TodoList(list, tab)
            }
        }
    }

    if (showLogout) {
        AlertDialog(
            onDismissRequest = { showLogout = false },
            containerColor = CARD,
            title = { Text("账号", color = TX, fontWeight = FontWeight.Bold) },
            text = {
                Text(
                    "当前账号：${phone.replaceRange(3, 7, "****")}\n\n退出后需要重新登录学习通。",
                    color = DIM, fontSize = 14.sp,
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    showLogout = false
                    prefs.edit().remove(K_PHONE).remove(K_PWD).remove(K_CACHE).apply()
                    phone = ""
                    pwd = ""
                    data = null
                    loggedIn = false
                    error = null
                    note = null
                }) { Text("退出登录", color = RED, fontWeight = FontWeight.Bold) }
            },
            dismissButton = {
                TextButton(onClick = { showLogout = false }) { Text("取消", color = DIM) }
            },
        )
    }
}

// ───────────────────────── 登录页 ─────────────────────────
@Composable
private fun LoginScreen(
    phone: String,
    pwd: String,
    onPhone: (String) -> Unit,
    onPwd: (String) -> Unit,
    busy: Boolean,
    error: String?,
    onLogin: () -> Unit,
) {
    Column(
        Modifier
            .fillMaxSize()
            .background(BG)
            .padding(horizontal = 28.dp),
        verticalArrangement = Arrangement.Center,
    ) {
        Text("学习通待办", color = TX, fontSize = 30.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(10.dp))
        Text(
            "登录你的学习通账号，\n自动列出没交的作业和没考的试。",
            color = DIM, fontSize = 14.sp,
        )
        Spacer(Modifier.height(34.dp))

        OutlinedTextField(
            value = phone,
            onValueChange = onPhone,
            label = { Text("手机号") },
            singleLine = true,
            enabled = !busy,
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Phone,
                imeAction = ImeAction.Next,
            ),
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(14.dp))
        OutlinedTextField(
            value = pwd,
            onValueChange = onPwd,
            label = { Text("密码") },
            singleLine = true,
            enabled = !busy,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Password,
                imeAction = ImeAction.Done,
            ),
            modifier = Modifier.fillMaxWidth(),
        )

        if (error != null) {
            Spacer(Modifier.height(14.dp))
            Text(error, color = RED, fontSize = 13.sp)
        }

        Spacer(Modifier.height(26.dp))
        Box(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(if (busy) CARD_ON else BLUE)
                .clickable(enabled = !busy) { onLogin() }
                .padding(vertical = 15.dp),
            contentAlignment = Alignment.Center,
        ) {
            if (busy) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(
                        color = BLUE,
                        strokeWidth = 2.dp,
                        modifier = Modifier.width(18.dp).height(18.dp),
                    )
                    Spacer(Modifier.width(10.dp))
                    Text("正在登录并抓取…", color = DIM, fontSize = 15.sp)
                }
            } else {
                Text("登录并抓取", color = Color(0xFF08131F), fontSize = 16.sp, fontWeight = FontWeight.Bold)
            }
        }

        Spacer(Modifier.height(26.dp))
        Text(
            "账号密码只存在这台手机上，直接向学习通请求，不经过任何第三方服务器。\n" +
                    "所有操作只读，不会修改学习通里的任何数据。",
            color = Color(0xFF5D6474), fontSize = 11.sp, textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

// ───────────────────────── 组件 ─────────────────────────
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Refreshable(
    refreshing: Boolean,
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    PullToRefreshBox(
        isRefreshing = refreshing,
        onRefresh = onRefresh,
        modifier = modifier,
    ) {
        content()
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
private fun TodoList(list: List<Todo>, tab: Int) {
    val now = System.currentTimeMillis()

    if (list.isEmpty()) {
        CenterBox {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text("🎉", fontSize = 44.sp)
                Spacer(Modifier.height(14.dp))
                Text(
                    if (tab == 0) "没有作业" else "没有考试",
                    color = DIM, fontSize = 15.sp,
                )
            }
        }
        return
    }

    // 有截止时间的按时间升序，没抓到的排最后
    val entries = list
        .sortedWith(compareBy({ if (it.sortMs == 0L) 1 else 0 }, { it.sortMs }))
        .map {
            val t = it.targetMs
            Entry(it, t - now, t > 0L && t < now)
        }

    // 用户要求：批完的（已完成）不显示；没交的进主列表；逾期和待批阅各折叠一栏
    val pending = entries.filter { it.t.isTodo && !it.over }
    val overdue = entries.filter { it.t.isTodo && it.over }
    val reviewing = entries.filter { it.t.isSubmitted }

    var showOverdue by remember { mutableStateOf(false) }
    var showReviewing by remember { mutableStateOf(false) }

    val groups = listOf(
        "今天之内" to pending.filter { it.t.targetMs > 0L && it.left < 86_400_000L },
        "3 天内" to pending.filter { it.left >= 86_400_000L && it.left < 259_200_000L },
        "一周内" to pending.filter { it.left >= 259_200_000L && it.left < 604_800_000L },
        "更远" to pending.filter { it.left >= 604_800_000L },
        "截止时间未知" to pending.filter { it.t.targetMs == 0L },
    ).filter { it.second.isNotEmpty() }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 28.dp),
    ) {
        // ── 还要做的 ──
        if (pending.isEmpty()) {
            item(key = "empty") {
                Column(
                    Modifier.fillMaxWidth().padding(vertical = 36.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text("🎉", fontSize = 40.sp)
                    Spacer(Modifier.height(10.dp))
                    Text(
                        if (tab == 0) "没有未完成的作业" else "没有要考的试",
                        color = DIM, fontSize = 15.sp,
                    )
                }
            }
        } else {
            groups.forEach { (name, sub) ->
                item(key = "h_$name") { GroupHeader(name, sub.size) }
                itemsIndexed(sub, key = { i, e -> "p|${e.t.course}|${e.t.title}|${e.t.due}|$i" }) { _, e ->
                    TodoCard(e.t, e.left, e.over, false)
                }
            }
        }

        // ── 折叠：已逾期 ──
        if (overdue.isNotEmpty()) {
            item(key = "fold_overdue") {
                FoldHeader("已逾期", overdue.size, RED, showOverdue) { showOverdue = !showOverdue }
            }
            if (showOverdue) {
                itemsIndexed(overdue, key = { i, e -> "o|${e.t.course}|${e.t.title}|$i" }) { _, e ->
                    TodoCard(e.t, e.left, true, false)
                }
            }
        }

        // ── 折叠：待批阅（交了但老师还没批） ──
        if (reviewing.isNotEmpty()) {
            item(key = "fold_reviewing") {
                FoldHeader("待批阅", reviewing.size, GREEN, showReviewing) { showReviewing = !showReviewing }
            }
            if (showReviewing) {
                itemsIndexed(reviewing, key = { i, e -> "r|${e.t.course}|${e.t.title}|$i" }) { _, e ->
                    TodoCard(e.t, e.left, false, true)
                }
            }
        }
    }
}

@Composable
private fun FoldHeader(
    title: String,
    count: Int,
    accent: Color,
    expanded: Boolean,
    onToggle: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(top = 18.dp, bottom = 10.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(CARD)
            .border(1.dp, LINE, RoundedCornerShape(12.dp))
            .clickable { onToggle() }
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .width(3.dp)
                .height(16.dp)
                .clip(RoundedCornerShape(2.dp))
                .background(accent)
        )
        Spacer(Modifier.width(10.dp))
        Text(title, color = TX, fontSize = 14.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.width(8.dp))
        Text("$count", color = accent, fontSize = 13.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.weight(1f))
        Text(if (expanded) "收起 ▲" else "展开 ▼", color = DIM, fontSize = 12.sp)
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
private fun TodoCard(t: Todo, left: Long, over: Boolean, dimmed: Boolean = false) {
    val ctx = LocalContext.current
    val accent = when {
        t.isSubmitted -> GREEN
        over -> RED
        t.targetMs == 0L -> DIM
        left < 86_400_000L -> ORANGE
        left < 259_200_000L -> YELLOW
        else -> if (t.isExam) PURPLE else BLUE
    }

    Box(
        Modifier
            .fillMaxWidth()
            .padding(bottom = 10.dp)
            .clip(RoundedCornerShape(16.dp))
            .alpha(if (dimmed) 0.5f else 1f)
            .background(CARD)
            .border(1.dp, LINE, RoundedCornerShape(16.dp))
            .drawBehind { drawRect(color = accent, size = Size(4.dp.toPx(), size.height)) }
            .clickable { openChaoxing(ctx, t.url) }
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
                Text(
                    when {
                        t.isSubmitted -> "待批阅"
                        t.targetMs == 0L -> "无截止"
                        else -> human(left)
                    },
                    color = accent, fontSize = 13.sp, fontWeight = FontWeight.Bold,
                )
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
                    if (t.due.isBlank()) "截止时间未知"
                    else (if (t.isExam) "考试 " else "截止 ") + fmtShort(t.due),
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
