package dev.trident.app.data

import android.content.Context
import android.os.Build
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 现场崩溃留证：非 release 场景没有 Play 控制台，出问题只能靠手机本地这一点记录。
 * 只写类名、消息和栈的前 12 行，不写位置数据。
 */
object CrashLog {
    /** Activity 重建会重复调用 install()，只装一层，避免处理器无限套娃 */
    private var installed = false

    private fun dir(ctx: Context) = File(ctx.cacheDir, "diag").apply { mkdirs() }
    private fun file(ctx: Context) = File(dir(ctx), "last-crash.txt")

    fun install(ctx: Context) {
        if (installed) return
        installed = true
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            runCatching {
                val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
                val body = buildString {
                    append(stamp).append(' ')
                    append(Build.MANUFACTURER).append(' ').append(Build.MODEL)
                    append(" api ").append(Build.VERSION.SDK_INT).append('\n')
                    append(e.javaClass.name).append(": ").append(e.message ?: "").append('\n')
                    e.stackTrace.take(12).forEach { append("  at ").append(it).append('\n') }
                }
                file(ctx).writeText(body)
            }
            prev?.uncaughtException(t, e)
        }
    }

    /** 供界面显示：只给一行摘要，没有崩溃返回 null */
    fun last(ctx: Context): String? = runCatching {
        val f = file(ctx)
        if (!f.exists()) null else f.readLines().take(2).joinToString(" · ").ifBlank { null }
    }.getOrNull()

    fun clear(ctx: Context) {
        runCatching { file(ctx).delete() }
    }
}
