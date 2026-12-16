package com.chaoxing.todo

import android.util.Base64
import org.json.JSONObject
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.UUID

/**
 * 学习通签到接口（按 HEDBS/chaoxing-sign 的实现移植）
 *
 * 支持类型（otherId）：
 *   0  普通签到 / 拍照签到（需查详情确认是否拍照）
 *   2  二维码签到（需要 enc，来自二维码内容）
 *   3  手势签到（需要手势轨迹码）
 *   4  位置签到（需要纬度 / 经度 / 地址）
 *   5  签到码签到
 */
private const val SIGN_BASE = "https://mobilelearn.chaoxing.com"

data class SignCourse(
    val courseId: String,
    val classId: String,
    val courseName: String,
    val className: String,
    val chatid: String = "",
)

data class SignActivity(
    val activeId: String,
    val name: String,
    val otherId: Int,
    val courseId: String,
    val classId: String,
    val courseName: String,
    val startTime: Long,
) {
    val typeName: String
        get() = when (otherId) {
            0 -> "普通/拍照"
            2 -> "二维码"
            3 -> "手势"
            4 -> "位置"
            5 -> "签到码"
            else -> "未知"
        }

    val needsCode: Boolean get() = otherId == 3 || otherId == 5
    val needsEnc: Boolean get() = otherId == 2
    val needsLocation: Boolean get() = otherId == 4
}

data class SignAccount(
    val phone: String,
    val password: String,
    val name: String = "",
    val note: String = "",
)

class SignApi(val api: ChaoxingApi) {

    val session: Session get() = api.session

    private val uid: String get() = session.cookie("_uid").orEmpty()
    private val fid: String get() = session.cookie("fid") ?: "-1"

    var displayName: String = ""
        private set

    /** 设备指纹：App 里由 CLIENT_DEVICE_FLAG 提供；没有时用稳定随机串（同参考实现） */
    private val deviceCode: String by lazy {
        val seed = UUID.randomUUID().toString().replace("-", "") +
                UUID.randomUUID().toString().replace("-", "")
        val raw = MessageDigest.getInstance("SHA-256").digest(seed.toByteArray())
        Base64.encodeToString(raw + raw, Base64.NO_WRAP)
    }

    private fun enc(s: String): String =
        URLEncoder.encode(s, "UTF-8").replace("+", "%20")

    /** 从账号管理页抓真实姓名（签到接口要 name 参数） */
    fun resolveName(): String {
        if (displayName.isNotBlank()) return displayName
        val html = runCatching {
            session.request(
                "https://passport2.chaoxing.com/mooc/accountManage",
                referer = "https://i.chaoxing.com",
            )
        }.getOrDefault("")
        val m = Regex("""class="fr colorBlue"[^>]*>\s*([^<\s]+)\s*</p>""").find(html)
        if (m != null) displayName = m.groupValues[1].trim()
        return displayName
    }

    /** 课程列表：backclazzdata 的 channelList 里抠 courseId / classId */
    fun courses(): List<SignCourse> {
        val body = session.request(
            "https://mooc1-api.chaoxing.com/mycourse/backclazzdata?rss=1",
            referer = "https://i.chaoxing.com",
        )
        val root = JSONObject(body)
        val channels = root.optJSONArray("channelList") ?: return emptyList()
        val out = ArrayList<SignCourse>()
        val seen = HashSet<String>()
        for (i in 0 until channels.length()) {
            val ch = channels.optJSONObject(i) ?: continue
            val content = ch.optJSONObject("content") ?: continue
            val classId = content.optString("id")
            val chatid = content.optString("chatid")
            val className = content.optString("name")
            val courseObj = content.optJSONObject("course") ?: continue
            val arr = courseObj.optJSONArray("data") ?: continue
            for (j in 0 until arr.length()) {
                val c = arr.optJSONObject(j) ?: continue
                val cid = c.optString("id")
                val key = "$cid|$classId"
                if (!seen.add(key)) continue
                out.add(
                    SignCourse(
                        courseId = cid,
                        classId = classId,
                        courseName = c.optString("name"),
                        className = className,
                        chatid = chatid,
                    )
                )
            }
        }
        return out
    }

