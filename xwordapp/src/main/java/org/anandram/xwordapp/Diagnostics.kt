package org.anandram.xwordapp

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.util.Log
import androidx.core.content.FileProvider
import org.akop.ararat.core.Crossword
import java.io.File
import java.io.InputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Builds a user-initiated diagnostic bundle (own-process logcat, device
 * info, redacted puzzle inventory) for emailing to the developer.
 *
 * A normal app can only read logcat lines from its own UID (since
 * Android 4.1), which is exactly the `Log.*` output this app writes —
 * including parse failures that never reach Firebase. Nothing here reads
 * credentials, download URLs, or CWF game ids/urls.
 */
object Diagnostics {

    private const val TAG = "Diagnostics"
    private const val LOGCAT_TIMEOUT_MS = 15_000L
    private const val MAX_LOGCAT_BYTES = 1_048_576L

    private val GAME_PATH = Regex("""/(?:beta/)?game/[A-Za-z0-9_-]{8,}""")
    private val GID_LABEL = Regex("""(gid=)[A-Za-z0-9_-]{9,}""")
    private val UUID_TOKEN = Regex("""\b[0-9a-fA-F]{8}-[0-9a-fA-F-]{27,}\b""")
    private val LONG_HEX = Regex("""\b[0-9a-fA-F]{32,}\b""")

    /** One puzzle entry, reduced to the fields needed to spot bad data. */
    internal data class PuzzleDiag(
            val idPrefix: String,
            val title: String,
            val source: String,
            val format: String,
            val fileExists: Boolean,
            val fileSize: Long,
            val parseOk: Boolean,
            val hasComment: Boolean,
            val commentLength: Int,
            val noSolution: Boolean)

    /** Creates `cacheDir/diagnostics/diagnostics-<stamp>.zip`. Call off the UI thread. */
    fun createBundle(context: Context): File {
        PuzzleManager.init(context)
        val dir = File(context.cacheDir, "diagnostics").apply { mkdirs() }
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        val zipFile = File(dir, "diagnostics-$stamp.zip")
        val rawLog = File(dir, "logcat-raw.txt")

        try {
            // Inventory first: the parse attempts emit the fresh
            // "Failed to parse ..." Log.e lines that the dump then captures.
            val inventory = formatPuzzleInventory(collectPuzzleDiagnostics())
            val captured = captureLogcat(rawLog)

            ZipOutputStream(zipFile.outputStream().buffered()).use { zip ->
                if (captured) {
                    writeRedactedTail(rawLog, zip)
                } else {
                    zip.putNextEntry(ZipEntry("logcat.txt"))
                    zip.write("logcat capture failed or empty\n".toByteArray(Charsets.UTF_8))
                    zip.closeEntry()
                }
                zip.putEntryText("device.txt", formatDeviceInfo(
                        Build.MANUFACTURER, Build.MODEL,
                        Build.VERSION.RELEASE, Build.VERSION.SDK_INT,
                        BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE))
                zip.putEntryText("puzzles.txt", inventory)
            }
        } finally {
            rawLog.delete()
            File(dir, "logcat-redacted.txt").delete()
        }
        return zipFile
    }

    /**
     * Email intent carrying [zip] as an attachment. Must be ACTION_SEND
     * (message/rfc822): ACTION_SENDTO intents do not reliably deliver
     * EXTRA_STREAM attachments — Gmail and other clients silently drop
     * them. A SENDTO/mailto selector restricts the chooser to mail apps.
     * ClipData must carry the same uri: createChooser copies ClipData (not
     * EXTRA_STREAM) to the chooser intent, and the uri permission grant
     * for the receiving app is derived from it — without it the mail app
     * cannot read the attachment and silently drops it.
     */
    fun buildEmailIntent(context: Context, zip: File): Intent {
        val uri = FileProvider.getUriForFile(context,
                "${context.packageName}.fileprovider", zip)
        return Intent(Intent.ACTION_SEND).apply {
            type = "message/rfc822"
            clipData = ClipData.newRawUri("", uri)
            putExtra(Intent.EXTRA_SUBJECT,
                    context.getString(R.string.diagnostics_subject, Build.MODEL))
            putExtra(Intent.EXTRA_TEXT, context.getString(R.string.diagnostics_body))
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            selector = Intent(Intent.ACTION_SENDTO).apply {
                data = Uri.parse("mailto:")
            }
        }
    }

