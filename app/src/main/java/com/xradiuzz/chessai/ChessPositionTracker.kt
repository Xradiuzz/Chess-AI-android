package com.xradiuzz.chessai

import com.github.bhlangonijr.chesslib.Board
import com.github.bhlangonijr.chesslib.move.Move

/**
 * Re-synchronizes a recognized board against the last confirmed game state.
 *
 * Screen capture can skip one or more intermediate frames while a player moves.
 * Keep all legal states that match the last observation, then search a bounded
 * number of plies for the next observed placement. Multiple metadata states
 * (castling/en-passant/side-to-move) are retained until later frames disambiguate.
 */
class ChessPositionTracker(
    private val maxPliesToRecover: Int = 4,
    private val maxNodesPerLayer: Int = 45_000
) {
    private var candidates: List<Board> = emptyList()

    @Synchronized
    fun update(placement: String): String? {
        if (!isValidPlacement(placement)) return null

        if (candidates.isEmpty()) {
            if (placement != START_PLACEMENT) return null
            val start = Board()
            candidates = listOf(start)
            return start.getFen()
        }

        // The same visible board may represent several FEN states. Keep them all;
        // never throw away castling/en-passant/turn metadata just to force a move.
        val samePosition = candidates.filter { boardPlacement(it) == placement }
        if (samePosition.isNotEmpty()) {
            candidates = deduplicate(samePosition)
            return candidates.singleOrNull()?.getFen()
        }

        var frontier = candidates
        val visited = HashSet<String>()
        frontier.forEach { visited.add(it.getFen()) }

        repeat(maxPliesToRecover) {
            val nextLayer = LinkedHashMap<String, Board>()
            for (position in frontier) {
                val legalMoves = position.legalMoves()
                for (move: Move in legalMoves) {
                    val candidate = position.clone()
                    if (!candidate.doMove(move, true)) continue
                    val fen = candidate.getFen()
                    if (!visited.add(fen)) continue
                    nextLayer[fen] = candidate
                    if (nextLayer.size >= maxNodesPerLayer) break
                }
                if (nextLayer.size >= maxNodesPerLayer) break
            }

            val matches = nextLayer.values.filter { boardPlacement(it) == placement }
            if (matches.isNotEmpty()) {
                candidates = deduplicate(matches)
                return candidates.singleOrNull()?.getFen()
            }
            if (nextLayer.isEmpty()) return null
            frontier = nextLayer.values.toList()
        }
        // Keep the last confirmed states. A later frame may still be recoverable.
        return null
    }

    @Synchronized
    fun reset() {
        candidates = emptyList()
    }

    private fun boardPlacement(board: Board): String = board.getFen().substringBefore(' ')

    private fun deduplicate(boards: List<Board>): List<Board> =
        boards.distinctBy { it.getFen() }

    private fun isValidPlacement(placement: String): Boolean {
        val ranks = placement.split('/')
        if (ranks.size != 8) return false
        var whiteKings = 0
        var blackKings = 0
        for (rank in ranks) {
            var files = 0
            for (piece in rank) {
                when (piece) {
                    in '1'..'8' -> files += piece.digitToInt()
                    in "PNBRQKpnbrqk" -> {
                        files++
                        if (piece == 'K') whiteKings++
                        if (piece == 'k') blackKings++
                    }
                    else -> return false
                }
            }
            if (files != 8) return false
        }
        return whiteKings == 1 && blackKings == 1
    }

    companion object {
        const val START_PLACEMENT = "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR"
    }
}
