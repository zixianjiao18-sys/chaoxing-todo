package com.chaoxing.todo

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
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
private const val K_THEME = "theme"          // auto / light / dark
private const val K_SEEN_KEYS = "seen_keys"       // 已经见过的作业/考试 key
private const val K_UNREAD_HW = "unread_hw"       // 新出现、还没看的作业 key
private const val K_UNREAD_EXAM = "unread_exam"   // 新出现、还没看的考试 key

/** 缓存新鲜多久就不再自动重抓（用户下拉仍会强制刷新） */
private const val FRESH_MS = 30 * 60 * 1000L

// ───────────────────────── 主题 ─────────────────────────
internal data class AppColors(
    val bg: Color,
    val card: Color,
    val cardOn: Color,
    val line: Color,
    val lineOn: Color,
    val tx: Color,
    val dim: Color,
    val blue: Color,
    val purple: Color,
    val red: Color,
    val orange: Color,
    val yellow: Color,
    val green: Color,
    val chip: Color,
    val chipOn: Color,
)

private val DarkColors = AppColors(
    bg = Color(0xFF0B0D12),
    card = Color(0xFF161A22),
    cardOn = Color(0xFF1D222C),
    line = Color(0xFF242A36),
    lineOn = Color(0xFF3A4254),
    tx = Color(0xFFE8EAED),
    dim = Color(0xFF8B93A3),
    blue = Color(0xFF5B9DFF),
    purple = Color(0xFFA78BFA),
    red = Color(0xFFFF4D4F),
    orange = Color(0xFFFF9F0A),
    yellow = Color(0xFFFFD60A),
    green = Color(0xFF4ADE80),
    chip = Color(0xFF232936),
    chipOn = Color(0xFF2A3040),
)

private val LightColors = AppColors(
    bg = Color(0xFFF4F5F9),
    card = Color(0xFFFFFFFF),
    cardOn = Color(0xFFECEEF4),
    line = Color(0xFFE2E5EE),
    lineOn = Color(0xFFCBD0DD),
    tx = Color(0xFF14171D),
    dim = Color(0xFF6B7385),
    blue = Color(0xFF2F6BFF),
    purple = Color(0xFF7C5CDB),
    red = Color(0xFFE03B3F),
    orange = Color(0xFFE07A00),
    yellow = Color(0xFFB8860B),
    green = Color(0xFF1F9D63),
    chip = Color(0xFFEDEFF5),
    chipOn = Color(0xFFE2E5EE),
)

internal val LocalColors = staticCompositionLocalOf { DarkColors }

// ───────────────────────── 模型 ─────────────────────────
data class Payload(val updated: String, val hw: List<Todo>, val exam: List<Todo>)

/** 未读角标去重 key：作业看课程+标题+截止，考试看标题+起止 */
private fun todoKey(t: Todo): String =
    if (t.isExam) "E|${t.title}|${t.due}|${t.end}"
    else "H|${t.course}|${t.title}|${t.due}"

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

private fun maskPhone(p: String): String =
    if (p.length >= 7) p.replaceRange(3, 7, "****") else p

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

    // 主题：auto / light / dark
    var themeMode by remember { mutableStateOf(prefs.getString(K_THEME, "auto") ?: "auto") }
    val systemDark = isSystemInDarkTheme()
    val dark = when (themeMode) {
        "light" -> false
        "dark" -> true
        else -> systemDark
    }
    val colors = if (dark) DarkColors else LightColors

    // 状态栏 / 导航栏跟着主题走
    val view = LocalView.current
    val activity = ctx as? Activity
    SideEffect {
        if (activity != null) {
            WindowCompat.getInsetsController(activity.window, view)
                .isAppearanceLightStatusBars = !dark
            activity.window.statusBarColor = colors.bg.toArgb()
            activity.window.navigationBarColor = colors.card.toArgb()
        }
    }

    val scheme = if (dark) darkColorScheme(
        primary = colors.blue,
        background = colors.bg,
        surface = colors.card,
        onSurface = colors.tx,
        onBackground = colors.tx,
        surfaceVariant = colors.cardOn,
        onSurfaceVariant = colors.dim,
    ) else lightColorScheme(
        primary = colors.blue,
        background = colors.bg,
        surface = colors.card,
        onSurface = colors.tx,
        onBackground = colors.tx,
        surfaceVariant = colors.cardOn,
        onSurfaceVariant = colors.dim,
    )

    MaterialTheme(colorScheme = scheme) {
        CompositionLocalProvider(LocalColors provides colors) {
            AppContent(
                palette = colors,
                dark = dark,
                themeMode = themeMode,
                onThemeMode = { m ->
                    themeMode = m
                    prefs.edit().putString(K_THEME, m).apply()
                },
            )
        }
    }
}