    /** Dumps this process's logcat (`-d`: dump and exit) to [output]. */
    internal fun captureLogcat(output: File): Boolean {
        val process = try {
            ProcessBuilder("logcat", "-d", "-v", "threadtime")
                    .redirectErrorStream(true)
                    .start()
        } catch (e: Exception) {
            Log.w(TAG, "logcat start failed", e)
            return false
        }

        val copier = Thread {
            try {
                process.inputStream.use { input ->
                    output.outputStream().use { input.copyTo(it) }
                }
            } catch (e: Exception) {
                Log.w(TAG, "logcat copy failed", e)
            }
        }
        copier.start()
        try {
            copier.join(LOGCAT_TIMEOUT_MS)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            process.destroy()
            return false
        }
        if (copier.isAlive) {
            process.destroy()
            return false
        }
        return try {
            process.exitValue() == 0 && output.exists() && output.length() > 0
        } catch (e: IllegalThreadStateException) {
            process.destroy()
            false
        }
    }

    internal fun collectPuzzleDiagnostics(): List<PuzzleDiag> =
            PuzzleManager.getPuzzles().map { entry ->
                val file = PuzzleManager.puzzleFile(entry.id, entry.format)
                val parsed = PuzzleManager.parse(file, entry.format)
                PuzzleDiag(
                        idPrefix = entry.id.take(8),
                        title = entry.title,
                        source = entry.source.orEmpty(),
                        format = entry.format,
                        fileExists = file.exists(),
                        fileSize = if (file.exists()) file.length() else 0L,
                        parseOk = parsed != null,
                        hasComment = !parsed?.comment.isNullOrBlank(),
                        commentLength = parsed?.comment?.length ?: 0,
                        noSolution = parsed != null &&
                                (parsed.flags and Crossword.FLAG_NO_SOLUTION) != 0)
            }

    internal fun formatDeviceInfo(manufacturer: String?, model: String?,
                                  androidRelease: String?, sdkInt: Int,
                                  versionName: String, versionCode: Int): String =
            """
            Lexi-Kattam diagnostics
            app_version: $versionName ($versionCode)
            device: ${manufacturer.orEmpty()} ${model.orEmpty()}
            android: ${androidRelease.orEmpty()} (SDK $sdkInt)
            """.trimIndent() + "\n"

    internal fun formatPuzzleInventory(diags: List<PuzzleDiag>): String {
        val out = StringBuilder("puzzles: ${diags.size}\n")
        for (d in diags) {
            out.append("id=${d.idPrefix} format=${d.format} parse_ok=${d.parseOk} " +
                    "file_exists=${d.fileExists} file_size=${d.fileSize} " +
                    "has_comment=${d.hasComment} comment_len=${d.commentLength} " +
                    "no_solution=${d.noSolution} source=${d.source} " +
                    "title=${d.title.replace('\n', ' ')}\n")
        }
        return out.toString()
    }

    /** Redacts game ids and long id-like tokens; keeps an 8-char id prefix. */
    internal fun redactLogLine(line: String): String =
            LONG_HEX.replace(
                    UUID_TOKEN.replace(
                            GID_LABEL.replace(
                                    GAME_PATH.replace(line, "/game/<redacted>"),
                                    "$1<redacted>"),
                            { it.value.take(8) }),
                    "<redacted>")

    private fun writeRedactedTail(raw: File, zip: ZipOutputStream) {
        val redacted = File(raw.parentFile, "logcat-redacted.txt")
        raw.bufferedReader().useLines { lines ->
            redacted.bufferedWriter().use { writer ->
                lines.forEach { writer.write(redactLogLine(it)); writer.newLine() }
            }
        }

        val start = maxOf(0L, redacted.length() - MAX_LOGCAT_BYTES)
        redacted.inputStream().use { input: InputStream ->
            if (start > 0) {
                skipFully(input, start)
                // Drop the partial first line left by the byte cut.
                var b = input.read()
                while (b != -1 && b != '\n'.code) b = input.read()
            }
            zip.putNextEntry(ZipEntry("logcat.txt"))
            input.copyTo(zip)
            zip.closeEntry()
        }
    }

    private fun skipFully(input: InputStream, count: Long) {
        var remaining = count
        while (remaining > 0) {
            val skipped = input.skip(remaining)
            if (skipped > 0) {
                remaining -= skipped
            } else {
                check(input.read() != -1) { "unexpected EOF while skipping logcat" }
                remaining--
            }
        }
    }

    private fun ZipOutputStream.putEntryText(name: String, text: String) {
        putNextEntry(ZipEntry(name))
        write(text.toByteArray(Charsets.UTF_8))
        closeEntry()
    }
}
