package com.xradiuzz.chessai

import com.github.bhlangonijr.chesslib.Board
import com.github.bhlangonijr.chesslib.move.Move

/**
 * Reconstructs game history from consecutive recognized placements.
 * It only synchronizes automatically from the standard starting position;
 * this preserves side-to-move, castling rights, en-passant and move counters.
 */
class ChessPositionTracker {
    private var board: Board? = null

    @Synchronized
    fun update(placement: String): String? {
        val current = board
        if (current == null) {
            if (placement != START_PLACEMENT) return null
            board = Board()
            return board?.getFen()
        }

        if (current.getFen().substringBefore(' ') == placement) return current.getFen()

        val next = current.legalMoves()
            .asSequence()
            .mapNotNull { move: Move ->
                current.clone().let { candidate ->
                    if (candidate.doMove(move, true) &&
                        candidate.getFen().substringBefore(' ') == placement
                    ) candidate else null
                }
            }
            .firstOrNull()

        if (next != null) {
            board = next
            return next.getFen()
        }
        return null
    }

    @Synchronized
    fun reset() {
        board = null
    }

    companion object {
        const val START_PLACEMENT = "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR"
    }
}
