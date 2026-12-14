package com.chaoxing.todo

import android.Manifest
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.provider.CalendarContract
import androidx.core.content.ContextCompat
import java.security.MessageDigest

/**
 * 把没交的作业 / 要考的试写进手机系统日历。
 *
 * 走 CalendarContract：
 *  - 优先建一个本 App 专属的本地日历（ACCOUNT_TYPE_LOCAL），不污染别的日历
 *  - 建不出来（部分 ROM 限制）就退回系统主日历
 *  - 每条事件挂两个提醒：截止前 24 小时、2 小时
 *  - 用 UID_2445 做身份，刷新时只增删改差的那些，不重复插入
 */
object CalendarSync {

    private const val ACC_NAME = "学习通待办"
    private const val UID_PREFIX = "cxtodo-"

    fun hasPermission(ctx: Context): Boolean =
        ContextCompat.checkSelfPermission(ctx, Manifest.permission.READ_CALENDAR) ==
                PackageManager.PERMISSION_GRANTED &&
                ContextCompat.checkSelfPermission(ctx, Manifest.permission.WRITE_CALENDAR) ==
                PackageManager.PERMISSION_GRANTED

    /** 稳定的业务 ID：课程+标题+截止时间 */
    private fun uidOf(t: Todo): String {
        val raw = "${t.course}|${t.title}|${t.due}"
        val md = MessageDigest.getInstance("MD5").digest(raw.toByteArray())
        return UID_PREFIX + md.joinToString("") { "%02x".format(it) }
    }

    /** 拿到（或创建）用来放事件的日历 id；失败返回 null */
    private fun ensureCalendar(ctx: Context): Long? {
        val resolver = ctx.contentResolver
        val proj = arrayOf(
            CalendarContract.Calendars._ID,
            CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL,
            CalendarContract.Calendars.IS_PRIMARY,
        )

        // 1) 找自己建过的
        resolver.query(
            CalendarContract.Calendars.CONTENT_URI, proj,
            "${CalendarContract.Calendars.ACCOUNT_NAME}=? AND " +
                    "${CalendarContract.Calendars.ACCOUNT_TYPE}=?",
            arrayOf(ACC_NAME, CalendarContract.ACCOUNT_TYPE_LOCAL), null,
        )?.use { c ->
            if (c.moveToFirst()) return c.getLong(0)
        }

        // 2) 建一个
        val values = ContentValues().apply {
            put(CalendarContract.Calendars.ACCOUNT_NAME, ACC_NAME)
            put(CalendarContract.Calendars.ACCOUNT_TYPE, CalendarContract.ACCOUNT_TYPE_LOCAL)
            put(CalendarContract.Calendars.NAME, ACC_NAME)
            put(CalendarContract.Calendars.CALENDAR_DISPLAY_NAME, ACC_NAME)
            put(CalendarContract.Calendars.CALENDAR_COLOR, 0xFF5B9DFF.toInt())
            put(CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL,
                CalendarContract.Calendars.CAL_ACCESS_OWNER)
            put(CalendarContract.Calendars.OWNER_ACCOUNT, ACC_NAME)
            put(CalendarContract.Calendars.SYNC_EVENTS, 1)
            put(CalendarContract.Calendars.VISIBLE, 1)
        }
        val syncUri = CalendarContract.Calendars.CONTENT_URI.buildUpon()
            .appendQueryParameter(CalendarContract.CALLER_IS_SYNCADAPTER, "true")
            .appendQueryParameter(CalendarContract.Calendars.ACCOUNT_NAME, ACC_NAME)
            .appendQueryParameter(
                CalendarContract.Calendars.ACCOUNT_TYPE, CalendarContract.ACCOUNT_TYPE_LOCAL
            )
            .build()
        runCatching { resolver.insert(syncUri, values) }.getOrNull()?.let {
            return ContentUris.parseId(it)
        }

        // 3) 兜底：系统里第一个可写的日历
        resolver.query(CalendarContract.Calendars.CONTENT_URI, proj, null, null, null)?.use { c ->
            while (c.moveToNext()) {
                val level = c.getInt(1)
                if (level >= CalendarContract.Calendars.CAL_ACCESS_CONTRIBUTOR) return c.getLong(0)
            }
        }
        return null
    }

