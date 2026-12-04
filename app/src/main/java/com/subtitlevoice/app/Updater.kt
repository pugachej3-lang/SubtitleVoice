package com.subtitlevoice.app

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.time.Instant

/** Обновление одной кнопкой: проверяет новую версию в Releases, скачивает APK и запускает установку. */
object Updater {
    private const val API = "https://api.github.com/repos/pugachej3-lang/SubtitleVoice/releases/tags/latest"

    /** Вызывать из фонового потока. status(текст) вызывается из этого же потока. */
    fun run(ctx: Context, status: (String) -> Unit) {
        try {
            status(ctx.getString(R.string.upd_checking))
            val c = URL(API).openConnection() as HttpURLConnection
            c.connectTimeout = 15000; c.readTimeout = 20000
            c.setRequestProperty("User-Agent", "SubtitleVoice-updater")
            c.setRequestProperty("Accept", "application/vnd.github+json")
            val json = JSONObject(c.inputStream.bufferedReader().use { it.readText() })
            val assets = json.getJSONArray("assets")
            var url = ""; var stamp = 0L
            for (i in 0 until assets.length()) {
                val a = assets.getJSONObject(i)
                if (a.getString("name") == "SubtitleVoice.apk") {
                    url = a.getString("browser_download_url")
                    stamp = Instant.parse(a.getString("updated_at")).toEpochMilli()
                }
            }
            if (url.isEmpty()) { status(ctx.getString(R.string.upd_failed)); return }
            val installed = ctx.packageManager.getPackageInfo(ctx.packageName, 0).lastUpdateTime
            if (stamp <= installed) { status(ctx.getString(R.string.upd_uptodate)); return }

            if (!ctx.packageManager.canRequestPackageInstalls()) {
                status(ctx.getString(R.string.upd_allow))
                ctx.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + ctx.packageName)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                return
            }
            val dir = File(ctx.cacheDir, "updates"); dir.mkdirs()
            val f = File(dir, "SubtitleVoice.apk")
            val d = URL(url).openConnection() as HttpURLConnection
            d.connectTimeout = 20000; d.readTimeout = 60000; d.instanceFollowRedirects = true
            val total = d.contentLength.toLong()
            var done = 0L; var lastPct = -1
            d.inputStream.use { i ->
                f.outputStream().use { o ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = i.read(buf); if (n < 0) break
                        o.write(buf, 0, n); done += n
                        if (total > 0) {
                            val p = (done * 100 / total).toInt()
                            if (p != lastPct) { lastPct = p; status(ctx.getString(R.string.upd_downloading, p)) }
                        }
                    }
                }
            }
            status(ctx.getString(R.string.upd_installing))
            val uri = FileProvider.getUriForFile(ctx, ctx.packageName + ".files", f)
            ctx.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: Exception) {
            status(ctx.getString(R.string.upd_failed))
        }
    }
}