@Composable
private fun AppContent(
    palette: AppColors,
    dark: Boolean,
    themeMode: String,
    onThemeMode: (String) -> Unit,
) {
    val c = palette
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
    var tab by remember { mutableStateOf(0) }          // 0 作业 / 1 考试 / 2 签到 / 3 我的
    var showLogout by remember { mutableStateOf(false) }
    var unreadHw by remember {
        mutableStateOf(prefs.getStringSet(K_UNREAD_HW, emptySet())?.toSet() ?: emptySet())
    }
    var unreadExam by remember {
        mutableStateOf(prefs.getStringSet(K_UNREAD_EXAM, emptySet())?.toSet() ?: emptySet())
    }

    // 进到哪个列表页，就算把那个页的新内容看过了（微信那样：看完数字就消失）
    LaunchedEffect(tab) {
        when (tab) {
            0 -> if (unreadHw.isNotEmpty()) {
                unreadHw = emptySet()
                prefs.edit().putStringSet(K_UNREAD_HW, emptySet()).apply()
            }
            1 -> if (unreadExam.isNotEmpty()) {
                unreadExam = emptySet()
                prefs.edit().putStringSet(K_UNREAD_EXAM, emptySet()).apply()
            }
        }
    }

    var calOk by remember { mutableStateOf(CalendarSync.hasPermission(ctx)) }
    var calNote by remember { mutableStateOf<String?>(null) }

    var updateInfo by remember { mutableStateOf<Updater.Info?>(null) }
    var updating by remember { mutableStateOf(false) }
    var updatePct by remember { mutableStateOf(0) }
    var updateSpeed by remember { mutableStateOf(0L) }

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

                // 找出这次新出现的未完成作业/考试 → 未读角标；已经进到那个列表页就算看过
                val seenBefore = prefs.getStringSet(K_SEEN_KEYS, emptySet())?.toSet() ?: emptySet()
                val allKeys = (res.homework + res.exams).map { todoKey(it) }.toSet()
                val newKeys = if (seenBefore.isEmpty()) emptySet() else allKeys - seenBefore
                val pendingKeys = (res.homework + res.exams)
                    .filter { it.isTodo }.map { todoKey(it) }.toSet()
                val prevUnread = (prefs.getStringSet(K_UNREAD_HW, emptySet()) ?: emptySet()) +
                        (prefs.getStringSet(K_UNREAD_EXAM, emptySet()) ?: emptySet())
                val unreadAll = prevUnread.intersect(pendingKeys) +
                        newKeys.filter { it in pendingKeys }
                val unreadAll = prevUnread.intersect(pendingKeys) +
                        newKeys.filter { it in pendingKeys }
                val uh = unreadAll.filter { it.startsWith("H|") }.toSet()
                val ue = unreadAll.filter { it.startsWith("E|") }.toSet()
                unreadHw = uh
                unreadExam = ue
                prefs.edit()
                    .putStringSet(K_SEEN_KEYS, seenBefore + allKeys)
                    .putStringSet(K_UNREAD_HW, uh)
                    .putStringSet(K_UNREAD_EXAM, ue)
                    .apply()

                loggedIn = true
                note = "本学期 ${res.courseCount} 门课 · " +
                        "${res.homework.size} 项作业、${res.exams.size} 场考试"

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
                note = "缓存于 ${data?.updated} · 下拉可立即刷新"
            } else {
                fetchAll(p0, pw0)
            }
        }
    }

    LaunchedEffect(Unit) {
        updateInfo = withContext(Dispatchers.IO) { Updater.check(ctx) }
    }

    // 桌面图标角标 = 没看过的新内容数量（和微信一样，看完清零）
    val badgeNum = unreadHw.size + unreadExam.size
    LaunchedEffect(badgeNum) {
        withContext(Dispatchers.IO) { LauncherBadge.set(ctx, badgeNum) }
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
    val list = if (tab == 1) exam else hw
    val hwOpen = hw.count { !it.isFinished }
    val examOpen = exam.count { !it.isFinished }

    Column(Modifier.fillMaxSize().background(c.bg)) {

        // 标题（长按进退出）
        Row(
            Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 12.dp, top = 18.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Image(
                painter = painterResource(R.drawable.xiaojian_avatar),
                contentDescription = "小酱",
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .size(42.dp)
                    .clip(RoundedCornerShape(12.dp)),
            )
            Spacer(Modifier.width(10.dp))
            Column(
                Modifier
                    .weight(1f)
                    .pointerInput(Unit) {
                        detectTapGestures(onLongPress = { showLogout = true })
                    },
            ) {
                Text(
                    when (tab) {
                        0 -> "小酱学习帮 · 作业"
                        1 -> "小酱学习帮 · 考试"
                        2 -> "小酱学习帮 · 签到"
                        else -> "我的"
                    },
                    color = c.tx, fontSize = 20.sp, fontWeight = FontWeight.Bold,
                )
                Spacer(Modifier.height(5.dp))
                Text(
                    if (data == null) "还没有数据"
                    else "更新于 ${data!!.updated} · 共 ${hwOpen + examOpen} 项",
                    color = c.dim, fontSize = 12.sp,
                )
            }
            if (tab == 0 || tab == 1) {
                Text(
                    if (busy) "抓取中…" else "刷新",
                    color = if (busy) c.dim else c.blue,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .clickable(enabled = !busy) { fetchAll(phone, pwd) }
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                )
            }
        }

        if (busy) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp)) {
                LinearProgressIndicator(
                    progress = { progress },
                    modifier = Modifier.fillMaxWidth(),
                    color = c.blue,
                )
                Spacer(Modifier.height(6.dp))
                Text(progressText, color = c.dim, fontSize = 11.sp)
            }
        }

        // 内容区
        when (tab) {
            0, 1 -> {
                // 日历提醒入口
                if (!calOk) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 2.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(c.card)
                            .border(1.dp, c.line, RoundedCornerShape(10.dp))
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
                            Text("开启日历提醒", color = c.tx, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                            Text("把截止时间写进手机日历，提前 24 小时 / 2 小时提醒", color = c.dim, fontSize = 11.sp)
                        }
                        Text("开启", color = c.blue, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                    }
                } else if (!calNote.isNullOrBlank()) {
                    Text(
                        "📅 $calNote",
                        color = c.dim, fontSize = 11.sp,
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
                            .background(c.card)
                            .border(1.dp, c.line, RoundedCornerShape(10.dp))
                            .clickable(enabled = !updating) {
                                scope.launch {
                                    updating = true
                                    updatePct = 0
                                    updateSpeed = 0
                                    try {
                                        val f = Updater.download(ctx, info.url) { p, kb ->
                                            updatePct = p
                                            updateSpeed = kb
                                        }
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
                                if (updating) "正在下载 $updatePct% · ${updateSpeed} KB/s" else "有新版本",
                                color = c.tx, fontSize = 13.sp, fontWeight = FontWeight.Bold,
                            )
                            Text(
                                if (updating) "下载完会自动打开安装器"
                                else String.format(Locale.US, "%.1f MB · 点击下载并安装", info.sizeMb),
                                color = c.dim, fontSize = 11.sp,
                            )
                        }
                        if (!updating) {
                            Text("更新", color = c.green, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }

                if (tab == 0 || tab == 1) {
                    val hwRead = list
                    Refreshable(busy, { fetchAll(phone, pwd) }, Modifier.weight(1f).fillMaxWidth()) {
                        when {
                            data == null && busy -> CenterBox {
                                CircularProgressIndicator(color = c.blue)
                            }

                            data == null -> CenterBox {
                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    Text(error ?: "还没有数据", color = c.red, fontSize = 14.sp)
                                    Spacer(Modifier.height(14.dp))
                                    Text(
                                        "重试", color = c.blue, fontSize = 15.sp, fontWeight = FontWeight.Bold,
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(12.dp))
                                            .background(c.cardOn)
                                            .clickable { fetchAll(phone, pwd) }
                                            .padding(horizontal = 24.dp, vertical = 10.dp),
                                    )
                                }
                            }

                            else -> TodoList(hwRead, tab)
                        }
                    }
                }
            }

            else -> {
                if (tab == 2) {
                    SignScreen(Modifier.weight(1f).fillMaxWidth())
                } else {
                    MineScreen(
                        phone = phone,
                        themeMode = themeMode,
                        onTheme = onThemeMode,
                        onLogout = { showLogout = true },
                        updated = data?.updated ?: "—",
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                    )
                }
            }
        }

        // 状态提示（作业/考试页）
        if ((tab == 0 || tab == 1) && !busy && (note != null || error != null)) {
            Text(
                error ?: note!!,
                color = if (error != null) c.red else c.dim,
                fontSize = 12.sp,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 2.dp),
            )
        }

        // 底部导航（角标 = 未读的新内容数）
        BottomNav(tab, unreadHw.size, unreadExam.size) { newTab ->
            if (newTab == 0 && unreadHw.isNotEmpty()) {
                unreadHw = emptySet()
                prefs.edit().putStringSet(K_UNREAD_HW, emptySet()).apply()
            }
            if (newTab == 1 && unreadExam.isNotEmpty()) {
                unreadExam = emptySet()
                prefs.edit().putStringSet(K_UNREAD_EXAM, emptySet()).apply()
            }
            tab = newTab
        }
    }

    if (showLogout) {
        AlertDialog(
            onDismissRequest = { showLogout = false },
            containerColor = c.card,
            title = { Text("账号", color = c.tx, fontWeight = FontWeight.Bold) },
            text = {
                Text(
                    "当前账号：${maskPhone(phone)}\n\n退出后需要重新登录学习通。",
                    color = c.dim, fontSize = 14.sp,
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    showLogout = false
                    prefs.edit().remove(K_PHONE).remove(K_PWD).remove(K_CACHE)
                        .remove(K_SEEN_KEYS).remove(K_UNREAD_HW).remove(K_UNREAD_EXAM).apply()
                    unreadHw = emptySet()
                    unreadExam = emptySet()
                    phone = ""
                    pwd = ""
                    data = null
                    loggedIn = false
                    error = null
                    note = null
                    tab = 0
                }) { Text("退出登录", color = c.red, fontWeight = FontWeight.Bold) }
            },
            dismissButton = {
                TextButton(onClick = { showLogout = false }) { Text("取消", color = c.dim) }
            },
        )
    }
}

