package com.chaoxing.todo

import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import java.net.URLDecoder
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap

private const val K_SIGN_ACCOUNTS = "sign_accounts"
private const val K_SIGN_SELECTED = "sign_selected"
private const val K_SIGN_PHOTO_OIDS = "sign_photo_oids"

private data class SignHit(
    val activity: SignActivity,
    val phones: List<String>,
)

private data class SignInput(
    val code: String = "",
    val enc: String = "",
    val lat: String = "",
    val lon: String = "",
    val address: String = "",
)

private class AccountSession(val account: SignAccount) {
    val api = ChaoxingApi()
    val sign = SignApi(api)
    var name: String = account.name
}

private data class ScanOutcome(
    val hits: List<SignHit>,
    val errors: List<String>,
    val names: Map<String, String>,
)

private fun maskPhoneS(p: String): String =
    if (p.length >= 7) p.replaceRange(3, 7, "****") else p

private fun scanOptions(): ScanOptions = ScanOptions().apply {
    setPrompt("对准学习通签到二维码")
    setBeepEnabled(false)
    setOrientationLocked(false)
    setDesiredBarcodeFormats(ScanOptions.QR_CODE)
}

/** 二维码内容 → enc。兼容「整串是 URL」和「整串就是 enc」两种情况 */
private fun parseQrEnc(raw: String): String? {
    val s = raw.trim()
    if (s.isEmpty()) return null
    val m = Regex("""[?&]enc=([^&#]+)""").find(s)
    if (m != null) {
        val v = m.groupValues[1]
        return runCatching { URLDecoder.decode(v, "UTF-8") }.getOrDefault(v)
    }
    return s
}

/** 从相册图片里识别二维码 */
private fun decodeQrFromUri(ctx: Context, uri: Uri): String? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    runCatching {
        ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
    }
    var sample = 1
    while (sample < 16 &&
        (bounds.outWidth / sample > 1600 || bounds.outHeight / sample > 1600)
    ) sample *= 2
    val bmp = runCatching {
        ctx.contentResolver.openInputStream(uri)?.use { stream ->
            BitmapFactory.decodeStream(
                stream, null,
                BitmapFactory.Options().apply { inSampleSize = sample },
            )
        }
    }.getOrNull() ?: return null
    return decodeQrBitmap(bmp)
}

private fun decodeQrBitmap(bmp: Bitmap): String? {
    val w = bmp.width
    val h = bmp.height
    if (w <= 0 || h <= 0) return null
    val pixels = IntArray(w * h)
    bmp.getPixels(pixels, 0, w, 0, 0, w, h)
    val source = RGBLuminanceSource(w, h, pixels)
    val binary = BinaryBitmap(HybridBinarizer(source))
    val reader = MultiFormatReader()
    reader.setHints(mapOf(DecodeHintType.TRY_HARDER to true))
    return runCatching { reader.decodeWithState(binary).text }.getOrNull()
}

private fun loadPhotoOids(prefs: SharedPreferences): Map<String, String> {
    val raw = prefs.getString(K_SIGN_PHOTO_OIDS, null) ?: return emptyMap()
    return runCatching {
        val o = JSONObject(raw)
        val out = HashMap<String, String>()
        val it = o.keys()
        while (it.hasNext()) {
            val k = it.next()
            val v = o.optString(k)
            if (k.isNotBlank() && v.isNotBlank()) out[k] = v
        }
        out
    }.getOrDefault(emptyMap())
}

private fun savePhotoOids(prefs: SharedPreferences, map: Map<String, String>) {
    val o = JSONObject()
    map.forEach { (k, v) -> o.put(k, v) }
    prefs.edit().putString(K_SIGN_PHOTO_OIDS, o.toString()).apply()
}

