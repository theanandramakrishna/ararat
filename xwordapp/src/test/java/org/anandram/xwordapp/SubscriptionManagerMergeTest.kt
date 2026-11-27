package org.anandram.xwordapp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class SubscriptionManagerMergeTest {

    private val firstDefault = listOf(
            Subscription(name = "Custom", url = "https://custom.example/", enabled = false),
            Subscription(name = "Old", url = "https://old.example/",
                    fetchFrequency = "Daily", lastDownloadDate = "2026-08-21"))

    @Test
    fun mergeIntoEmptyYieldsAllDefaults() {
        val merged = SubscriptionManager.mergeDefaults(emptyList())

        assertTrue(merged.isNotEmpty())
        assertTrue(merged.any { it.name == "Aries Cryptics" })
        assertTrue(merged.any { it.name == "The Guardian" })
        assertTrue(merged.any { it.name == "MyCrossword.co.uk Cryptic" })
    }

    @Test
    fun mergeAppendsOnlyMissingDefaults() {
        val allDefaults = SubscriptionManager.mergeDefaults(emptyList())
        val merged = SubscriptionManager.mergeDefaults(firstDefault)

        assertEquals(allDefaults.size + firstDefault.size, merged.size)
        // Custom entries preserved verbatim, at the front.
        assertSame(firstDefault[0], merged[0])
        assertSame(firstDefault[1], merged[1])
        assertEquals("Custom", merged[0].name)
        assertFalse(merged[0].enabled)
        assertEquals("2026-08-21", merged[1].lastDownloadDate)
    }

    @Test
    fun mergeDoesNotDuplicateExistingDefaultsByName() {
        val existing = firstDefault + listOf(Subscription(name = "The New Yorker",
                url = "https://user-edited.example/", enabled = true))

        val merged = SubscriptionManager.mergeDefaults(existing)

        // The user's row wins; no second copy of the default is appended.
        assertEquals(1, merged.count { it.name == "The New Yorker" })
        assertEquals("https://user-edited.example/",
                merged.first { it.name == "The New Yorker" }.url)
    }

    @Test
    fun mergeOfCompleteSetIsUnchanged() {
        val complete = SubscriptionManager.mergeDefaults(emptyList())
        assertSame(complete, SubscriptionManager.mergeDefaults(complete))
    }

    @Test
    fun privateEyeMigrationRewritesOnlyTheShippedOneTimeValue() {
        val existing = listOf(
                Subscription(name = "Private Eye Cryptics",
                        url = "https://www.private-eye.co.uk/pictures/crossword/download/",
                        fetchFrequency = "One-Time", lastDownloadDate = "2026-11-01"),
                Subscription(name = "Aries Cryptics", url = "https://aries.example/",
                        fetchFrequency = "One-Time"),
                Subscription(name = "Kegler's Block Style", url = "https://kegler.example/",
                        fetchFrequency = "One-Time"))

        val migrated = SubscriptionManager.privateEyeToWeekly(existing)

        val privateEye = migrated.first { it.name == "Private Eye Cryptics" }
        assertEquals("Weekly", privateEye.fetchFrequency)
        assertEquals("2026-11-01", privateEye.lastDownloadDate)
        // The genuinely static archives stay one-time.
        assertEquals("One-Time",
                migrated.first { it.name == "Aries Cryptics" }.fetchFrequency)
        assertEquals("One-Time",
                migrated.first { it.name == "Kegler's Block Style" }.fetchFrequency)
    }

    @Test
    fun privateEyeMigrationLeavesOtherFrequenciesAlone() {
        val existing = listOf(Subscription(name = "Private Eye Cryptics",
                url = "https://www.private-eye.co.uk/pictures/crossword/download/",
                fetchFrequency = "Daily"))

        assertEquals("Daily",
                SubscriptionManager.privateEyeToWeekly(existing)
                        .first { it.name == "Private Eye Cryptics" }.fetchFrequency)
    }

    @Test
    fun privateEyeDefaultIsWeekly() {
        val privateEye = SubscriptionManager.mergeDefaults(emptyList())
                .first { it.name == "Private Eye Cryptics" }

        assertEquals("Weekly", privateEye.fetchFrequency)
    }

    @Test
    fun newYorkerMigrationTurnsStaleDailyStampIntoOneTimeBackfill() {
        val existing = listOf(
                Subscription(name = "The New Yorker",
                        url = NewYorkerSubscription.URL, enabled = true,
                        fetchFrequency = "Daily", lastDownloadDate = "2026-11-27"),
                Subscription(name = "Aries Cryptics", url = "https://aries.example/",
                        fetchFrequency = "Daily", lastDownloadDate = "2026-11-27"))

        val migrated = SubscriptionManager.newYorkerToOneTime(existing)

        val ny = migrated.first { it.name == "The New Yorker" }
        assertEquals("One-Time", ny.fetchFrequency)
        // A stale Daily stamp would make isSkipped() suppress the only run.
        assertEquals("", ny.lastDownloadDate)
        assertTrue(ny.enabled)
        // Other sources keep their schedules and stamps.
        val aries = migrated.first { it.name == "Aries Cryptics" }
        assertEquals("Daily", aries.fetchFrequency)
        assertEquals("2026-11-27", aries.lastDownloadDate)
    }

    @Test
    fun newYorkerMigrationIsIdempotent() {
        val existing = listOf(Subscription(name = "The New Yorker",
                url = NewYorkerSubscription.URL, fetchFrequency = "Daily",
                lastDownloadDate = "2026-11-27"))

        val once = SubscriptionManager.newYorkerToOneTime(existing)
        assertEquals(once, SubscriptionManager.newYorkerToOneTime(once))
    }

    @Test
    fun newYorkerDefaultIsOneTime() {
        val ny = SubscriptionManager.mergeDefaults(emptyList())
                .first { it.name == "The New Yorker" }

        assertEquals("One-Time", ny.fetchFrequency)
        assertEquals("", ny.lastDownloadDate)
    }
}
