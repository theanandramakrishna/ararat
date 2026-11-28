package org.anandram.xwordapp

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.akop.ararat.core.Crossword
import org.akop.ararat.core.CrosswordState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream

/**
 * The puzzle list filters on PuzzleManager.solvedPercent(), not on the view's
 * isSolved(). Answer-less puzzles must not be stuck at 0% once their grid is
 * full.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class NoSolutionProgressTest {

    private fun context(): Context = ApplicationProvider.getApplicationContext()

    private fun init() {
        PuzzleManager.initForTests(context())
    }

    /** A real .puz with its puzzleType byte patched to PUZZLE_TYPE_NO_SOLUTION. */
    private fun addNoSolutionPuzzle(): String {
        val bytes = PuzzleManager.puzzleFile(PuzzleManager.getBundledId(), "puz").readBytes()
        bytes[0x32] = 2   // puzzleType, little-endian short at offset 0x32
        bytes[0x33] = 0
        val entry = PuzzleManager.addPuzzle(ByteArrayInputStream(bytes), format = "puz",
                sourceName = "Test")!!
        val cw = PuzzleManager.parse(PuzzleManager.puzzleFile(entry.id, entry.format),
                entry.format)!!
        assertTrue((cw.flags and Crossword.FLAG_NO_SOLUTION) != 0)
        return entry.id
    }

    private fun openCells(cw: Crossword): List<Pair<Int, Int>> =
            (0 until cw.height).flatMap { r ->
                (0 until cw.width).filter { c -> cw.cellMap[r][c] != null }.map { r to it }
            }

    /** Builds a state, fills [fraction] of the cells, recomputes its stats. */
    private fun stateWith(cw: Crossword, fraction: Double): CrosswordState {
        val cells = openCells(cw)
        return cw.newState().also { state ->
            repeat((cells.size * fraction).toInt()) { i ->
                val (r, c) = cells[i]
                state.setCharAt(r, c, "A")
            }
            cw.updateStateStatistics(state)
        }
    }

    private fun crosswordFor(id: String): Crossword {
        val entry = PuzzleManager.getEntry(id)!!
        return PuzzleManager.parse(PuzzleManager.puzzleFile(id, entry.format),
                entry.format)!!
    }

    @Test
    fun fullNoSolutionGridIsReportedAsSolved() {
        init()
        val id = addNoSolutionPuzzle()
        val cw = crosswordFor(id)

        PuzzleManager.saveState(id, stateWith(cw, 1.0))

        assertEquals(100, PuzzleManager.solvedPercent(id))
    }

    @Test
    fun partialNoSolutionGridStaysUnsolved() {
        init()
        val id = addNoSolutionPuzzle()
        val cw = crosswordFor(id)

        PuzzleManager.saveState(id, stateWith(cw, 0.5))

        val percent = PuzzleManager.solvedPercent(id)
        assertTrue(percent > 0)
        assertNotEquals(100, percent)
    }

    @Test
    fun puzzlesWithASolutionKeepTheStrictCheck() {
        init()
        val id = PuzzleManager.getBundledId()
        val cw = crosswordFor(id)
        assertTrue((cw.flags and Crossword.FLAG_NO_SOLUTION) == 0)

        val state = cw.newState()
        openCells(cw).forEach { (r, c) -> state.setCharAt(r, c, cw.cellMap[r][c]!!.chars()) }
        cw.updateStateStatistics(state)
        PuzzleManager.saveState(id, state)

        assertEquals(100, PuzzleManager.solvedPercent(id))
    }
}