/** 选一张图 → 缩小到 1600px 以内 → 压成 JPEG 字节（给云盘上传用） */
private fun compressImage(ctx: Context, uri: Uri): ByteArray? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    runCatching {
        ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
    }
    var sample = 1
    while (sample < 16 &&
        (bounds.outWidth / sample > 1600 || bounds.outHeight / sample > 1600)
    ) sample *= 2
    val bmp = runCatching {
        ctx.contentResolver.openInputStream(uri)?.use { stream ->
            BitmapFactory.decodeStream(
                stream, null,
                BitmapFactory.Options().apply { inSampleSize = sample },
            )
        }
    }.getOrNull() ?: return null
    val out = java.io.ByteArrayOutputStream()
    bmp.compress(Bitmap.CompressFormat.JPEG, 85, out)
    return out.toByteArray()
}

private fun loadSignAccounts(prefs: SharedPreferences): List<SignAccount> {
    val raw = prefs.getString(K_SIGN_ACCOUNTS, null) ?: return emptyList()
    return runCatching {
        val arr = JSONArray(raw)
        (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val phone = o.optString("phone")
            if (phone.isBlank()) null
            else SignAccount(phone, o.optString("password"), o.optString("name"), o.optString("note"))
        }
    }.getOrDefault(emptyList())
}

private fun saveSignAccounts(prefs: SharedPreferences, list: List<SignAccount>) {
    val arr = JSONArray()
    list.forEach { a ->
        arr.put(JSONObject().apply {
            put("phone", a.phone)
            put("password", a.password)
            put("name", a.name)
            put("note", a.note)
        })
    }
    prefs.edit().putString(K_SIGN_ACCOUNTS, arr.toString()).apply()
}

/** 并行扫描所有账号的进行中签到（最多 3 个账号同时登） */
private suspend fun scanSign(
    accounts: List<SignAccount>,
    cache: MutableMap<String, AccountSession>,
    onProgress: (String) -> Unit,
): ScanOutcome = coroutineScope {
    val sem = Semaphore(3)
    val actMap = ConcurrentHashMap<String, SignActivity>()
    val hitsMap = ConcurrentHashMap<String, MutableList<String>>()
    val names = ConcurrentHashMap<String, String>()
    val errors = Collections.synchronizedList(ArrayList<String>())

    accounts.map { acc ->
        async(Dispatchers.IO) {
            sem.withPermit {
                try {
                    val sess = AccountSession(acc)
                    sess.api.login(acc.phone, acc.password)
                    val nm = sess.sign.resolveName().ifBlank { acc.name }
                    if (nm.isNotBlank()) {
                        names[acc.phone] = nm
                        sess.name = nm
                    }
                    val show = acc.note.ifBlank { nm }.ifBlank { maskPhoneS(acc.phone) }
                    cache[acc.phone] = sess
                    onProgress("$show：查课程…")
                    val cs = sess.sign.courses()
                    for (c in cs) {
                        val act = runCatching { sess.sign.activeSign(c) }.getOrNull() ?: continue
                        actMap.putIfAbsent(act.activeId, act)
                        hitsMap.computeIfAbsent(act.activeId) {
                            Collections.synchronizedList(ArrayList())
                        }.add(acc.phone)
                    }
                    onProgress("$show：完成")
                } catch (e: Exception) {
                    val who = acc.note.ifBlank { acc.name }.ifBlank { maskPhoneS(acc.phone) }
                    errors.add("$who：${e.message ?: "登录失败"}")
                }
            }
        }
    }.awaitAll()

    val hits = actMap.values.map { act ->
        SignHit(activity = act, phones = hitsMap[act.activeId].orEmpty().distinct())
    }.sortedByDescending { it.activity.startTime }
    ScanOutcome(hits, errors.toList(), names.toMap())
}

