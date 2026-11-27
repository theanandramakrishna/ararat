package org.anandram.xwordapp

import android.content.Context
import android.util.Log
import com.google.gson.Gson
import java.io.File

object SubscriptionManager {
    private const val TAG = "SubscriptionManager"
    private const val FILE_NAME = "subscriptions.json"
    private const val DEFAULT_NAME = "Kegler's Block Style"
    private const val DEFAULT_URL = "https://kegler.gitlab.io/Block_style/"
    private const val PRIVATE_EYE_NAME = "Private Eye Cryptics"
    private const val PRIVATE_EYE_URL = "https://www.private-eye.co.uk/pictures/crossword/download/"
    private const val CRU_NAME = "Cru Cryptic Archive"
    private const val CRU_URL = "https://archive.nytimes.com/www.nytimes.com/premium/xword/cryptic-archive.html"
    private const val WJ_NAME = "Will Johnston Cryptics"
    private const val WJ_URL = "https://www.fleetingimage.com/wij/puzzles/wij-cryptic.html"
    private const val ARIES_NAME = "Aries Cryptics"
    private const val ARIES_URL = "https://www.ariespuzzles.com/search/label/Cryptic"

    /** One-shot migration markers, so a migration never re-runs on later launches. */
    private const val MIGRATIONS_PREFS = "subscriptions_migrations"
    private const val MIGRATION_PRIVATE_EYE_WEEKLY = "private_eye_weekly_v1"
    private const val MIGRATION_NEW_YORKER_ONE_TIME = "new_yorker_one_time_v1"

    private lateinit var appContext: Context
    private lateinit var file: File

    @Synchronized
    fun init(context: Context) {
        if (::appContext.isInitialized) return

        appContext = context.applicationContext
        file = File(appContext.filesDir, FILE_NAME)
        ensureDefaults()
    }

    /**
     * Re-initializes against [context] even if already initialized; for
     * tests only, where each run gets a fresh files directory.
     */
    @Synchronized
    internal fun initForTests(context: Context) {
        appContext = context.applicationContext
        file = File(appContext.filesDir, FILE_NAME)
        ensureDefaults()
    }

    private val DEFAULT_SUBSCRIPTIONS = listOf(
            Subscription(name = DEFAULT_NAME, url = DEFAULT_URL),
            // Private Eye publishes into an append-only directory listing, so
            // unlike the other archive sources below it must keep polling.
            Subscription(name = PRIVATE_EYE_NAME, url = PRIVATE_EYE_URL,
                    fetchFrequency = "Weekly"),
            Subscription(name = CRU_NAME, url = CRU_URL),
            Subscription(name = WJ_NAME, url = WJ_URL),
            Subscription(name = ARIES_NAME, url = ARIES_URL),
            NewYorkerSubscription.default(),
            GuardianSubscription.default(),
            EverymanSubscription.default(),
            IrishNewsSubscription.crypticDefault(),
            IrishNewsSubscription.prizeCrypticDefault(),
            MetroSubscription.default(),
            MyCrosswordSubscription.default(),
            HinduSubscription.dailyDefault(),
            HinduSubscription.sundayDefault(),
            IndependentSubscription.default(),
            NytSubscription.default(),
            CrossWithFriendsSubscription.default())

    private fun ensureDefaults() {
        if (!file.exists()) {
            saveSubscriptions(DEFAULT_SUBSCRIPTIONS)
            return
        }

        saveSubscriptions(migrate(mergeDefaults(getSubscriptions())))
    }

