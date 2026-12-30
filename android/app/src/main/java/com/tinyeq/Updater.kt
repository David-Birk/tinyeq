package com.tinyeq

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import android.os.SystemClock
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.ResponseBody

@Serializable
data class Manifest(val version: String, val apk: Apk) {
    @Serializable
    data class Apk(val file: String, val sha256: String)
}

/** [latest] ist die neueste veröffentlichte Version, null solange unbekannt. */
data class AppUpdate(val latest: String? = null, val progress: Float? = null, val error: String? = null)

/** Vergleicht `major.minor.patch`; Unlesbares gilt nie als neuer. */
fun isNewer(candidate: String, current: String): Boolean {
    fun parse(v: String): List<Int>? = v.split('.').map { it.toIntOrNull() ?: return null }
    val a = parse(candidate) ?: return false
    val b = parse(current) ?: return false
    for (i in 0 until maxOf(a.size, b.size)) {
        val diff = a.getOrElse(i) { 0 } - b.getOrElse(i) { 0 }
        if (diff != 0) return diff > 0
    }
    return false
}

/**
 * Holt neue App-Versionen vom Update-Server. Dass die APK echt ist, stellt Android sicher:
 * Es ersetzt die App nur durch eine mit demselben Schlüssel signierte.
 */
class Updater(private val context: Context) {
    private val http = OkHttpClient.Builder().readTimeout(30, TimeUnit.SECONDS).build()
    private var manifest: Manifest? = null
    private var checkedAt: Long? = null

    val state: StateFlow<AppUpdate> = status.asStateFlow()

    suspend fun check() {
        val now = SystemClock.elapsedRealtime()
        if (checkedAt.let { it != null && now - it < CHECK_INTERVAL_MS }) return
        // Ohne Internet still bleiben und beim nächsten Öffnen erneut versuchen.
        val found = runCatching {
            withContext(Dispatchers.IO) {
                get("manifest.json") { protocolJson.decodeFromString(Manifest.serializer(), it.string()) }
            }
        }.getOrNull() ?: return
        checkedAt = now
        manifest = found
        status.update { it.copy(latest = found.version) }
    }

    suspend fun install() {
        val apk = manifest?.apk ?: return
        if (status.value.progress != null) return
        status.update { it.copy(progress = 0f, error = null) }
        try {
            withContext(Dispatchers.IO) { download(apk) }
        } catch (e: IOException) {
            status.update { it.copy(progress = null, error = e.message ?: "Download fehlgeschlagen") }
        }
    }

    private fun download(apk: Manifest.Apk) {
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        params.setAppPackageName(context.packageName)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        val id = installer.createSession(params)
        try {
            installer.openSession(id).use { session ->
                val digest = MessageDigest.getInstance("SHA-256")
                get(apk.file) { body ->
                    val total = body.contentLength()
                    session.openWrite("tinyeq", 0, total).use { out ->
                        val input = body.byteStream()
                        val buffer = ByteArray(64 * 1024)
                        var done = 0L
                        while (true) {
                            val n = input.read(buffer)
                            if (n < 0) break
                            out.write(buffer, 0, n)
                            digest.update(buffer, 0, n)
                            done += n
                            if (total > 0) status.update { it.copy(progress = done.toFloat() / total) }
                        }
                        session.fsync(out)
                    }
                }
                val sum = digest.digest().joinToString("") { "%02x".format(it) }
                if (sum != apk.sha256) throw IOException("Prüfsumme der App stimmt nicht")
                // Veränderlich, weil das System das Ergebnis in den Intent schreibt.
                val mutable = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
                val result = PendingIntent.getBroadcast(
                    context,
                    id,
                    Intent(context, InstallReceiver::class.java),
                    PendingIntent.FLAG_UPDATE_CURRENT or mutable,
                )
                session.commit(result.intentSender)
            }
        } catch (e: IOException) {
            installer.abandonSession(id)
            throw e
        }
    }

    private fun <T> get(file: String, read: (ResponseBody) -> T): T =
        http.newCall(Request.Builder().url("${BuildConfig.UPDATE_URL}/$file").build()).execute().use { response ->
            if (!response.isSuccessful) throw IOException("Update-Server antwortet mit ${response.code}")
            read(response.body ?: throw IOException("Leere Antwort vom Update-Server"))
        }

    companion object {
        private const val CHECK_INTERVAL_MS = 60 * 60 * 1000L

        /** Gemeinsam mit [InstallReceiver], den das System selbst erzeugt. */
        internal val status = MutableStateFlow(AppUpdate())
    }
}

/** Ergebnis der Installation: Rückfrage des Systems anzeigen oder Fehler melden. */
class InstallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT) ?: return
                context.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            PackageInstaller.STATUS_SUCCESS -> Updater.status.update { it.copy(progress = null) }
            PackageInstaller.STATUS_FAILURE_ABORTED -> Updater.status.update { it.copy(progress = null) }
            else -> {
                val message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
                Updater.status.update { it.copy(progress = null, error = message ?: "Installation fehlgeschlagen") }
            }
        }
    }
}
