package org.anandram.xwordapp

import android.content.Intent
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.zip.ZipFile

/** Diagnostic bundle contents must identify bad puzzle data without leaking ids. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class DiagnosticsTest {

    @Test
    fun redactsGamePaths() {
        assertEquals("open /game/<redacted> now",
                Diagnostics.redactLogLine("open /beta/game/abc123XYZ9_-xy now"))
        assertEquals("open /game/<redacted> now",
                Diagnostics.redactLogLine("open /game/abc123XYZ9_-xy now"))
    }

    @Test
    fun redactsGidLabels() {
        assertEquals("cwf gid=<redacted> done",
                Diagnostics.redactLogLine("cwf gid=0123456789abcdef done"))
    }

    @Test
    fun truncatesUuidsToEightChars() {
        val redacted = Diagnostics.redactLogLine(
                "Failed to load state for 123e4567-e89b-12d3-a456-426614174000")
        assertEquals("Failed to load state for 123e4567", redacted)
    }

    @Test
    fun redactsLongHexTokens() {
        assertEquals("token <redacted> end",
                Diagnostics.redactLogLine("token 0123456789abcdef0123456789abcdef end"))
    }

    @Test
    fun leavesOrdinaryLinesUnchanged() {
        val line = "Failed to parse abcdef12.xd: Magic string mismatch"
        assertEquals(line, Diagnostics.redactLogLine(line))
    }

    @Test
    fun deviceInfoIncludesVersionAndDevice() {
        val info = Diagnostics.formatDeviceInfo(
                "samsung", "SM-X810", "15", 35, "1.0", 13)
        assertTrue(info.contains("app_version: 1.0 (13)"))
        assertTrue(info.contains("device: samsung SM-X810"))
        assertTrue(info.contains("android: 15 (SDK 35)"))
    }

    @Test
    fun inventoryShowsParseAndCommentState() {
        val text = Diagnostics.formatPuzzleInventory(listOf(
                Diagnostics.PuzzleDiag(
                        idPrefix = "abcdef12", title = "Some Puzzle",
                        source = "New Yorker", format = "xd",
                        fileExists = true, fileSize = 4321L,
                        parseOk = false, hasComment = false,
                        commentLength = 0, noSolution = false),
                Diagnostics.PuzzleDiag(
                        idPrefix = "12345678", title = "Private Eye 999",
                        source = "Private Eye Cryptics", format = "puz",
                        fileExists = true, fileSize = 999L,
                        parseOk = true, hasComment = true,
                        commentLength = 42, noSolution = true)))

        assertTrue(text.startsWith("puzzles: 2"))
        assertTrue(text.contains("id=abcdef12 format=xd parse_ok=false"))
        assertTrue(text.contains("id=12345678 format=puz parse_ok=true " +
                "file_exists=true file_size=999 has_comment=true " +
                "comment_len=42 no_solution=true"))
        assertFalse(text.contains("12345678-"))
    }

    @Test
    fun createBundleProducesZipWithExpectedEntries() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        PuzzleManager.initForTests(context)

        val zip = Diagnostics.createBundle(context)

        assertTrue(zip.exists())
        ZipFile(zip).use { zf ->
            val names = zf.entries().toList().map { it.name }.toSet()
            assertEquals(setOf("logcat.txt", "device.txt", "puzzles.txt"), names)
            val puzzles = zf.getInputStream(zf.getEntry("puzzles.txt"))
                    .bufferedReader().readText()
            assertTrue(puzzles.contains("parse_ok=true"))
            val device = zf.getInputStream(zf.getEntry("device.txt"))
                    .bufferedReader().readText()
            assertTrue(device.contains("app_version: ${BuildConfig.VERSION_NAME} " +
                    "(${BuildConfig.VERSION_CODE})"))
        }
    }

    /**
     * Regression guard: mail clients silently drop EXTRA_STREAM on
     * ACTION_SENDTO intents, so the attachment must go out on ACTION_SEND
     * (message/rfc822) with a SENDTO selector restricting targets to mail.
     */
    @Test
    fun buildEmailIntentAttachesBundleForMailApps() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val dir = java.io.File(context.cacheDir, "diagnostics").apply { mkdirs() }
        val zip = java.io.File(dir, "diagnostics-test.zip").apply {
            writeBytes(byteArrayOf(0x50, 0x4B, 0x03, 0x04))
        }

        val intent = Diagnostics.buildEmailIntent(context, zip)

        assertEquals(Intent.ACTION_SEND, intent.action)
        assertEquals("message/rfc822", intent.type)
        assertEquals(Intent.ACTION_SENDTO, intent.selector?.action)
        assertEquals("mailto", intent.selector?.data?.scheme)
        assertTrue((intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0)
        val uri = intent.extras?.get(Intent.EXTRA_STREAM) as Uri
        // createChooser propagates ClipData, not EXTRA_STREAM, and the
        // receiver's uri grant is derived from ClipData — it must match.
        assertEquals(uri, intent.clipData?.getItemAt(0)?.uri)
        assertEquals("${context.packageName}.fileprovider", uri.authority)
        assertTrue(uri.toString().contains("diagnostics"))
        assertTrue(intent.getStringExtra(Intent.EXTRA_SUBJECT).orEmpty()
                .contains("diagnostics"))
    }
}