// ───────────────────────── 底部导航 ─────────────────────────
@Composable
private fun BottomNav(tab: Int, hwCount: Int, examCount: Int, onTab: (Int) -> Unit) {
    val c = LocalColors.current
    Column(Modifier.fillMaxWidth().background(c.card)) {
        Box(Modifier.fillMaxWidth().height(1.dp).background(c.line))
        Row(
            Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            NavItem("📝", "作业", hwCount, tab == 0, c.blue, Modifier.weight(1f)) { onTab(0) }
            NavItem("🎓", "考试", examCount, tab == 1, c.purple, Modifier.weight(1f)) { onTab(1) }
            NavItem("✅", "签到", null, tab == 2, c.green, Modifier.weight(1f)) { onTab(2) }
            NavItem("👤", "我的", null, tab == 3, c.tx, Modifier.weight(1f)) { onTab(3) }
        }
    }
}

@Composable
private fun NavItem(
    icon: String,
    label: String,
    count: Int?,
    selected: Boolean,
    accent: Color,
    modifier: Modifier,
    onClick: () -> Unit,
) {
    val c = LocalColors.current
    Column(
        modifier.clickable { onClick() }.padding(vertical = 2.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(contentAlignment = Alignment.Center) {
            Text(icon, fontSize = 19.sp)
            if (count != null && count > 0) {
                Box(
                    Modifier
                        .align(Alignment.TopEnd)
                        .offset(x = 10.dp, y = (-5).dp)
                        .clip(RoundedCornerShape(50))
                        .background(Color(0xFFFA5151))
                        .defaultMinSize(minWidth = 16.dp, minHeight = 16.dp)
                        .padding(horizontal = 4.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        if (count > 99) "99+" else count.toString(),
                        color = Color.White,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        lineHeight = 12.sp,
                    )
                }
            }
        }
        Spacer(Modifier.height(3.dp))
        Text(
            label,
            color = if (selected) accent else c.dim,
            fontSize = 11.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
        )
    }
}

// ───────────────────────── 我的 ─────────────────────────
@Composable
private fun MineScreen(
    phone: String,
    themeMode: String,
    onTheme: (String) -> Unit,
    onLogout: () -> Unit,
    updated: String,
    modifier: Modifier = Modifier,
) {
    val c = LocalColors.current
    LazyColumn(
        modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp),
    ) {
        // 账号
        item(key = "account") {
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(c.card)
                    .border(1.dp, c.line, RoundedCornerShape(16.dp))
                    .padding(16.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("👤", fontSize = 20.sp)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text("账号管理", color = c.dim, fontSize = 12.sp)
                        Spacer(Modifier.height(3.dp))
                        Text(
                            maskPhone(phone),
                            color = c.tx, fontSize = 17.sp, fontWeight = FontWeight.Bold,
                        )
                    }
                    Text(
                        "退出",
                        color = c.red, fontSize = 13.sp, fontWeight = FontWeight.Bold,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { onLogout() }
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                    )
                }
            }
        }

        // 偏好设置
        item(key = "prefs") {
            Spacer(Modifier.height(14.dp))
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(c.card)
                    .border(1.dp, c.line, RoundedCornerShape(16.dp))
                    .padding(16.dp),
            ) {
                Text("⚙️ 偏好设置", color = c.tx, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(16.dp))
                Text("主题", color = c.dim, fontSize = 13.sp)
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    ThemeChip("跟随系统", themeMode == "auto") { onTheme("auto") }
                    ThemeChip("浅色", themeMode == "light") { onTheme("light") }
                    ThemeChip("深色", themeMode == "dark") { onTheme("dark") }
                }
            }
        }

        // 关于
        item(key = "about") {
            Spacer(Modifier.height(14.dp))
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(c.card)
                    .border(1.dp, c.line, RoundedCornerShape(16.dp))
                    .padding(16.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Image(
                        painter = painterResource(R.drawable.xiaojian_avatar),
                        contentDescription = "小酱",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .size(28.dp)
                            .clip(RoundedCornerShape(8.dp)),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text("关于", color = c.tx, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                }
                Spacer(Modifier.height(10.dp))
                Text("小酱学习帮 ${BuildConfig.VERSION_NAME}", color = c.dim, fontSize = 13.sp)
                Spacer(Modifier.height(4.dp))
                Text(
                    "构建于 " + SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault())
                        .format(Date(BuildConfig.BUILD_TIME)),
                    color = c.dim, fontSize = 12.sp,
                )
                Spacer(Modifier.height(4.dp))
                Text("数据来自学习通只读查询 · 更新于 $updated", color = c.dim, fontSize = 12.sp)
                Spacer(Modifier.height(4.dp))
                Text("账号密码只存在本机，不经过任何服务器", color = c.dim, fontSize = 12.sp)
                Spacer(Modifier.height(4.dp))
                Text(
                    "桌面角标需在系统里开启：设置 → 通知与状态栏 → 应用通知管理 → 小酱学习帮 → 桌面图标角标",
                    color = c.dim, fontSize = 12.sp,
                )
            }
        }
    }
}