    /** 查这门课当前进行中的签到活动（开始 2 小时内的有效活动） */
    fun activeSign(c: SignCourse): SignActivity? {
        val url = "$SIGN_BASE/v2/apis/active/student/activelist" +
                "?fid=0&courseId=${c.courseId}&classId=${c.classId}&_=${System.currentTimeMillis()}"
        val body = runCatching { session.request(url) }.getOrNull() ?: return null
        val root = runCatching { JSONObject(body) }.getOrNull() ?: return null
        val list = root.optJSONObject("data")?.optJSONArray("activeList") ?: return null
        val now = System.currentTimeMillis()
        for (i in 0 until list.length()) {
            val a = list.optJSONObject(i) ?: continue
            if (a.optInt("status", -1) != 1) continue
            val otherId = a.optInt("otherId", -1)
            if (otherId < 0 || otherId > 5) continue
            val start = a.optLong("startTime", 0L)
            if (start > 0L && now - start > 7_200_000L) continue
            return SignActivity(
                activeId = a.optString("id"),
                name = a.optString("nameOne").ifBlank { a.optString("name") },
                otherId = otherId,
                courseId = c.courseId,
                classId = c.classId,
                courseName = c.courseName,
                startTime = start,
            )
        }
        return null
    }

    /** 模拟 App 打开签到页：preSign → analysis 取 code → analysis2 */
    fun preSign(a: SignActivity) {
        runCatching {
            session.request(
                "$SIGN_BASE/newsign/preSign?courseId=${a.courseId}&classId=${a.classId}" +
                        "&activePrimaryId=${a.activeId}&general=1&sys=1&ls=1&appType=15" +
                        "&tid=&uid=${enc(uid)}&ut=s"
            )
        }
        val r = runCatching {
            session.request("$SIGN_BASE/pptSign/analysis?vs=1&DB_STRATEGY=RANDOM&aid=${a.activeId}")
        }.getOrDefault("")
        val m = Regex("""code='\+'([^']*)""").find(r)
        if (m != null) {
            runCatching {
                session.request(
                    "$SIGN_BASE/pptSign/analysis2?DB_STRATEGY=RANDOM&code=${m.groupValues[1]}"
                )
            }
        }
    }

    fun signGeneral(a: SignActivity, name: String): String {
        val url = "$SIGN_BASE/pptSign/stuSignajax?activeId=${a.activeId}&uid=${enc(uid)}&clientip=" +
                "&latitude=-1&longitude=-1&appType=15&fid=${enc(fid)}&name=${enc(name)}"
        return session.request(url).trim()
    }

    /** 手势 / 签到码：先 checkSignCode 校验，通过再提交 */
    fun signWithCode(a: SignActivity, name: String, signCode: String): String {
        val check = runCatching {
            session.request(
                "https://mobilelearn.chaoxing.com/widget/sign/pcStuSignController/checkSignCode" +
                        "?activeId=${a.activeId}&signCode=${enc(signCode)}"
            )
        }.getOrNull().orEmpty()
        val j = runCatching { JSONObject(check) }.getOrNull()
        if (j == null || j.optInt("result", 0) != 1) {
            val msg = j?.optString("errorMsg").orEmpty().ifBlank { check.take(80) }
            return "码校验失败: $msg"
        }
        val url = "$SIGN_BASE/pptSign/stuSignajax?activeId=${a.activeId}&uid=${enc(uid)}&clientip=" +
                "&latitude=&longitude=&appType=15&fid=${enc(fid)}&name=${enc(name)}&signCode=${enc(signCode)}"
        return session.request(url).trim()
    }

    fun signLocation(a: SignActivity, name: String, lat: String, lon: String, address: String): String {
        val url = "$SIGN_BASE/pptSign/stuSignajax?name=${enc(name)}&address=${enc(address)}" +
                "&activeId=${a.activeId}&uid=${enc(uid)}&clientip=&latitude=${enc(lat)}&longitude=${enc(lon)}" +
                "&fid=${enc(fid)}&appType=15&ifTiJiao=1"
        return session.request(url).trim()
    }

    /**
     * 拍照签到提交。
     *
     * 必须带 photoResult，否则服务端报 photoAuthError_PCR007（照片鉴权失败）。
     * H5 里是 PHOTO_RESULT = JSON.stringify(object)，而 object 形如
     *   {"files":"[{\"name\":\"x.jpg\",\"objectid\":\"...\",\"type\":\"jpg\"}]"}
     * 注意 files 的值是一段 JSON 字符串，不是数组 —— 少这一层会校验不过。
     */
    fun signPhoto(a: SignActivity, name: String, objectId: String): String {
        val filesJson = org.json.JSONArray().put(JSONObject().apply {
            put("name", "0.jpg")
            put("objectid", objectId)
            put("type", "jpg")
        }).toString()
        val photoResult = JSONObject().apply {
            put("files", filesJson)
        }.toString()

        val form = linkedMapOf(
            "activeId" to a.activeId,
            "courseId" to a.courseId,
            "uid" to uid,
            "clientip" to "",
            "useragent" to "",
            "latitude" to "-1",
            "longitude" to "-1",
            "appType" to "15",
            "fid" to fid,
            "objectId" to objectId,
            "name" to name,
            "validate" to "",
            "deviceCode" to deviceCode,
            "photoResult" to photoResult,
        )
        return session.request(
            "$SIGN_BASE/pptSign/stuSignajax",
            form = form,
            referer = "$SIGN_BASE/newsign/preSign",
            extraHeaders = mapOf("X-Requested-With" to "XMLHttpRequest"),
        ).trim()
    }