/** 对一条签到活动，用缓存里的会话把涉及的账号逐个签一遍 */
private suspend fun performSign(
    hit: SignHit,
    input: SignInput,
    accounts: List<SignAccount>,
    sessions: Map<String, AccountSession>,
    photoOids: Map<String, String> = emptyMap(),
): List<String> = withContext(Dispatchers.IO) {
    val out = ArrayList<String>()
    val a = hit.activity
    for (phone in hit.phones) {
        val sess = sessions[phone]
        val acc = accounts.firstOrNull { it.phone == phone }
        val label = acc?.note?.ifBlank { null }
            ?: sess?.name?.ifBlank { null }
            ?: acc?.name?.ifBlank { null }
            ?: maskPhoneS(phone)
        if (sess == null) {
            out.add("$label：需要重新检测（会话过期）")
            continue
        }
        if (a.needsCode && input.code.isBlank()) {
            out.add("$label：缺少签到码")
            continue
        }
        if (a.needsEnc && input.enc.isBlank()) {
            out.add("$label：缺少二维码 enc")
            continue
        }
        if (a.needsLocation && (input.lat.isBlank() || input.lon.isBlank() || input.address.isBlank())) {
            out.add("$label：缺少位置（纬度/经度/地址）")
            continue
        }
        val nm = sess.sign.displayName.ifBlank { sess.name }
        val res = runCatching {
            sess.sign.preSign(a)
            when (a.otherId) {
                0 -> if (sess.sign.isPhotoSign(a.activeId)) {
                    val oid = photoOids[phone]?.ifBlank { null } ?: sess.sign.getObjectId()
                    if (oid == null) "还没上传拍照签到照片（签到页点「上传签到照片」）"
                    else sess.sign.signPhoto(a, nm, oid)
                } else {
                    sess.sign.signGeneral(a, nm)
                }

                3, 5 -> sess.sign.signWithCode(a, nm, input.code)
                4 -> sess.sign.signLocation(a, nm, input.lat, input.lon, input.address)
                2 -> sess.sign.signQrcode(
                    a, nm, input.enc,
                    input.lat.ifBlank { "0" },
                    input.lon.ifBlank { "0" },
                    input.address,
                )

                else -> "不支持的签到类型"
            }
        }.getOrElse { e -> "出错：${e.message ?: ""}" }
        out.add("$label：" + if (res == "success") "签到成功" else res.ifBlank { "无返回" })
    }
    out
}