@Composable
private fun ThemeChip(label: String, selected: Boolean, onClick: () -> Unit) {
    val c = LocalColors.current
    Box(
        Modifier
            .clip(RoundedCornerShape(10.dp))
            .background(if (selected) c.blue else c.chipOn)
            .clickable { onClick() }
            .padding(horizontal = 14.dp, vertical = 8.dp),
    ) {
        Text(
            label,
            color = if (selected) Color.White else c.tx,
            fontSize = 13.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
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
    val c = LocalColors.current
    Column(
        Modifier
            .fillMaxSize()
            .background(c.bg)
            .padding(horizontal = 28.dp),
        verticalArrangement = Arrangement.Center,
    ) {
        Image(
            painter = painterResource(R.drawable.xiaojian_avatar),
            contentDescription = "小酱",
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .size(120.dp)
                .clip(RoundedCornerShape(26.dp))
                .align(Alignment.CenterHorizontally),
        )
        Spacer(Modifier.height(18.dp))
        Text(
            "小酱学习帮",
            color = c.tx, fontSize = 30.sp, fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(8.dp))
        Text(
            "你好，我是小酱\n帮你盯作业、考试和签到",
            color = c.dim, fontSize = 14.sp,
            textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(30.dp))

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
            Text(error, color = c.red, fontSize = 13.sp)
        }

        Spacer(Modifier.height(26.dp))
        Box(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(if (busy) c.cardOn else c.blue)
                .clickable(enabled = !busy) { onLogin() }
                .padding(vertical = 15.dp),
            contentAlignment = Alignment.Center,
        ) {
            if (busy) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(
                        color = c.blue,
                        strokeWidth = 2.dp,
                        modifier = Modifier.width(18.dp).height(18.dp),
                    )
                    Spacer(Modifier.width(10.dp))
                    Text("正在登录并抓取…", color = c.dim, fontSize = 15.sp)
                }
            } else {
                Text(
                    "登录并抓取", color = Color.White,
                    fontSize = 16.sp, fontWeight = FontWeight.Bold,
                )
            }
        }

        Spacer(Modifier.height(26.dp))
        Text(
            "账号密码只存在这台手机上，直接向学习通请求，不经过任何第三方服务器。\n" +
                    "所有操作只读，不会修改学习通里的任何数据。",
            color = c.dim, fontSize = 11.sp, textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

// ───────────────────────── 通用组件 ─────────────────────────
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
private fun CenterBox(content: @Composable () -> Unit) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { content() }
}

@Composable
private fun TodoList(list: List<Todo>, tab: Int) {
    val c = LocalColors.current
    val now = System.currentTimeMillis()

    if (list.isEmpty()) {
        CenterBox {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text("🎉", fontSize = 44.sp)
                Spacer(Modifier.height(14.dp))
                Text(
                    if (tab == 0) "没有作业" else "没有考试",
                    color = c.dim, fontSize = 15.sp,
                )
            }
        }
        return
    }

    val entries = list
        .sortedWith(compareBy({ if (it.sortMs == 0L) 1 else 0 }, { it.sortMs }))
        .map {
            val t = it.targetMs
            Entry(it, t - now, t > 0L && t < now)
        }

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
                        color = c.dim, fontSize = 15.sp,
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

        if (overdue.isNotEmpty()) {
            item(key = "fold_overdue") {
                FoldHeader("已逾期", overdue.size, c.red, showOverdue) { showOverdue = !showOverdue }
            }
            if (showOverdue) {
                itemsIndexed(overdue, key = { i, e -> "o|${e.t.course}|${e.t.title}|$i" }) { _, e ->
                    TodoCard(e.t, e.left, true, false)
                }
            }
        }

        if (reviewing.isNotEmpty()) {
            item(key = "fold_reviewing") {
                FoldHeader("待批阅", reviewing.size, c.green, showReviewing) { showReviewing = !showReviewing }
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
    val c = LocalColors.current
    Row(
        Modifier
            .fillMaxWidth()
            .padding(top = 18.dp, bottom = 10.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(c.card)
            .border(1.dp, c.line, RoundedCornerShape(12.dp))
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
        Text(title, color = c.tx, fontSize = 14.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.width(8.dp))
        Text("$count", color = accent, fontSize = 13.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.weight(1f))
        Text(if (expanded) "收起 ▲" else "展开 ▼", color = c.dim, fontSize = 12.sp)
    }
}

@Composable
private fun GroupHeader(name: String, count: Int) {
    val c = LocalColors.current
    Row(
        Modifier.fillMaxWidth().padding(top = 14.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("$name（$count）", color = c.dim, fontSize = 12.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.width(8.dp))
        Box(Modifier.weight(1f).height(1.dp).background(c.line))
    }
}

@Composable
private fun TodoCard(t: Todo, left: Long, over: Boolean, dimmed: Boolean = false) {
    val c = LocalColors.current
    val ctx = LocalContext.current
    val accent = when {
        t.isSubmitted -> c.green
        over -> c.red
        t.targetMs == 0L -> c.dim
        left < 86_400_000L -> c.orange
        left < 259_200_000L -> c.yellow
        else -> if (t.isExam) c.purple else c.blue
    }

    Box(
        Modifier
            .fillMaxWidth()
            .padding(bottom = 10.dp)
            .clip(RoundedCornerShape(16.dp))
            .alpha(if (dimmed) 0.5f else 1f)
            .background(c.card)
            .border(1.dp, c.line, RoundedCornerShape(16.dp))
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
                color = c.tx,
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
                    color = c.dim,
                    fontSize = 12.sp,
                )
                Spacer(Modifier.width(8.dp))
                if (over) Chip("已过期", c.red, c.red.copy(alpha = 0.16f))
                if (t.status.isNotBlank()) {
                    Spacer(Modifier.width(6.dp))
                    Chip(t.status, c.dim, c.chip)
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