    /**
     * 同步：只处理「还要做且没逾期」的项（逾期的写进日历也没意义）。
     * @return 结果描述，给界面显示
     */
    fun sync(ctx: Context, all: List<Todo>): String {
        if (!hasPermission(ctx)) return "没有日历权限"

        val calId = ensureCalendar(ctx) ?: return "找不到可写入的日历"
        val resolver = ctx.contentResolver

        // 想要写进去的
        val want = LinkedHashMap<String, Todo>()
        for (t in all) {
            if (!t.isTodo) continue                       // 已完成/待批阅不管
            val end = t.targetMs
            if (end <= 0 || end < System.currentTimeMillis()) continue   // 无时间或已逾期
            want[uidOf(t)] = t
        }

        // 已经在日历里的
        val existing = HashMap<String, Long>()
        runCatching {
            resolver.query(
                CalendarContract.Events.CONTENT_URI,
                arrayOf(CalendarContract.Events._ID, CalendarContract.Events.UID_2445),
                "${CalendarContract.Events.CALENDAR_ID}=? AND ${CalendarContract.Events.UID_2445} LIKE ?",
                arrayOf(calId.toString(), "$UID_PREFIX%"), null,
            )?.use { c ->
                while (c.moveToNext()) {
                    c.getString(1)?.let { existing[it] = c.getLong(0) }
                }
            }
        }

        // 删掉已经不需要的（交了 / 删了 / 改时间换了 uid）
        var removed = 0
        for ((uid, id) in existing) {
            if (uid in want) continue
            runCatching {
                resolver.delete(
                    ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, id),
                    null, null,
                )
            }
            removed++
        }

        // 插入新的
        var added = 0
        for ((uid, t) in want) {
            if (uid in existing) continue
            val start = t.sortMs.takeIf { it > 0 } ?: t.targetMs
            val end = t.targetMs.takeIf { it > start } ?: (start + 30 * 60_000L)

            val values = ContentValues().apply {
                put(CalendarContract.Events.CALENDAR_ID, calId)
                put(CalendarContract.Events.TITLE, "[${t.kind}] ${t.label} · ${t.title}")
                put(CalendarContract.Events.DESCRIPTION, buildString {
                    append(if (t.isExam) "考试时间 " else "截止 ")
                    append(t.due)
                    if (t.isExam && t.end.isNotBlank()) {
                        append(" ~ ").append(t.end.substringAfter(' '))
                    }
                    if (t.url.isNotBlank()) append("\n").append(t.url)
                })
                put(CalendarContract.Events.DTSTART, start)
                put(CalendarContract.Events.DTEND, end)
                put(CalendarContract.Events.EVENT_TIMEZONE, "Asia/Shanghai")
                put(CalendarContract.Events.HAS_ALARM, 1)
                put(CalendarContract.Events.UID_2445, uid)
                if (t.url.isNotBlank()) put(CalendarContract.Events.CUSTOM_APP_URI, t.url)
            }

            val uri = runCatching {
                resolver.insert(CalendarContract.Events.CONTENT_URI, values)
            }.getOrNull() ?: continue

            val eventId = ContentUris.parseId(uri)
            // 截止前 24 小时 + 2 小时
            for (minutes in intArrayOf(24 * 60, 2 * 60)) {
                runCatching {
                    resolver.insert(
                        CalendarContract.Reminders.CONTENT_URI,
                        ContentValues().apply {
                            put(CalendarContract.Reminders.EVENT_ID, eventId)
                            put(CalendarContract.Reminders.MINUTES, minutes)
                            put(
                                CalendarContract.Reminders.METHOD,
                                CalendarContract.Reminders.METHOD_ALERT
                            )
                        },
                    )
                }
            }
            added++
        }

        return when {
            added == 0 && removed == 0 -> "日历已是最新（${want.size} 条）"
            else -> "已写入 $added 条、清掉 $removed 条到「$ACC_NAME」日历"
        }
    }
}