@Composable
fun SignScreen(modifier: Modifier = Modifier) {
    val c = LocalColors.current
    val ctx = LocalContext.current
    val prefs = remember { ctx.getSharedPreferences("todo", Context.MODE_PRIVATE) }
    val scope = rememberCoroutineScope()

    var accounts by remember { mutableStateOf(loadSignAccounts(prefs)) }
    var checking by remember { mutableStateOf(false) }
    var signing by remember { mutableStateOf(false) }
    var auto by remember { mutableStateOf(false) }
    var progress by remember { mutableStateOf("") }
    var hits by remember { mutableStateOf<List<SignHit>>(emptyList()) }
    var errors by remember { mutableStateOf<List<String>>(emptyList()) }
    var log by remember { mutableStateOf<List<String>>(emptyList()) }
    var showAdd by remember { mutableStateOf(false) }
    var selected by remember {
        mutableStateOf(
            run {
                val all = accounts.map { it.phone }
                val saved = prefs.getStringSet(K_SIGN_SELECTED, null)
                if (saved == null) all.toSet() else all.filter { it in saved }.toSet()
            }
        )
    }
    var editingNote by remember { mutableStateOf<SignAccount?>(null) }
    var photoOids by remember { mutableStateOf(loadPhotoOids(prefs)) }
    var uploading by remember { mutableStateOf(false) }
    val sessions = remember { ConcurrentHashMap<String, AccountSession>() }
    val signedIds = remember { HashSet<String>() }
    var scanTarget by remember { mutableStateOf<String?>(null) }
    var scanned by remember { mutableStateOf<Map<String, String>>(emptyMap()) }

    val scanLauncher = rememberLauncherForActivityResult(ScanContract()) { res ->
        val target = scanTarget
        val raw = res.contents
        if (!raw.isNullOrBlank() && target != null) {
            val enc = parseQrEnc(raw)
            if (enc != null) scanned = scanned + (target to enc)
            else errors = errors + "二维码里没解析出 enc"
        }
        scanTarget = null
    }

    val pickLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri ->
        val target = scanTarget
        if (uri != null && target != null) {
            scope.launch {
                val raw = withContext(Dispatchers.IO) { decodeQrFromUri(ctx, uri) }
                val enc = raw?.let { parseQrEnc(it) }
                if (enc != null) scanned = scanned + (target to enc)
                else errors = errors + "这张图片里没识别到二维码"
                scanTarget = null
            }
        } else {
            scanTarget = null
        }
    }

    val camPermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            runCatching { scanLauncher.launch(scanOptions()) }
        } else {
            errors = errors + "没给相机权限，扫不了二维码"
            scanTarget = null
        }
    }

    fun startScan(activeId: String) {
        scanTarget = activeId
        val granted = ContextCompat.checkSelfPermission(
            ctx, android.Manifest.permission.CAMERA
        ) == PackageManager.PERMISSION_GRANTED
        if (granted) {
            runCatching { scanLauncher.launch(scanOptions()) }
                .onFailure { errors = errors + "打不开扫码界面：${it.message}" }
        } else {
            camPermLauncher.launch(android.Manifest.permission.CAMERA)
        }
    }

    fun startPick(activeId: String) {
        scanTarget = activeId
        runCatching { pickLauncher.launch("image/*") }
            .onFailure { errors = errors + "打不开相册：${it.message}" }
    }

    fun updateAccounts(list: List<SignAccount>) {
        accounts = list
        saveSignAccounts(prefs, list)
    }

    fun selectPhones(set: Set<String>) {
        selected = set
        prefs.edit().putStringSet(K_SIGN_SELECTED, set).apply()
    }

    fun runScan(autoMode: Boolean) {
        if (checking || signing || uploading) return
        if (accounts.isEmpty()) {
            progress = "先在下面添加一个学习通账号"
            return
        }
        val chosen = accounts.filter { it.phone in selected }
        if (chosen.isEmpty()) {
            progress = "先勾选要代签的账号"
            return
        }
        checking = true
        progress = "登录中…"
        errors = emptyList()
        scope.launch {
            try {
                val outcome = withContext(Dispatchers.IO) {
                    scanSign(chosen, sessions) { m ->
                        scope.launch { progress = m }
                    }
                }
                hits = outcome.hits
                errors = outcome.errors
                progress = "检测完成：${outcome.hits.size} 个进行中的签到"
                if (outcome.names.isNotEmpty()) {
                    val updated = accounts.map { a ->
                        val n = outcome.names[a.phone]
                        if (n != null && n != a.name) a.copy(name = n) else a
                    }
                    if (updated != accounts) {
                        accounts = updated
                        saveSignAccounts(prefs, updated)
                    }
                }
                if (autoMode) {
                    val chosenPhones = chosen.map { it.phone }.toSet()
                    val todo = outcome.hits.mapNotNull { h ->
                        val p = h.phones.filter { it in chosenPhones }
                        if (p.isEmpty() || h.activity.otherId != 0 ||
                            h.activity.activeId in signedIds
                        ) null else h.copy(phones = p)
                    }
                    if (todo.isNotEmpty()) {
                        val lines = ArrayList<String>()
                        for (h in todo) {
                            val r = performSign(h, SignInput(), accounts, sessions, photoOids)
                            lines.addAll(r)
                            if (r.any { it.contains("签到成功") }) signedIds.add(h.activity.activeId)
                        }
                        log = lines
                    }
                }
            } catch (e: Exception) {
                errors = listOf(e.message ?: "检测失败")
                progress = ""
            } finally {
                checking = false
            }
        }
    }

    fun doSign(hit: SignHit, input: SignInput) {
        if (signing || checking || uploading) return
        val phones = hit.phones.filter { it in selected }
        if (phones.isEmpty()) {
            log = listOf("没有勾选可签的账号")
            return
        }
        val h = hit.copy(phones = phones)
        signing = true
        log = emptyList()
        scope.launch {
            try {
                val r = performSign(h, input, accounts, sessions, photoOids)
                log = r
                if (r.any { it.contains("签到成功") }) signedIds.add(hit.activity.activeId)
            } catch (e: Exception) {
                log = listOf("出错：${e.message}")
            } finally {
                signing = false
            }
        }
    }

    /** 选好图片后：给每个勾选的账号上传到它自己的超星云盘，记下 objectId */
    fun uploadPhotoToAccounts(uri: Uri) {
        if (uploading || checking || signing) return
        val chosen = accounts.filter { it.phone in selected }
        if (chosen.isEmpty()) {
            log = listOf("先勾选要上传照片的账号")
            return
        }
        uploading = true
        log = emptyList()
        scope.launch {
            val lines = ArrayList<String>()
            try {
                val bytes = withContext(Dispatchers.IO) { compressImage(ctx, uri) }
                if (bytes == null) {
                    lines.add("读取图片失败")
                } else {
                    for (acc in chosen) {
                        val who = acc.note.ifBlank { acc.name }.ifBlank { maskPhoneS(acc.phone) }
                        val res = withContext(Dispatchers.IO) {
                            runCatching {
                                val sess = sessions[acc.phone] ?: AccountSession(acc).also {
                                    sessions[acc.phone] = it
                                }
                                sess.api.login(acc.phone, acc.password)
                                sess.sign.uploadPhoto(bytes, "0.jpg")
                            }
                        }
                        if (res.isSuccess) {
                            photoOids = photoOids + (acc.phone to res.getOrThrow())
                            savePhotoOids(prefs, photoOids)
                            lines.add("$who：照片已上传，拍照签到会用它")
                        } else {
                            val msg = res.exceptionOrNull()?.message ?: "未知错误"
                            lines.add("$who：上传失败 $msg")
                        }
                    }
                }
            } catch (e: Exception) {
                lines.add("出错：${e.message}")
            } finally {
                log = lines
                uploading = false
            }
        }
    }

    val photoPickLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri ->
        if (uri != null) uploadPhotoToAccounts(uri)
    }

    // 自动监听：App 保持运行时每 60 秒扫一轮
    LaunchedEffect(auto) {
        if (auto) {
            while (isActive) {
                if (!checking && !signing) runScan(true)
                delay(60_000)
            }
        }
    }

    val visibleHits = hits.mapNotNull { h ->
        val p = h.phones.filter { it in selected }
        if (p.isEmpty()) null else h.copy(phones = p)
    }

    LazyColumn(
        modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp),
    ) {
        item(key = "acc_head") {
            Row(
                Modifier.fillMaxWidth().padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "代签账号（${selected.size}/${accounts.size}）",
                    color = c.tx, fontSize = 14.sp, fontWeight = FontWeight.Bold,
                )
                Spacer(Modifier.width(8.dp))
                val allOn = accounts.isNotEmpty() && selected.size == accounts.size
                Text(
                    if (allOn) "全不选" else "全选",
                    color = c.blue, fontSize = 12.sp, fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(enabled = accounts.isNotEmpty()) {
                            selectPhones(
                                if (allOn) emptySet()
                                else accounts.map { it.phone }.toSet()
                            )
                        }
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                )
                Spacer(Modifier.weight(1f))
                Text(
                    "＋ 添加",
                    color = c.blue, fontSize = 13.sp, fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable { showAdd = true }
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                )
            }
        }

        if (accounts.isEmpty()) {
            item(key = "acc_empty") {
                Text(
                    "还没有代签账号。点「＋ 添加」输入同学的学习通手机号和密码，就能一次性帮多个人签到。",
                    color = c.dim, fontSize = 12.sp,
                    modifier = Modifier.padding(bottom = 8.dp),
                )
            }
        } else {
            items(accounts, key = { "acc_${it.phone}" }) { a ->
                val checked = a.phone in selected
                fun toggle() {
                    selectPhones(if (checked) selected - a.phone else selected + a.phone)
                }
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(bottom = 8.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(c.card)
                        .border(1.dp, c.line, RoundedCornerShape(12.dp))
                        .padding(start = 4.dp, end = 10.dp, top = 6.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(
                        checked = checked,
                        onCheckedChange = { toggle() },
                        colors = CheckboxDefaults.colors(
                            checkedColor = c.blue,
                            uncheckedColor = c.dim,
                            checkmarkColor = Color.White,
                        ),
                    )
                    Column(
                        Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { toggle() }
                            .padding(vertical = 4.dp),
                    ) {
                        val title = a.note.ifBlank {
                            a.name.ifBlank { maskPhoneS(a.phone) }
                        }
                        Text(
                            title,
                            color = c.tx, fontSize = 14.sp, fontWeight = FontWeight.Bold,
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                        val parts = ArrayList<String>()
                        if (a.note.isNotBlank() && a.name.isNotBlank()) parts.add(a.name)
                        parts.add(maskPhoneS(a.phone))
                        Text(parts.joinToString(" · "), color = c.dim, fontSize = 11.sp)
                    }
                    Text(
                        "备注", color = c.blue, fontSize = 12.sp,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { editingNote = a }
                            .padding(horizontal = 6.dp, vertical = 6.dp),
                    )
                    Text(
                        "删除", color = c.red, fontSize = 12.sp,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable {
                                sessions.remove(a.phone)
                                updateAccounts(accounts.filter { it.phone != a.phone })
                                selectPhones(selected - a.phone)
                                val np = photoOids - a.phone
                                photoOids = np
                                savePhotoOids(prefs, np)
                            }
                            .padding(horizontal = 6.dp, vertical = 6.dp),
                    )
                }
            }
        }

        item(key = "actions") {
            Spacer(Modifier.height(10.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(
                    Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(12.dp))
                        .background(if (checking) c.cardOn else c.blue)
                        .clickable(enabled = !checking && !signing) { runScan(false) }
                        .padding(vertical = 12.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        if (checking) "检测中…" else "检测进行中的签到",
                        color = if (checking) c.dim else Color.White,
                        fontSize = 14.sp, fontWeight = FontWeight.Bold,
                    )
                }
                Text(
                    if (auto) "● 监听中" else "○ 自动监听",
                    color = if (auto) c.green else c.dim,
                    fontSize = 12.sp, fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable { auto = !auto }
                        .padding(horizontal = 6.dp, vertical = 8.dp),
                )
            }
            if (auto) {
                Text(
                    "每 60 秒检测一次：普通签到会自动签；二维码 / 手势 / 签到码 / 位置需要手动填参数。App 需保持运行。",
                    color = c.dim, fontSize = 11.sp,
                    modifier = Modifier.padding(top = 6.dp),
                )
            }
            Spacer(Modifier.height(8.dp))
            Box(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(if (uploading) c.cardOn else c.purple.copy(alpha = 0.16f))
                    .border(1.dp, c.line, RoundedCornerShape(12.dp))
                    .clickable(enabled = !uploading && !checking && !signing) {
                        photoPickLauncher.launch("image/*")
                    }
                    .padding(vertical = 10.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    if (uploading) "正在上传照片…" else "🖼 上传签到照片（给勾选的账号）",
                    color = if (uploading) c.dim else c.purple,
                    fontSize = 13.sp, fontWeight = FontWeight.Bold,
                )
            }
            Text(
                "选一张照片，会分别传到每个勾选账号的超星云盘；拍照签到时自动使用",
                color = c.dim, fontSize = 11.sp,
                modifier = Modifier.padding(top = 4.dp),
            )
            if (progress.isNotBlank()) {
                Text(
                    progress, color = c.dim, fontSize = 12.sp,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
        }

        if (errors.isNotEmpty()) {
            item(key = "errors") {
                Column(Modifier.padding(top = 8.dp)) {
                    errors.forEach { e ->
                        Text("⚠ $e", color = c.red, fontSize = 12.sp)
                    }
                }
            }
        }

        items(visibleHits, key = { "hit_${it.activity.activeId}" }) { hit ->
            key(hit.activity.activeId) {
                SignHitCard(
                    hit = hit,
                    accounts = accounts,
                    busy = signing || checking || uploading,
                    scannedEnc = scanned[hit.activity.activeId],
                    onScan = { startScan(hit.activity.activeId) },
                    onPick = { startPick(hit.activity.activeId) },
                    onSign = { input -> doSign(hit, input) },
                )
            }
        }

        if (log.isNotEmpty()) {
            item(key = "sign_log") {
                Column(
                    Modifier
                        .padding(top = 12.dp)
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(c.card)
                        .border(1.dp, c.line, RoundedCornerShape(12.dp))
                        .padding(14.dp),
                ) {
                    Text("代签结果", color = c.tx, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(6.dp))
                    log.forEach { line ->
                        Text(
                            line,
                            color = if (line.contains("签到成功")) c.green else c.orange,
                            fontSize = 12.sp,
                        )
                    }
                }
            }
        }
    }

    if (showAdd) {
        var ph by remember { mutableStateOf("") }
        var pw by remember { mutableStateOf("") }
        var note by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showAdd = false },
            containerColor = c.card,
            title = { Text("添加代签账号", color = c.tx, fontWeight = FontWeight.Bold) },
            text = {
                Column {
                    Text(
                        "输入同学的学习通手机号和密码，账号只保存在本机，用来帮他签到时登录。",
                        color = c.dim, fontSize = 12.sp,
                    )
                    Spacer(Modifier.height(10.dp))
                    OutlinedTextField(
                        value = ph, onValueChange = { ph = it },
                        label = { Text("手机号") }, singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = pw, onValueChange = { pw = it },
                        label = { Text("密码") }, singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = note, onValueChange = { note = it },
                        label = { Text("备注（可选）") },
                        placeholder = { Text("比如：室友小王") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val p = ph.trim()
                    if (p.length >= 5 && pw.isNotBlank()) {
                        val old = accounts.firstOrNull { it.phone == p }
                        val list = accounts.filter { it.phone != p } + SignAccount(
                            phone = p,
                            password = pw.trim(),
                            name = old?.name ?: "",
                            note = note.trim(),
                        )
                        updateAccounts(list)
                        selectPhones(selected + p)
                        showAdd = false
                    }
                }) { Text("保存", color = c.blue, fontWeight = FontWeight.Bold) }
            },
            dismissButton = {
                TextButton(onClick = { showAdd = false }) { Text("取消", color = c.dim) }
            },
        )
    }

    editingNote?.let { acc ->
        var text by remember(acc.phone) { mutableStateOf(acc.note) }
        AlertDialog(
            onDismissRequest = { editingNote = null },
            containerColor = c.card,
            title = { Text("备注", color = c.tx, fontWeight = FontWeight.Bold) },
            text = {
                Column {
                    Text(
                        maskPhoneS(acc.phone) + (if (acc.name.isNotBlank()) " · ${acc.name}" else ""),
                        color = c.dim, fontSize = 12.sp,
                    )
                    Spacer(Modifier.height(10.dp))
                    OutlinedTextField(
                        value = text, onValueChange = { text = it },
                        label = { Text("备注") },
                        placeholder = { Text("比如：室友小王") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val list = accounts.map {
                        if (it.phone == acc.phone) it.copy(note = text.trim()) else it
                    }
                    updateAccounts(list)
                    editingNote = null
                }) { Text("保存", color = c.blue, fontWeight = FontWeight.Bold) }
            },
            dismissButton = {
                TextButton(onClick = { editingNote = null }) { Text("取消", color = c.dim) }
            },
        )
    }
}

@Composable
private fun SignScanBtn(text: String, modifier: Modifier, onClick: () -> Unit) {
    val c = LocalColors.current
    Box(
        modifier
            .clip(RoundedCornerShape(10.dp))
            .background(c.cardOn)
            .border(1.dp, c.line, RoundedCornerShape(10.dp))
            .clickable { onClick() }
            .padding(vertical = 9.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, color = c.blue, fontSize = 12.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun SignHitCard(
    hit: SignHit,
    accounts: List<SignAccount>,
    busy: Boolean,
    scannedEnc: String?,
    onScan: () -> Unit,
    onPick: () -> Unit,
    onSign: (SignInput) -> Unit,
) {
    val c = LocalColors.current
    val a = hit.activity
    var code by remember { mutableStateOf("") }
    var enc by remember { mutableStateOf("") }
    var lat by remember { mutableStateOf("") }
    var lon by remember { mutableStateOf("") }
    var address by remember { mutableStateOf("") }

    LaunchedEffect(scannedEnc) {
        if (!scannedEnc.isNullOrBlank()) enc = scannedEnc
    }

    Column(
        Modifier
            .fillMaxWidth()
            .padding(top = 12.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(c.card)
            .border(1.dp, c.line, RoundedCornerShape(14.dp))
            .padding(14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(a.typeName, color = c.blue, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.width(8.dp))
            Text(
                hit.activity.courseName,
                color = c.dim, fontSize = 12.sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.height(6.dp))
        Text(a.name, color = c.tx, fontSize = 15.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(4.dp))
        val names = hit.phones.map { p ->
            val acc = accounts.firstOrNull { it.phone == p }
            acc?.note?.ifBlank { null } ?: acc?.name?.ifBlank { null } ?: maskPhoneS(p)
        }
        Text(
            "可签账号（${hit.phones.size}）：${names.joinToString("、")}",
            color = c.dim, fontSize = 12.sp,
        )
        Spacer(Modifier.height(8.dp))

        if (a.needsCode) {
            OutlinedTextField(
                value = code, onValueChange = { code = it },
                label = { Text(if (a.otherId == 5) "签到码" else "手势轨迹码") },
                singleLine = true, modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(6.dp))
        }
        if (a.needsEnc) {
            OutlinedTextField(
                value = enc, onValueChange = { enc = it },
                label = { Text("二维码 enc") },
                singleLine = true, modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SignScanBtn("📷 扫二维码", Modifier.weight(1f), onScan)
                SignScanBtn("🖼 从图片识别", Modifier.weight(1f), onPick)
            }
            Spacer(Modifier.height(6.dp))
        }
        if (a.otherId == 2 || a.otherId == 4) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = lat, onValueChange = { lat = it },
                    label = { Text(if (a.otherId == 2) "纬度（可选）" else "纬度") },
                    singleLine = true, modifier = Modifier.weight(1f),
                )
                OutlinedTextField(
                    value = lon, onValueChange = { lon = it },
                    label = { Text(if (a.otherId == 2) "经度（可选）" else "经度") },
                    singleLine = true, modifier = Modifier.weight(1f),
                )
            }
            Spacer(Modifier.height(6.dp))
            OutlinedTextField(
                value = address, onValueChange = { address = it },
                label = { Text(if (a.otherId == 2) "地址（可选）" else "地址") },
                singleLine = true, modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(6.dp))
        }
        if (a.otherId == 0) {
            Text(
                "普通签到直接签；如果老师开了拍照签到，会从超星云盘根目录取 0.jpg / 0.png 提交。",
                color = c.dim, fontSize = 11.sp,
            )
            Spacer(Modifier.height(6.dp))
        }

        Box(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(if (busy) c.cardOn else c.green)
                .clickable(enabled = !busy) {
                    onSign(SignInput(code.trim(), enc.trim(), lat.trim(), lon.trim(), address.trim()))
                }
                .padding(vertical = 10.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                if (busy) "处理中…" else "帮这 ${hit.phones.size} 人签",
                color = if (busy) c.dim else Color(0xFF08200F),
                fontSize = 14.sp, fontWeight = FontWeight.Bold,
            )
        }
    }
}
