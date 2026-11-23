package org.anandram.xwordapp

import android.util.Log
import org.jsoup.Jsoup
import java.io.ByteArrayInputStream

/**
 * The subscription download sweep, shared by the manual download screen
 * ([SubscriptionsActivity]) and the startup auto-download
 * ([PuzzleListActivity]). Request dispatch, kill switches, traces, and
 * analytics events are identical on both paths; only the triggering,
 * gating, and result reporting differ.
 */
object SubscriptionSweep {
    private const val TAG = "Subscriptions"

    fun sourceToken(subscription: Subscription): String? = when {
        subscription.name.equals(MyCrosswordSubscription.NAME, ignoreCase = true) -> "mycrossword"
        subscription.name.equals(NytSubscription.NAME, ignoreCase = true) -> "nyt"
        subscription.puzzleFormat.equals("XD", ignoreCase = true) -> "newyorker"
        subscription.puzzleFormat.equals("guardian-json", ignoreCase = true) -> "guardian"
        subscription.puzzleFormat.equals("wsj-json", ignoreCase = true) -> "everyman"
        subscription.puzzleFormat.equals("jsoup-html", ignoreCase = true) -> "irishnews"
        subscription.puzzleFormat.equals("pml-json", ignoreCase = true) -> "metro"
        subscription.puzzleFormat.equals("amuse-json", ignoreCase = true) -> "hindu"
        subscription.puzzleFormat.equals("cwf", ignoreCase = true) -> "crosswithfriends"
        subscription.puzzleFormat.equals("jpz", ignoreCase = true) -> "independent"
        else -> null
    }

    fun downloadFromSubscription(subscription: Subscription): Int {
        val trace = FirebaseStats.startTrace(FirebaseStats.TRACE_SUBSCRIPTION_DOWNLOAD)
        return try {
            val added = runDownload(subscription)
            FirebaseStats.logEvent(FirebaseStats.EVENT_SUBSCRIPTION_DOWNLOAD, mapOf(
                    "source" to (sourceToken(subscription) ?: subscription.name),
                    "format" to subscription.puzzleFormat,
                    "added" to added))
            if (added == 0) logEmptyResult(subscription)
            added
        } finally {
            FirebaseStats.stopTrace(trace)
        }
    }

    /**
     * Records a sweep that added nothing. No scraper throws — every source
     * catches its own exceptions and returns 0 — so `scraper_failure` can't
     * fire for them and this is the only health signal a sweep produces.
     * Rate-limited to once per source per day so a permanently dead source
     * can't flood the event stream, and skipped for sources the kill switch
     * turned off (a deliberate no-op isn't a failure).
     */
    private fun logEmptyResult(subscription: Subscription) {
        val sourceKey = sourceToken(subscription) ?: "generic"
        if (FirebaseStats.isSourceDisabled(sourceKey)) return
        FirebaseStats.log("download_empty source=$sourceKey")
        FirebaseStats.logEventRateLimited("subscription_empty_$sourceKey",
                FirebaseStats.EVENT_SUBSCRIPTION_EMPTY, mapOf(
                        "source" to sourceKey,
                        "format" to subscription.puzzleFormat))
    }

    fun runDownload(subscription: Subscription): Int {
        val token = sourceToken(subscription)
        if (token != null && FirebaseStats.isSourceDisabled(token)) {
            FirebaseStats.log("download_skipped_disabled source=${subscription.name}")
            return 0
        }
        return try {
            FirebaseStats.log("download_start source=${subscription.name} " +
                    "format=${subscription.puzzleFormat}")
            if (subscription.name.equals(MyCrosswordSubscription.NAME, ignoreCase = true)) {
                return MyCrosswordSubscription.download(subscription)
            }
            if (subscription.name.equals(NytSubscription.NAME, ignoreCase = true)) {
                return NytSubscription.download(subscription)
            }
            if (subscription.puzzleFormat.equals("XD", ignoreCase = true)) {
                return NewYorkerSubscription.download(subscription)
            }
            if (subscription.puzzleFormat.equals("guardian-json", ignoreCase = true)) {
                return GuardianSubscription.download(subscription)
            }
            if (subscription.puzzleFormat.equals("wsj-json", ignoreCase = true)) {
                return EverymanSubscription.download(subscription)
            }
            if (subscription.puzzleFormat.equals("jsoup-html", ignoreCase = true)) {
                return IrishNewsSubscription.download(subscription)
            }
            if (subscription.puzzleFormat.equals("pml-json", ignoreCase = true)) {
                return MetroSubscription.download(subscription)
            }
            if (subscription.puzzleFormat.equals("amuse-json", ignoreCase = true)) {
                return HinduSubscription.download(subscription)
            }
            if (subscription.puzzleFormat.equals("cwf", ignoreCase = true)) {
                return CrossWithFriendsSubscription.download(subscription)
            }
            if (subscription.puzzleFormat.equals("jpz", ignoreCase = true)) {
                return IndependentSubscription.download(subscription)
            }

            val document = Jsoup.connect(subscription.url).get()
            var count = 0
            for (link in document.select("a[href]")) {
                val absUrl = link.absUrl("href")
                if (absUrl.isEmpty()) continue

                // File-hosted links often carry query strings or fragments
                // (e.g. Dropbox "?dl=1"), so test the path portion only.
                val pathOnly = absUrl.substringBefore('#').substringBefore('?')
                if (pathOnly.endsWith(".puz", ignoreCase = true)
                        && !PuzzleManager.hasPuzzleByUrl(absUrl)
                        && addPuzzleIfNew(absUrl, subscription.name)) {
                    count++
                }
            }
            count
        } catch (e: Exception) {
            Log.e(TAG, "Failed to download from ${subscription.name}", e)
            val sourceKey = sourceToken(subscription) ?: "generic"
            FirebaseStats.logEventRateLimited("scraper_failure_$sourceKey",
                    FirebaseStats.EVENT_SCRAPER_FAILURE, mapOf(
                            "source" to sourceKey,
                            "error" to (e.message ?: e.javaClass.simpleName).take(200)))
            FirebaseStats.log("download_fail $sourceKey")
            0
        }
    }

    private fun addPuzzleIfNew(url: String, sourceName: String): Boolean {
        return try {
            val bytes = Jsoup.connect(url)
                    .ignoreContentType(true)
                    .timeout(30_000)
                    .execute()
                    .bodyAsBytes()
            PuzzleManager.addPuzzleIfNew(ByteArrayInputStream(bytes),
                    sourceName = sourceName, downloadUrl = url) != null
        } catch (e: Exception) {
            Log.e(TAG, "Failed to download $url", e)
            FirebaseStats.log("download_fail url=$url ${e.message.orEmpty().take(120)}")
            FirebaseStats.recordException(e, "download_fail")
            false
        }
    }
}
