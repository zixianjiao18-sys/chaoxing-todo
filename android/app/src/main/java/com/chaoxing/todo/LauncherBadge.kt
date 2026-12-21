package com.chaoxing.todo

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle

/**
 * 桌面图标数字角标。
 *
 * OriginOS（vivo / iQOO）的系统 API 是 ContentProvider：
 *   content://com.vivo.abe.provider.launcher.notification.num
 *   call("change_badge", null, {package, class, badgenumber})
 * 不需要发通知，应用存活时调用即可（需在系统设置里打开「桌面图标角标」，
 * 并在 Manifest 声明 com.vivo.notification.permission.BADGE_ICON）。
 * 旧 Funtouch 走广播 launcher.action.CHANGE_APPLICATION_NOTIFICATION_NUM。
 */
object LauncherBadge {

    private val ORIGIN_PROVIDER = Uri.parse(
        "content://com.vivo.abe.provider.launcher.notification.num"
    )

    fun set(ctx: Context, count: Int) {
        val n = count.coerceAtLeast(0)
        val launcherClass = runCatching {
            ctx.packageManager.getLaunchIntentForPackage(ctx.packageName)?.component?.className
        }.getOrNull().orEmpty()

        // OriginOS：ContentProvider 直写
        runCatching {
            val extra = Bundle().apply {
                putString("package", ctx.packageName)
                putString("class", launcherClass)
                putInt("badgenumber", n)
            }
            val client = ctx.contentResolver
                .acquireUnstableContentProviderClient(ORIGIN_PROVIDER)
            if (client != null) {
                try {
                    client.call("change_badge", null, extra)
                } finally {
                    client.close()
                }
            }
        }

        // 旧 Funtouch / vivo 桌面广播
        runCatching {
            val i = Intent("launcher.action.CHANGE_APPLICATION_NOTIFICATION_NUM").apply {
                putExtra("packageName", ctx.packageName)
                putExtra("className", launcherClass)
                putExtra("notificationNum", n)
                addFlags(0x01000000) // FLAG_RECEIVER_INCLUDE_BACKGROUND
            }
            ctx.sendBroadcast(i)
        }

        // 部分桌面支持的标准角标广播（其他机型兜底）
        runCatching {
            val i = Intent("android.intent.action.BADGE_COUNT_UPDATE").apply {
                putExtra("badge_count", n)
                putExtra("badge_count_package_name", ctx.packageName)
                putExtra("badge_count_class_name", launcherClass)
            }
            ctx.sendBroadcast(i)
        }
    }
}
