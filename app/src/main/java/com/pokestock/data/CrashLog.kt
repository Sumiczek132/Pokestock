package com.pokestock.data

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * Notes why the app stopped, so a crash can be fixed from what happened rather than by guessing.
 * Stays on the phone unless you share it. Holds code positions only, nothing from the collection.
 */
object CrashLog {
    data class Stop(val at: Long, val why: String, val detail: String)

    private fun file(ctx: Context) = File(ctx.filesDir, "last-crash.txt")

    fun install(ctx: Context) {
        val before = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            try {
                val sw = StringWriter(); e.printStackTrace(PrintWriter(sw))
                val rt = Runtime.getRuntime()
                file(ctx).writeText("${System.currentTimeMillis()}\nThread ${t.name}, memory ${(rt.totalMemory() - rt.freeMemory()) shr 20} of ${rt.maxMemory() shr 20} MB\n" + sw.toString().take(12000))
            } catch (_: Throwable) {}
            before?.uncaughtException(t, e)
        }
    }

    /** Recent times the app stopped by itself, newest first. Android's own record covers versions before this one too. */
    fun recent(ctx: Context): List<Stop> {
        val out = ArrayList<Stop>()
        runCatching {
            val f = file(ctx)
            if (f.exists()) { val s = f.readText(); out.add(Stop(s.substringBefore('\n').toLong(), "Crashed", s.substringAfter('\n'))) }
        }
        if (Build.VERSION.SDK_INT >= 30) runCatching {
            ctx.getSystemService(ActivityManager::class.java).getHistoricalProcessExitReasons(null, 0, 30).forEach { i ->
                val front = i.importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE
                val why = when (i.reason) {
                    ApplicationExitInfo.REASON_CRASH -> "Crashed"
                    ApplicationExitInfo.REASON_CRASH_NATIVE -> "Crashed (system part)"
                    ApplicationExitInfo.REASON_ANR -> "Stopped responding"
                    ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> "Didn't start"
                    ApplicationExitInfo.REASON_LOW_MEMORY -> if (front) "Phone ran out of memory" else null
                    ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> if (front) "Used too much power or memory" else null
                    else -> null
                } ?: return@forEach
                if (out.any { kotlin.math.abs(it.at - i.timestamp) < 15_000 }) return@forEach
                val trace = if (i.reason == ApplicationExitInfo.REASON_ANR) runCatching { i.traceInputStream?.bufferedReader()?.use { r -> mainThread(r.readText()) } }.getOrNull() else null
                out.add(Stop(i.timestamp, why, "${i.description ?: ""}\nmemory ${i.pss shr 10} MB\n${trace ?: ""}".trim()))
            }
        }
        return out.sortedByDescending { it.at }.take(8)
    }

    private fun mainThread(s: String): String {
        val at = s.indexOf("\"main\"")
        return if (at < 0) s.take(3000) else s.substring(at).substringBefore("\n\n").take(6000)
    }

    fun time(at: Long): String = Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("d MMM, HH:mm"))

    fun report(ctx: Context, version: String): String = buildString {
        append("Pokestock $version, Android ${Build.VERSION.RELEASE}, ${Build.MODEL}\nOpened in ${AppState.loadMs} ms (${AppState.loadParts})\n")
        recent(ctx).forEach { append("\n--- ${time(it.at)}: ${it.why}\n${it.detail}\n") }
    }
}
