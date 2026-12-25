package com.eslam.nobodyai

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

data class UpdateInfo(val version: String, val apkUrl: String, val notes: String)

/** تحديث داخل التطبيق من GitHub Releases (رابط مباشر .apk). */
object Updater {
    private const val API =
        "https://api.github.com/repos/eslamfifty40-byte/nobody-ai/releases/latest"

    fun currentVersion(ctx: Context): String = try {
        ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: "1.0.0"
    } catch (e: Exception) { "1.0.0" }

    private fun newer(a: String, b: String): Boolean {
        val pa = a.trim().removePrefix("v").split(".").map { it.filter { c -> c.isDigit() }.toIntOrNull() ?: 0 }
        val pb = b.trim().removePrefix("v").split(".").map { it.filter { c -> c.isDigit() }.toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(pa.size, pb.size)) {
            val x = pa.getOrElse(i) { 0 }; val y = pb.getOrElse(i) { 0 }
            if (x != y) return x > y
        }
        return false
    }

    /** بيرجع UpdateInfo لو فيه أحدث، null لو مفيش أو فشل الاتصال. يتنادى من Thread. */
    fun check(ctx: Context): UpdateInfo? {
        return try {
            val conn = URL(API).openConnection() as HttpURLConnection
            conn.setRequestProperty("Accept", "application/vnd.github+json")
            conn.setRequestProperty("User-Agent", "NOBODY-AI")
            conn.connectTimeout = 15000; conn.readTimeout = 15000
            if (conn.responseCode != 200) return null
            val body = conn.inputStream.bufferedReader().readText()
            val json = JSONObject(body)
            val tag = json.optString("tag_name", "")
            if (!newer(tag, currentVersion(ctx))) return null
            val assets = json.optJSONArray("assets") ?: return null
            var apkUrl: String? = null
            for (i in 0 until assets.length()) {
                val a = assets.getJSONObject(i)
                val name = a.optString("name", "")
                if (name.endsWith(".apk", ignoreCase = true)) {
                    apkUrl = a.optString("browser_download_url")
                    if (name.equals("NOBODY-AI.apk", ignoreCase = true)) break
                }
            }
            val url = apkUrl ?: return null
            UpdateInfo(tag.removePrefix("v"), url, json.optString("body", ""))
        } catch (e: Exception) { null }
    }

    /** ينزّل الـAPK جوه التطبيق وبعدين يفتح التثبيت. يتنادى من Thread. */
    fun downloadAndInstall(ctx: Context, info: UpdateInfo, onProgress: (Int) -> Unit): String {
        return try {
            val dir = File(ctx.cacheDir, "updates").apply { mkdirs() }
            val out = File(dir, "NOBODY-AI-${info.version}.apk")
            val conn = URL(info.apkUrl).openConnection() as HttpURLConnection
            conn.instanceFollowRedirects = true
            conn.setRequestProperty("User-Agent", "NOBODY-AI")
            conn.connectTimeout = 20000; conn.readTimeout = 60000
            val total = conn.contentLengthLong
            conn.inputStream.use { input ->
                out.outputStream().use { output ->
                    val buf = ByteArray(64 * 1024)
                    var done = 0L
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        output.write(buf, 0, n); done += n
                        if (total > 0) onProgress(((done * 100) / total).toInt())
                    }
                }
            }
            if (out.length() < 100_000) return "التنزيل مكملش، جرب تاني."
            if (!ctx.packageManager.canRequestPackageInstalls()) {
                ctx.startActivity(
                    Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${ctx.packageName}"))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
                return "فعّل «السماح بتثبيت التطبيقات» لـ NOBODY AI وبعدين دوس تحديث تاني."
            }
            val uri = FileProvider.getUriForFile(ctx, "com.eslam.nobodyai.fileprovider", out)
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            ctx.startActivity(intent)
            "نزّل التحديث ${info.version}، أكّد التثبيت من الشاشة اللي ظهرت."
        } catch (e: Exception) {
            "فشل التحديث: ${e.message}"
        }
    }
}
