package com.joassam.hud2

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import android.os.PowerManager
import org.json.JSONArray
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * 새 버전을 GitHub에서 받아 두었다가 운전이 끝난 뒤에 설치함. 운전 중에는 절대 설치하지 않음.
 * 설치 파일은 공개 저장소(JoaHUD)의 배포(v숫자)에서 받음. 코드는 비공개 저장소에 있음.
 * 서명이 다른 파일은 안드로이드가 설치를 거절함.
 */
object Update {
    class Found(val code: Int, val url: String, val size: Long)

    const val LATEST = "가장 새 버전입니다"
    @Volatile var status = ""; private set
    @Volatile private var busy = false
    /** 설치 승인이 필요할 때 안드로이드가 준 승인 창 */
    @Volatile var ask: Intent? = null

    fun newest(json: String, mine: Int): Found? {
        val a = JSONArray(json)
        return (0 until a.length()).map { a.getJSONObject(it) }.filter { !it.optBoolean("draft") }.mapNotNull { r ->
            val code = Regex("^v(\\d+)$").find(r.optString("tag_name"))?.groupValues?.get(1)?.toIntOrNull()
            val s = r.optJSONArray("assets")
            val f = (0 until (s?.length() ?: 0)).map { s!!.getJSONObject(it) }.firstOrNull { it.optString("name").endsWith(".apk") }
            if (code == null || f == null) null else Found(code, f.getString("url"), f.getLong("size"))
        }.filter { it.code > mine }.maxByOrNull { it.code }
    }

    private fun file(c: Context) = File(c.filesDir, "update.apk")

    /** 받아 둔 파일이 이 앱의 더 새 버전이면 그 번호, 아니면 0 */
    @Suppress("DEPRECATION")
    fun waiting(c: Context): Int {
        val f = file(c); if (!f.exists()) return 0
        val p = c.packageManager.getPackageArchiveInfo(f.path, 0)
        if (p != null && p.packageName == c.packageName && p.versionCode > BuildConfig.VERSION_CODE) return p.versionCode
        f.delete(); return 0
    }

    /** 새 버전이 있으면 받아 둠. 인터넷이 안 되면 false */
    private fun fetch(c: Context): Boolean {
        val h = open(BuildConfig.UPDATE_API, "application/vnd.github+json")
        val json = try {
            if (h.responseCode != 200) error("서버 응답 ${h.responseCode}")
            h.inputStream.bufferedReader().readText()
        } finally { h.disconnect() }
        val n = newest(json, BuildConfig.VERSION_CODE)
        if (n == null) { status = LATEST; return true }
        if (waiting(c) >= n.code) { status = "새 버전 ${n.code}을 받아 두었습니다"; return true }
        val part = File(c.filesDir, "update-${n.code}.part")
        c.filesDir.listFiles()?.filter { it.name.startsWith("update-") && it != part }?.forEach { it.delete() }
        if (part.length() > n.size) part.delete()
        if (part.length() < n.size) {
            val d = open(n.url, "application/octet-stream", part.length())
            try {
                val code = d.responseCode
                if (code != 200 && code != 206) error("서버 응답 $code")
                var got = if (code == 206) part.length() else 0L
                d.inputStream.use { i -> FileOutputStream(part, code == 206).use { o ->
                    val b = ByteArray(1 shl 16)
                    while (true) {
                        val k = i.read(b); if (k < 0) break
                        o.write(b, 0, k); got += k
                        status = "새 버전 ${n.code} 받는 중 ${got * 100 / n.size}%"
                    }
                } }
            } finally { d.disconnect() }
        }
        if (part.length() != n.size) error("파일을 끝까지 받지 못함")
        file(c).delete(); part.renameTo(file(c))
        if (waiting(c) != n.code) error("받은 파일이 올바르지 않음")
        status = "새 버전 ${n.code}을 받아 두었습니다"
        Log2.add(status)
        return true
    }

    private fun open(url: String, accept: String, from: Long = 0): HttpURLConnection =
        (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15000; readTimeout = 30000
            setRequestProperty("Accept", accept)
            if (from > 0) setRequestProperty("Range", "bytes=$from-")
        }

