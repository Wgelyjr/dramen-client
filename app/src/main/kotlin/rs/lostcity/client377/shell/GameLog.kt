package rs.lostcity.client377.shell

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.os.Process
import android.provider.MediaStore
import android.util.Log
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Client-side log ring with export (v0.31.0).
 *
 * Everything meaningful that happens off the adb wire (login steps, world
 * builds, stalls, render errors) is mirrored into a bounded in-memory ring;
 * [export] writes it — plus the process's own logcat tail, pulled with
 * `logcat --pid` which needs no permission — into a text file under the
 * public Downloads directory (MediaStore on Q+, direct file below). The
 * debug build's `LC377DBG` probes stay visible too, so a field report can be
 * read from the phone without a cable.
 */
object GameLog {

    private const val TAG = "LC377"
    private const val MAX_LINES = 8000

    private val stamp = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US)
    private val ring = ArrayDeque<String>()
    private val startedAt = System.currentTimeMillis()

    @Synchronized
    private fun add(level: Char, tag: String, msg: String) {
        if (ring.size >= MAX_LINES) ring.removeFirst()
        ring.addLast("${stamp.format(Date())} $level/$tag ${msg.replace('\n', ' ')}")
    }

    fun d(tag: String = TAG, msg: String) {
        Log.d(tag, msg); add('D', tag, msg)
    }

    fun i(tag: String = TAG, msg: String) {
        Log.i(tag, msg); add('I', tag, msg)
    }

    fun w(tag: String = TAG, msg: String, t: Throwable? = null) {
        if (t == null) Log.w(tag, msg) else Log.w(tag, msg, t)
        add('W', tag, if (t == null) msg else "$msg :: ${t.javaClass.simpleName}: ${t.message}")
    }

    fun e(tag: String = TAG, msg: String, t: Throwable? = null) {
        Log.e(tag, msg, t)
        add('E', tag, if (t == null) msg else "$msg :: ${t.javaClass.simpleName}: ${t.message}")
    }

    /** Snapshot of the ring (oldest first). */
    @Synchronized
    fun snapshot(): List<String> = ring.toList()

    /**
     * Write the ring + own logcat tail to Downloads. Returns a human result
     * (path or failure) meant for a toast — never throws.
     */
    fun export(context: Context): String {
        val name = "lostcity377-logs-${SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())}.txt"
        val body = buildString {
            appendLine("lostcity377 shell log export")
            appendLine("app v${appVersion(context)}  android ${Build.VERSION.RELEASE} (sdk ${Build.VERSION.SDK_INT})  ${Build.MODEL}")
            appendLine("session started ${stamp.format(Date(startedAt))}  ring lines ${ring.size}")
            appendLine("-------------------------------- in-game ring --------------------------------")
            snapshot().forEach { appendLine(it) }
            appendLine("-------------------------------- logcat (this process) --------------------------------")
            appendLine(logcatTail())
        }
        return runCatching {
            if (Build.VERSION.SDK_INT >= 29) {
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, name)
                    put(MediaStore.Downloads.MIME_TYPE, "text/plain")
                    put(
                        MediaStore.Downloads.RELATIVE_PATH,
                        "${Environment.DIRECTORY_DOWNLOADS}/lostcity377",
                    )
                }
                val uri = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    ?: error("MediaStore refused the download")
                context.contentResolver.openOutputStream(uri)?.use { it.write(body.toByteArray()) }
                    ?: error("cannot open output stream")
                "Downloads/lostcity377/$name"
            } else {
                @Suppress("DEPRECATION")
                val dir = File(
                    Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                    "lostcity377",
                )
                dir.mkdirs()
                val f = File(dir, name)
                f.writeText(body)
                f.absolutePath
            }
        }.getOrElse { err ->
            // Downloads denied — the app-private dir always works and adb can read it.
            val fallback = runCatching {
                val dir = File(context.getExternalFilesDir(null) ?: context.filesDir, "logs")
                dir.mkdirs()
                val f = File(dir, name)
                f.writeText(body)
                "app files ${f.absolutePath} (Downloads unavailable: ${err.message})"
            }
            fallback.getOrElse { "export failed: ${err.message}; fallback failed: ${it.message}" }
        }
    }

    private fun appVersion(context: Context): String = runCatching {
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        "${info.versionName} (${info.longVersionCode})"
    }.getOrDefault("?")

    /** Our own process's logcat (allowed without permission on all versions). */
    private fun logcatTail(): String = runCatching {
        val p = Runtime.getRuntime().exec(arrayOf("logcat", "-d", "--pid", Process.myPid().toString()))
        p.inputStream.bufferedReader().use { it.readText() }
    }.getOrElse { "(logcat unavailable: ${it.message})" }
}
