package org.anandram.xwordapp

import android.util.Log
import org.json.JSONObject
import org.jsoup.Jsoup

object NewYorkerSubscription {
    private const val TAG = "NewYorkerSubscription"

    const val NAME = "The New Yorker"
    const val URL = "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword"
    const val PUZZLE_FORMAT = "XD"

    /**
     * The archive is finite, so this is a one-time backfill rather than a poll:
     * [download] walks the fixed list below and, once every puzzle is stored,
     * every later sweep short-circuits on [PuzzleManager.hasPuzzleByUrl] without
     * touching the network. `isSkipped()` additionally latches it shut after
     * the first sweep (any frequency other than Weekly/Daily/Weekdays counts as
     * done once a date is recorded).
     */
    const val FETCH_FREQUENCY = "One-Time"

    private const val API_URL = "https://puzzles-games-api.gp-prod.conde.digital/api/v1/games/%s"

    private val PUZZLE_PATH = Regex(
            "/puzzles-and-games-dept/(crossword|cryptic-crossword)/\\d{4}/\\d{2}/\\d{2}")
    private val GAME_ID = Regex(
            "\"inline-embed\",\\s*\\{\"props\":\\{\"id\":\"([0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12})\"")

    /**
     * Every cryptic published to date, newest last: 143 weekly Sundays from
     * 2021-06-27 through 2024-03-17 plus 2025-12-15. The listing page only
     * shows ten puzzles per page (`?page=N`), so scraping it reached the newest
     * handful and stopped; each URL here was verified to return HTTP 200 and to
     * still resolve through the games API. Nothing newer has been published.
     */
    private val ARCHIVE_URLS: List<String> = listOf(
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2021/06/27",
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2021/07/04",
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2021/07/11",
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2021/07/18",
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2021/07/25",
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2021/08/01",
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2021/08/08",
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2021/08/15",
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2021/08/22",
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2021/08/29",
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2021/09/05",
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2021/09/12",
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2021/09/19",
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2021/09/26",
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2021/10/03",
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2021/10/10",
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2021/10/17",
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2021/10/24",
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2021/10/31",
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2021/11/07",
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2021/11/14",
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2021/11/21",
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2021/11/28",
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2021/12/05",
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2021/12/12",
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2021/12/19",
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2021/12/26",
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2022/01/02",
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2022/01/09",
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2022/01/16",
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2022/01/23",
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2022/01/30",
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2022/02/06",
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2022/02/13",
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2022/02/20",
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2022/02/27",
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2022/03/06",
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2022/03/13",
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2022/03/20",
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2022/03/27",
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2022/04/03",
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2022/04/10",
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2022/04/17",
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2022/04/24",
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2022/05/01",
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2022/05/08",
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2022/05/15",
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2022/05/22",
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2022/05/29",
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2022/06/05",
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2022/06/12",
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2022/06/19",
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2022/06/26",
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2022/07/03",
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2022/07/10",
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2022/07/17",
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2022/07/24",
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2022/07/31",
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2022/08/07",
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2022/08/14",
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2022/08/21",
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2022/08/28",
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2022/09/04",
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2022/09/11",
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2022/09/18",
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2022/09/25",
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2022/10/02",
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2022/10/09",
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2022/10/16",
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2022/10/23",
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2022/10/30",
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2022/11/06",
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2022/11/13",
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2022/11/20",
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2022/11/27",
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2022/12/04",
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2022/12/11",
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2022/12/18",
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2022/12/25",
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2023/01/01",
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2023/01/08",
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2023/01/15",
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2023/01/22",
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2023/01/29",
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2023/02/05",
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2023/02/12",
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2023/02/19",
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2023/02/26",
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2023/03/05",
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2023/03/12",
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2023/03/19",
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2023/03/26",
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2023/04/02",
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2023/04/09",
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2023/04/16",
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2023/04/23",
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2023/04/30",
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2023/05/07",
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2023/05/14",
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2023/05/21",
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2023/05/28",
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2023/06/04",
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2023/06/11",
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2023/06/18",
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2023/06/25",
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2023/07/02",
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2023/07/09",
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2023/07/16",
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2023/07/23",
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2023/07/30",
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2023/08/06",
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2023/08/13",
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2023/08/20",
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2023/08/27",
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2023/09/03",
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2023/09/10",
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2023/09/17",
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2023/09/24",
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2023/10/01",
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2023/10/08",
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2023/10/15",
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2023/10/22",
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2023/10/29",
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2023/11/05",
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2023/11/12",
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2023/11/19",
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2023/11/26",
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2023/12/03",
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2023/12/10",
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2023/12/17",
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2023/12/24",
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2023/12/31",
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2024/01/07",
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2024/01/14",
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2024/01/21",
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2024/01/28",
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2024/02/04",
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2024/02/11",
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2024/02/18",
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2024/02/25",
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2024/03/03",
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2024/03/10",
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2024/03/17",
            "https://www.newyorker.com/puzzles-and-games-dept/cryptic-crossword/2025/12/15"
    )

    /** Whether [url] points at a New Yorker puzzles-and-games page. */
    fun matchesPuzzleUrl(url: String): Boolean = PUZZLE_PATH.containsMatchIn(url)

    /** Extract the inline-embed game id from a New Yorker puzzle page. */
    fun extractGameId(pageHtml: String): String? =
            GAME_ID.find(pageHtml)?.groupValues?.get(1)

    /** The backfill list, oldest first; exposed for tests. */
    internal val archiveUrls: List<String>
        get() = ARCHIVE_URLS

    fun default(): Subscription = Subscription(
            name = NAME,
            url = URL,
            fetchFrequency = FETCH_FREQUENCY,
            puzzleFormat = PUZZLE_FORMAT)

    /**
     * Fetches every puzzle in [ARCHIVE_URLS] that isn't stored yet. Returns the
     * number added. Already-downloaded puzzles are skipped before any network
     * call, so repeating this after a completed backfill costs nothing.
     */
    fun download(subscription: Subscription): Int {
        var count = 0
        for (url in ARCHIVE_URLS) {
            if (PuzzleManager.hasPuzzleByUrl(url)) continue
            try {
                val page = String(Jsoup.connect(url)
                        .ignoreContentType(true)
                        .timeout(30_000)
                        .execute()
                        .bodyAsBytes(), Charsets.UTF_8)
                val id = extractGameId(page) ?: continue
                val body = String(Jsoup.connect(String.format(API_URL, id))
                        .ignoreContentType(true)
                        .timeout(30_000)
                        .execute()
                        .bodyAsBytes(), Charsets.UTF_8)
                val xd = JSONObject(body).optString("data")
                if (xd.isBlank()) continue

                if (PuzzleManager.addXdIfNew(xd,
                                sourceName = subscription.name, downloadUrl = url) != null) {
                    count++
                    if (FirebaseStats.verboseScrapeLogs()) FirebaseStats.log("added $url")
                }
            } catch (e: Exception) {
                Log.e(TAG, "Failed to fetch New Yorker puzzle $url", e)
                if (FirebaseStats.verboseScrapeLogs())
                    FirebaseStats.log("fetch_fail $url ${e.message.orEmpty().take(120)}")
            }
        }
        return count
    }
}
