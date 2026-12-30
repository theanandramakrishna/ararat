package org.anandram.xwordapp

import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * The startup backup must not trigger an interactive sign-in for a user who is
 * not already signed in.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class StartupDriveBackupTest {

    @Test
    fun signedOutAccountDoesNotOpenSignInPromptOrSave() {
        val activity = Robolectric.buildActivity(PuzzleListActivity::class.java).setup().get()

        assertFalse(DriveManager(activity).isSignedIn)

        activity.backupToDriveIfSignedIn()

        assertNull(shadowOf(activity).nextStartedActivityForResult)
    }
}
