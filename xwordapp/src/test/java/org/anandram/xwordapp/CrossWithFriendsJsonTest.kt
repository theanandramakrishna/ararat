package org.anandram.xwordapp

import org.akop.ararat.core.Crossword
import org.akop.ararat.core.buildWord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream

/**
 * Guards the JSON the Cross With Friends upload path produces:
 *  - [CrossWithFriendsSubscription.toGridJson] mirrors the solution grid with
 *    '.' for black cells (CWF renders '' as a writable white cell).
 *  - [CrossWithFriendsSubscription.toCluesJson] indexes clues by word number
 *    (index 0 is a dummy), which is the layout the CWF client expects.
 *  - [CrossWithFriendsSubscription.toPuzzleJson] carries notes in
 *    `info.description`, flags answer-less puzzles with `info.noSolution`,
 *    and lists circled cells in `circles`.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class CrossWithFriendsJsonTest {

    /**
     * 2x2 with cell (1,1) uncovered by any entry (a block), so the grid and
     * clue serialization both exercise their "missing" paths.
     */
    private fun parseGuardian(): Crossword {
        val crossword = PuzzleManager.parse(ByteArrayInputStream("""
            {"name":"CWF JSON","creator":{"name":"A"},
             "dimensions":{"cols":2,"rows":2},
             "entries":[
               {"number":1,"clue":"Twice (2)","direction":"across","length":2,
                "position":{"x":0,"y":0},"solution":"AB"},
               {"number":2,"clue":"Top","direction":"down","length":2,
                "position":{"x":0,"y":0},"solution":"AC"}]}
        """.trimIndent().toByteArray()), "guardian-json")
        return requireNotNull(crossword)
    }

    @Test
    fun toGridJson_putsSolutionLettersDotsForBlocks() {
        val grid = CrossWithFriendsSubscription.toGridJson(parseGuardian())

        assertEquals(2, grid.length())
        assertEquals("A", grid.getJSONArray(0).getString(0))
        assertEquals("B", grid.getJSONArray(0).getString(1))
        assertEquals("C", grid.getJSONArray(1).getString(0))
        // Uncovered cell must upload as CWF's black marker '.', not '' (an
        // empty string would import as a writable white cell).
        assertEquals(".", grid.getJSONArray(1).getString(1))
    }

    @Test
    fun toCluesJson_indexesByWordNumberWithDummyAtZero() {
        val crossword = parseGuardian()

        val across = CrossWithFriendsSubscription.toCluesJson(crossword.wordsAcross)
        assertEquals(2, across.length())
        assertEquals("", across.getString(0))
        assertEquals("Twice (2)", across.getString(1))

        val down = CrossWithFriendsSubscription.toCluesJson(crossword.wordsDown)
        assertEquals(3, down.length())
        assertEquals("", down.getString(0))
        assertEquals("", down.getString(1))
        assertEquals("Top", down.getString(2))
    }

    /** A 1x3 across word; the middle cell is circled when [circledMiddle]. */
    private fun uploadPuzzle(noSolution: Boolean, circledMiddle: Boolean,
                             comment: String?): Crossword =
            Crossword.Builder().apply {
                width = 3
                height = 1
                flags = if (noSolution) Crossword.FLAG_NO_SOLUTION else 0
                title = "T"
                this.comment = comment
                words += buildWord {
                    direction = Crossword.Word.DIR_ACROSS
                    number = 1
                    hint = "Clue"
                    startRow = 0
                    startColumn = 0
                    (if (noSolution) "DDD" else "CAT").forEachIndexed { i, ch ->
                        var attrs = 0
                        if (circledMiddle && i == 1) {
                            attrs = attrs or Crossword.Cell.ATTR_CIRCLED
                        }
                        if (noSolution) {
                            attrs = attrs or Crossword.Cell.ATTR_NO_SOLUTION
                        }
                        addCell(ch, attrs)
                    }
                }
            }.build()

    @Test
    fun toPuzzleJson_carriesNotesCirclesAndNoSolutionFlag() {
        val puzzle = CrossWithFriendsSubscription.toPuzzleJson(
                uploadPuzzle(noSolution = true, circledMiddle = true,
                        comment = "Some notes"))

        val info = puzzle.getJSONObject("info")
        assertEquals("Some notes", info.getString("description"))
        assertTrue(info.getBoolean("noSolution"))

        val circles = puzzle.getJSONArray("circles")
        assertEquals(1, circles.length())
        assertEquals(1, circles.getInt(0))
    }

    @Test
    fun toPuzzleJson_omitsNoSolutionForNormalPuzzles() {
        val puzzle = CrossWithFriendsSubscription.toPuzzleJson(
                uploadPuzzle(noSolution = false, circledMiddle = false,
                        comment = null))

        val info = puzzle.getJSONObject("info")
        assertFalse(info.has("noSolution"))
        assertEquals("", info.getString("description"))
        assertEquals(0, puzzle.getJSONArray("circles").length())
    }
}