    /**
     * One-shot fixes for subscriptions already on disk, run at startup.
     *
     * Each migration is guarded by a marker in [MIGRATIONS_PREFS] so it applies
     * at most once per install: a later version may let the user pick a
     * frequency by hand, and that choice must not be reverted on every launch.
     * The transforms themselves are also idempotent (they only rewrite the old
     * shipped value), so a lost marker costs nothing.
     */
    private fun migrate(existing: List<Subscription>): List<Subscription> {
        val prefs = appContext.getSharedPreferences(MIGRATIONS_PREFS, Context.MODE_PRIVATE)
        var subs = existing

        if (!prefs.getBoolean(MIGRATION_PRIVATE_EYE_WEEKLY, false)) {
            subs = privateEyeToWeekly(subs)
            prefs.edit().putBoolean(MIGRATION_PRIVATE_EYE_WEEKLY, true).commit()
        }

        if (!prefs.getBoolean(MIGRATION_NEW_YORKER_ONE_TIME, false)) {
            subs = newYorkerToOneTime(subs)
            prefs.edit().putBoolean(MIGRATION_NEW_YORKER_ONE_TIME, true).commit()
        }

        return subs
    }

    /**
     * "Private Eye Cryptics" shipped with the default `One-Time` frequency, so
     * after its first sweep `isSkipped()` short-circuited forever and later
     * .puz files were never picked up. It is an append-only archive, so it
     * belongs on `Weekly`. Only the shipped value is rewritten — any other
     * frequency is left alone.
     */
    internal fun privateEyeToWeekly(existing: List<Subscription>): List<Subscription> =
            existing.map { subscription ->
                if (subscription.name == PRIVATE_EYE_NAME &&
                        subscription.fetchFrequency == "One-Time") {
                    subscription.copy(fetchFrequency = "Weekly")
                } else {
                    subscription
                }
            }

    /**
     * The New Yorker cryptic archive is finite, so it stopped being a "Daily"
     * poll and became a one-time backfill of the fixed list in
     * [NewYorkerSubscription].
     *
     * Clearing [Subscription.lastDownloadDate] is the load-bearing part: it was
     * stamped `today` on every daily sweep, and `isSkipped()` reports any
     * frequency other than Weekly/Daily/Weekdays as already done once a date is
     * present — so a leftover stamp would suppress the single backfill forever.
     */
    internal fun newYorkerToOneTime(existing: List<Subscription>): List<Subscription> =
            existing.map { subscription ->
                if (subscription.name == NewYorkerSubscription.NAME) {
                    subscription.copy(fetchFrequency = NewYorkerSubscription.FETCH_FREQUENCY,
                            lastDownloadDate = "")
                } else {
                    subscription
                }
            }

    /**
     * Appends any default subscriptions missing from [existing], matched by
     * name. Existing entries are preserved as-is.
     */
    fun mergeDefaults(existing: List<Subscription>): List<Subscription> {
        val missing = DEFAULT_SUBSCRIPTIONS.filter { def ->
            existing.none { it.name == def.name }
        }
        return if (missing.isEmpty()) existing else existing + missing
    }

    @Synchronized
    fun getSubscriptions(): List<Subscription> {
        if (!file.exists()) return emptyList()

        return try {
            Gson().fromJson(file.readText(), Array<Subscription>::class.java)
                    ?.map { it.normalized() }
                    ?: emptyList()
        } catch (e: Exception) {
            Log.e(TAG, "Failed to read subscriptions", e)
            emptyList()
        }
    }

    private fun Subscription.normalized(): Subscription {
        val frequency = fetchFrequency.ifEmpty { "One-Time" }
        val format = puzzleFormat.ifEmpty { "puz" }
        return copy(fetchFrequency = frequency, lastDownloadDate = lastDownloadDate ?: "",
                puzzleFormat = format)
    }

    @Synchronized
    fun markDownloadStarted(name: String, date: String) {
        val list = getSubscriptions().toMutableList()
        val index = list.indexOfFirst { it.name == name }
        if (index >= 0) {
            list[index] = list[index].copy(lastDownloadDate = date)
            saveSubscriptions(list)
        }
    }

    @Synchronized
    fun saveSubscriptions(subscriptions: List<Subscription>) {
        file.writeText(Gson().toJson(subscriptions))
    }
}