    fun signQrcode(
        a: SignActivity, name: String, encParam: String,
        lat: String, lon: String, address: String,
    ): String {
        val loc = JSONObject().apply {
            put("result", "1")
            put("address", address)
            put("latitude", lat.toDoubleOrNull() ?: 0.0)
            put("longitude", lon.toDoubleOrNull() ?: 0.0)
            put("altitude", 100.0)
        }.toString()
        val url = "$SIGN_BASE/pptSign/stuSignajax?enc=${enc(encParam)}&name=${enc(name)}" +
                "&activeId=${a.activeId}&uid=${enc(uid)}&clientip=&location=${enc(loc)}" +
                "&latitude=-1&longitude=-1&fid=${enc(fid)}&appType=15"
        return session.request(url).trim()
    }

    /** otherId==0 时再查活动详情，看是不是拍照签到 */
    fun isPhotoSign(activeId: String): Boolean {
        val body = runCatching {
            session.request("$SIGN_BASE/v2/apis/active/getPPTActiveInfo?activeId=$activeId")
        }.getOrNull() ?: return false
        val j = runCatching { JSONObject(body) }.getOrNull() ?: return false
        return j.optJSONObject("data")?.optInt("ifphoto", 0) == 1
    }

    /** 拍照签到：从超星云盘根目录找 0.jpg / 0.png，返回 objectId */
    fun getObjectId(): String? {
        val index = runCatching {
            session.request("https://pan-yz.cldisk.com/pcuserpan/index")
        }.getOrNull() ?: return null
        val encstr = Regex("""const encstr = "([0-9a-f]+)"""").find(index)?.groupValues?.get(1)
            ?: return null
        val rootdir = Regex("""const rootdir = "(\d+)"""").find(index)?.groupValues?.get(1)
            ?: return null
        val puid = Regex("""const currentPuid = "(\d+)"""").find(index)?.groupValues?.get(1)
            ?: return null
        val url = "https://pan-yz.cldisk.com/opt/listres" +
                "?puid=$puid&shareid=0&parentId=$rootdir&page=1&size=100&enc=$encstr" +
                "&filterType=&orderField=&orderType="
        val body = runCatching {
            session.request(url, referer = "https://pan-yz.cldisk.com/pcuserpan/index")
        }.getOrNull() ?: return null
        val j = runCatching { JSONObject(body) }.getOrNull() ?: return null
        val list = j.optJSONArray("list") ?: return null
        for (i in 0 until list.length()) {
            val f = list.optJSONObject(i) ?: continue
            val n = f.optString("name")
            if (n == "0.jpg" || n == "0.png") {
                val oid = f.optString("objectId")
                if (oid.isNotBlank()) return oid
                val id = f.optString("id")
                if (id.isNotBlank()) return id
            }
        }
        return null
    }

    /**
     * 把选好的照片上传到本账号的超星云盘，返回 objectId。
     * 流程：GET /api/token/uservalid 拿 _token → POST /upload?puid=UID&_token=...
     *      multipart 字段 file（文件名用 0.jpg，和云盘 0.jpg 约定一致）。
     */
    fun uploadPhoto(bytes: ByteArray, fileName: String = "0.jpg"): String {
        val tokenBody = session.request("https://pan-yz.chaoxing.com/api/token/uservalid")
        val tj = runCatching { JSONObject(tokenBody) }.getOrNull()
        val token = tj?.optString("_token").orEmpty()
        if (token.isBlank()) throw RuntimeException("拿不到云盘上传 token（登录可能失效）")

        val puid = session.cookie("UID")
            ?: session.cookie("_uid")
            ?: session.cookie("sso_puid")
            ?: ""
        if (puid.isBlank()) throw RuntimeException("缺少 UID")

        val url = "https://pan-yz.chaoxing.com/upload?_from=mobilelearn&_token=${enc(token)}"
        val body = session.upload(
            url = url,
            field = "file",
            fileName = fileName,
            contentType = "image/jpeg",
            bytes = bytes,
            referer = "https://pan-yz.chaoxing.com/",
            fields = mapOf("puid" to puid),
        )
        val j = runCatching { JSONObject(body) }.getOrNull()
        val oid = j?.optString("objectid").orEmpty()
            .ifBlank { j?.optString("objectId").orEmpty() }
        if (oid.isBlank()) throw RuntimeException("上传失败：${body.take(80)}")
        return oid
    }
}
