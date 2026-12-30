package org.anandram.xwordapp

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.akop.ararat.core.Crossword
import org.akop.ararat.core.buildWord
import org.akop.ararat.view.CrosswordView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Sources like Private Eye ship .puz files whose solution grid is a placeholder
 * and whose puzzle type is "no solution". Those can't be checked against an
 * answer, so completion means "every square is filled". Puzzles that do carry a
 * solution must keep the strict per-letter check.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class NoSolutionCompletionTest {

    private fun context(): Context = ApplicationProvider.getApplicationContext()

    /** A 1x3 across word: "DDD" placeholder when [noSolution], else "CAT". */
    private fun crossword(noSolution: Boolean): Crossword {
        val attrs = if (noSolution) Crossword.Cell.ATTR_NO_SOLUTION else 0
        val letters = if (noSolution) "DDD" else "CAT"
        return Crossword.Builder().apply {
            width = 3
            height = 1
            flags = if (noSolution) Crossword.FLAG_NO_SOLUTION else 0
            words += buildWord {
                direction = Crossword.Word.DIR_ACROSS
                number = 1
                hint = "Test"
                startRow = 0
                startColumn = 0
                letters.forEach { addCell(it, attrs) }
            }
        }.build()
    }

    private fun view(noSolution: Boolean) = CrosswordView(context(), null).apply {
        crossword = crossword(noSolution)
    }

    @Test
    fun noSolutionPuzzleIsSolvedOnlyWhenEverySquareIsFilled() {
        val view = view(noSolution = true)

        assertFalse(view.isSolved())

        view.setCellText(0, 0, "A")
        view.setCellText(0, 1, "B")
        assertFalse(view.isSolved())

        view.setCellText(0, 2, "C")
        assertTrue(view.isSolved())
    }

    @Test
    fun noSolutionPuzzleReportsSolvedAndUnsolved() {
        val view = view(noSolution = true)
        var solved = 0
        var unsolved = 0
        view.onStateChangeListener = object : CrosswordView.OnStateChangeListener {
            override fun onCrosswordChanged(view: CrosswordView) {}
            override fun onCrosswordSolved(view: CrosswordView) { solved++ }
            override fun onCrosswordUnsolved(view: CrosswordView) { unsolved++ }
        }

        view.setCellText(0, 0, "A")
        view.setCellText(0, 1, "B")
        view.setCellText(0, 2, "C")
        assertEquals(1, solved)

        view.setCellText(0, 1, "")
        assertEquals(1, unsolved)
    }

    @Test
    fun puzzleWithASolutionStillNeedsTheRightLetters() {
        val view = view(noSolution = false)

        view.setCellText(0, 0, "X")
        view.setCellText(0, 1, "Y")
        view.setCellText(0, 2, "Z")
        assertFalse(view.isSolved())

        view.setCellText(0, 0, "C")
        view.setCellText(0, 1, "A")
        view.setCellText(0, 2, "T")
        assertTrue(view.isSolved())
    }
}
