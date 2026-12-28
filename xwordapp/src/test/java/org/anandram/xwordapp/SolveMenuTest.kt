package org.anandram.xwordapp

import android.content.Context
import android.content.Intent
import androidx.appcompat.view.menu.MenuBuilder
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream

/** The Solve commands must not reveal the placeholder grid of an answer-less puzzle. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class SolveMenuTest {

    private fun context(): Context = ApplicationProvider.getApplicationContext()
    private val solveItems = listOf(R.id.menu_solve_cell, R.id.menu_solve_word,
            R.id.menu_solve_puzzle)

    @Before
    fun init() {
        PuzzleManager.initForTests(context())
    }

    private fun addNoSolutionPuzzle(): String {
        val bytes = PuzzleManager.puzzleFile(PuzzleManager.getBundledId(), "puz").readBytes()
        bytes[0x32] = 2   // puzzleType = PUZZLE_TYPE_NO_SOLUTION
        bytes[0x33] = 0
        return PuzzleManager.addPuzzle(ByteArrayInputStream(bytes), format = "puz")!!.id
    }

    private fun solveItemsEnabledFor(puzzleId: String): BooleanArray {
        val intent = Intent(context(), MainActivity::class.java)
                .putExtra(MainActivity.EXTRA_PUZZLE_ID, puzzleId)
        val activity = Robolectric.buildActivity(MainActivity::class.java, intent).setup().get()

        val menu = MenuBuilder(activity)
        activity.menuInflater.inflate(R.menu.activity_main, menu)
        activity.onCreateOptionsMenu(menu)
        activity.onPrepareOptionsMenu(menu)

        return BooleanArray(solveItems.size) { menu.findItem(solveItems[it]).isEnabled }
    }

    @Test
    fun solveCommandsDisabledForPuzzlesWithoutASolution() {
        val enabled = solveItemsEnabledFor(addNoSolutionPuzzle())

        assertTrue(enabled.all { !it })
    }

    @Test
    fun solveCommandsEnabledForPuzzlesWithASolution() {
        val enabled = solveItemsEnabledFor(PuzzleManager.getBundledId())

        assertFalse(enabled.any { !it })
    }

    /**
     * Some devices (Samsung tablets) prepare the options menu before
     * onCreate has bound the crossword view or parsed the puzzle. Preparing
     * in that state must not crash on the lateinit view; onCreate
     * invalidates the menu afterwards so the real state is applied then.
     */
    @Test
    fun onPrepareOptionsMenuBeforeOnCreateDoesNotCrash() {
        val intent = Intent(context(), MainActivity::class.java)
        val activity = Robolectric.buildActivity(MainActivity::class.java, intent).get()

        val menu = MenuBuilder(activity)
        activity.menuInflater.inflate(R.menu.activity_main, menu)
        activity.onPrepareOptionsMenu(menu)

        assertFalse(menu.findItem(R.id.menu_view_notes).isVisible)
    }
}
