package org.anandram.xwordapp

import android.util.Log
import org.akop.ararat.io.AmuseLabsJsonFormatter
import org.jsoup.Jsoup

object HinduSubscription {
    private const val TAG = "HinduSubscription"

    const val DAILY_NAME = "Hindu Daily Cryptic"
    const val DAILY_URL = "https://www.thehindu.com/crosswords/hindu-cryptic"
    const val DAILY_FREQUENCY = "Weekdays"
    const val SUNDAY_NAME = "Hindu Sunday Cryptic"
    const val SUNDAY_URL = "https://www.thehindu.com/crosswords/hindu-cryptic-sunday"
    const val SUNDAY_FREQUENCY = "Weekly"
    const val PUZZLE_FORMAT = "amuse-json"

    private const val USER_AGENT = ("Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36" +
            " (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36")

    /** Overridable for tests. */
    internal var playerPageBaseUrl = "https://cdn3.amuselabs.com/hindu/crossword"

    /**
     * Scrapes that gave up without throwing. [download] bails out by returning
     * 0 in several places, which the sweep can't tell apart from "nothing new
     * today", so each bail-out is recorded as a non-fatal. They are separate
     * classes so Crashlytics keeps them as separate issues instead of folding
     * them into one by stack frame.
     */
    private class DiscoveryFailure(message: String) : Exception(message)
    private class RawcMissing(message: String) : Exception(message)
    private class RawcDecodeFailure(message: String) : Exception(message)
    private class PuzzleParseFailure(message: String) : Exception(message)

    /** Records a silent bail-out as a named non-fatal and returns 0 puzzles. */
    private fun fail(key: String, e: Throwable): Int {
        Log.w(TAG, "$key: ${e.message}")
        FirebaseStats.recordException(e, key)
        return 0
    }

    /** Whether [url] is a Hindu crossword listing page. */
    fun matchesListingUrl(url: String): Boolean =
            url.startsWith("https://www.thehindu.com/crosswords")

    /** Extract the current puzzle id from a listing/index page. */
    fun extractPuzzleId(pageHtml: String, seriesSlug: String): String? =
            Regex(Regex.escape(seriesSlug) + "[/\\\\]+([a-f0-9]{8})")
                    .find(pageHtml)?.groupValues?.get(1)

    fun dailyDefault(): Subscription = Subscription(
            name = DAILY_NAME,
            url = DAILY_URL,
            fetchFrequency = DAILY_FREQUENCY,
            puzzleFormat = PUZZLE_FORMAT)

    fun sundayDefault(): Subscription = Subscription(
            name = SUNDAY_NAME,
            url = SUNDAY_URL,
            fetchFrequency = SUNDAY_FREQUENCY,
            puzzleFormat = PUZZLE_FORMAT)

    private fun fetchPage(url: String): String =
            String(Jsoup.connect(url)
                    .userAgent(USER_AGENT)
                    .ignoreContentType(true)
                    .timeout(30_000)
                    .execute()
                    .bodyAsBytes(), Charsets.UTF_8)

    /**
     * The index page's SSR is inconsistent: it sometimes carries the current
     * puzzle id and sometimes renders a bare shell. Try the series page, then
     * the crosswords index, before giving up for today.
     */
    private fun discoverCurrentPuzzleId(
            subscription: Subscription,
            seriesSlug: String,
            idRegex: Regex,
    ): String? {
        val candidates = listOf(subscription.url,
                "${subscription.url}/",
                "https://www.thehindu.com/crosswords")
        for (url in candidates) {
            try {
                val id = idRegex.find(fetchPage(url))?.groupValues?.get(1)
                Log.i(TAG, "Discovered puzzle id $id from $url")
                if (id != null) return id
            } catch (e: Exception) {
                Log.i(TAG, "Discovery fetch failed for $url", e)
                FirebaseStats.log("hindu_discovery_fetch_failed " +
                        "$url ${e.message.orEmpty().take(80)}")
            }
        }
        return null
    }

    fun download(subscription: Subscription): Int {
        return try {
            val seriesSlug = subscription.url.trimEnd('/').substringAfterLast('/')
            val idRegex = Regex(Regex.escape(seriesSlug) + "[/\\\\]+([a-f0-9]{8})")

            val id = discoverCurrentPuzzleId(subscription, seriesSlug, idRegex)
                    ?: return fail("hindu_discovery", DiscoveryFailure(
                            "no puzzle id discovered on ${subscription.url}"))
            val playerUrl = "$playerPageBaseUrl?id=$id&set=$seriesSlug&embed=1"

            if (PuzzleManager.hasPuzzleByUrl(playerUrl)) {
                Log.i(TAG, "Puzzle already downloaded: $playerUrl")
                return 0
            }

            val playerHtml = fetchPage(playerUrl)

            val rawc = AmuseLabsJsonFormatter.extractRawc(playerHtml)
                    ?: return fail("hindu_rawc_missing", RawcMissing(
                            "player page contained no rawc payload: $playerUrl"))
            val json = AmuseLabsJsonFormatter.decodeRawc(rawc)
                    ?: return fail("hindu_rawc_decode", RawcDecodeFailure(
                            "could not decode rawc (${rawc.length} chars)"))
            Log.i(TAG, "Decoded puzzle json (${json.length} chars)")

            val added = PuzzleManager.addPuzzleIfNew(
                    java.io.ByteArrayInputStream(json.toByteArray(Charsets.UTF_8)),
                    format = PUZZLE_FORMAT,
                    sourceName = subscription.name,
                    downloadUrl = playerUrl)
            if (added == null) {
                return fail("hindu_parse", PuzzleParseFailure(
                        "parse produced no puzzle (${json.length} chars): $playerUrl"))
            }
            Log.i(TAG, "Added puzzle: ${added.title}")
            1
        } catch (e: Exception) {
            Log.e(TAG, "Failed to download from ${subscription.name}", e)
            FirebaseStats.recordException(e, "hindu_download")
            0
        }
    }
}