    /** 확인하고 받기만 함. 설치는 하지 않음 */
    fun check(ctx: Context, done: (Boolean) -> Unit = {}) {
        val c = ctx.applicationContext
        synchronized(this) { if (busy) return; busy = true }
        status = "새 버전 확인 중"
        Thread {
            val ok = try { fetch(c) } catch (e: Exception) {
                status = "업데이트 확인 실패: ${e.message ?: e.javaClass.simpleName}"; Log2.add(status); false
            } finally { busy = false }
            done(ok)
        }.start()
    }

    /** 받아 둔 새 버전을 설치함. 운전 중이면 하지 않음 */
    fun install(ctx: Context, afterDrive: Boolean) {
        val c = ctx.applicationContext
        synchronized(this) { if (busy) return; busy = true }
        val awake = c.getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "hud2:update")
        awake.acquire(120_000)
        Thread {
            try {
                val code = waiting(c)
                if (code == 0 || DriveService.driving) return@Thread
                status = "새 버전 $code 설치 중"; Log2.add(status)
                val pi = c.packageManager.packageInstaller
                pi.mySessions.forEach { runCatching { pi.abandonSession(it.sessionId) } }
                val p = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
                p.setAppPackageName(c.packageName)
                if (Build.VERSION.SDK_INT >= 31) p.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
                val f = file(c)
                pi.openSession(pi.createSession(p)).use { s ->
                    s.openWrite("app", 0, f.length()).use { o -> f.inputStream().use { it.copyTo(o, 1 shl 16) }; s.fsync(o) }
                    if (DriveService.driving) { s.abandon(); status = "운전이 시작되어 설치를 미룸"; Log2.add(status); return@Thread }
                    Prefs(c).updating = afterDrive
                    val i = Intent(c, UpdateReceiver::class.java).setAction(RESULT)
                    s.commit(PendingIntent.getBroadcast(c, 2, i, PendingIntent.FLAG_UPDATE_CURRENT or if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0).intentSender)
                }
            } catch (e: Exception) { status = "설치 실패: ${e.message ?: e.javaClass.simpleName}"; Log2.add(status) }
            finally { busy = false; if (awake.isHeld) awake.release() }
        }.start()
    }

    const val RESULT = "com.joassam.hud2.UPDATE_RESULT"

    @Suppress("DEPRECATION")
    fun result(c: Context, i: Intent) {
        when (val s = i.getIntExtra(PackageInstaller.EXTRA_STATUS, -1)) {
            PackageInstaller.STATUS_SUCCESS -> {}
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                ask = i.getParcelableExtra(Intent.EXTRA_INTENT)
                Prefs(c).updating = false
                status = "설치 승인이 필요합니다. '지금 업데이트'를 눌러 주세요"
            }
            else -> { Prefs(c).updating = false; status = "설치 실패 ($s): ${i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)}" }
        }
        if (status.isNotEmpty()) Log2.add(status)
    }
}

class UpdateReceiver : BroadcastReceiver() {
    /** 예전 조아 HUD가 켜 둔 방해 금지가 남아 있으면 원래대로 돌려놓음 */
    private fun restoreAlerts(c: Context) {
        val old = c.getSharedPreferences("hud", Context.MODE_PRIVATE)
        if (!old.getBoolean("dnd_by_us", false)) return
        val n = c.getSystemService(android.app.NotificationManager::class.java)
        if (!n.isNotificationPolicyAccessGranted) return
        runCatching { n.setInterruptionFilter(android.app.NotificationManager.INTERRUPTION_FILTER_ALL) }
        old.edit().putBoolean("dnd_by_us", false).apply()
    }

    override fun onReceive(c: Context, i: Intent) {
        if (i.action == Update.RESULT) { Update.result(c, i); return }
        if (i.action == Intent.ACTION_BOOT_COMPLETED) { if (Prefs(c).ignition) DriveService.send(c, DriveService.BOOT); return }
        if (i.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        restoreAlerts(c)
        // 새 버전으로 바뀐 직후: 받아 둔 파일을 지우고 시동 기다리기를 다시 시작
        Update.waiting(c)
        val p = Prefs(c); val auto = p.updating; p.updating = false
        if (!p.ignition) return
        DriveService.send(c, null)
        // 설치하는 몇 초 사이에 시동을 걸었으면 신호를 놓쳤으므로 여기서 화면을 띄움
        if (auto && DriveService.plugged(c) && android.provider.Settings.canDrawOverlays(c)) HudActivity.open(c)
    }
}
