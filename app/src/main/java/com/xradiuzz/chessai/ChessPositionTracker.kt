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
    private val maxNodesPerLayer: Int = 6_000
) {
    private var candidates: List<Board> = emptyList()

    @Synchronized
    fun update(placement: String): String? {
        if (!isValidPlacement(placement)) return null

        if (placement == START_PLACEMENT) {
            val start = Board()
            candidates = listOf(start)
            return start.getFen()
        }
        if (candidates.isEmpty()) return null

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

        repeat(maxPliesToRecover) { depth ->
            val nextLayer = LinkedHashMap<String, Board>()
            val matches = LinkedHashMap<String, Board>()
            val remainingPlies = maxPliesToRecover - depth - 1
            var limitReached = false

            for (position in frontier) {
                for (move: Move in position.legalMoves()) {
                    val candidate = position.clone()
                    if (!candidate.doMove(move, true)) continue
                    val fen = candidate.getFen()
                    if (!visited.add(fen)) continue
                    val candidatePlacement = boardPlacement(candidate)
                    if (candidatePlacement == placement) {
                        matches[fen] = candidate
                        continue
                    }

                    // A chess move changes at most four squares (castling). If the
                    // remaining distance is larger than all remaining plies can fix,
                    // prune this branch instead of exploring its entire game tree.
                    if (remainingPlies > 0 &&
                        squareDifferenceCount(candidatePlacement, placement) <= remainingPlies * 4
                    ) {
                        nextLayer[fen] = candidate
                        if (nextLayer.size >= maxNodesPerLayer) {
                            limitReached = true
                            break
                        }
                    }
                }
                if (limitReached) break
            }

            if (matches.isNotEmpty()) {
                candidates = deduplicate(matches.values.toList())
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

    private fun squareDifferenceCount(first: String, second: String): Int {
        fun expand(placement: String): CharArray? {
            val ranks = placement.split('/')
            if (ranks.size != 8) return null
            val squares = CharArray(64) { '.' }
            for (rank in 0 until 8) {
                var file = 0
                for (piece in ranks[rank]) {
                    if (piece in '1'..'8') {
                        file += piece.digitToInt()
                    } else {
                        if (file !in 0..7) return null
                        squares[rank * 8 + file] = piece
                        file++
                    }
                }
                if (file != 8) return null
            }
            return squares
        }
        val a = expand(first) ?: return 64
        val b = expand(second) ?: return 64
        return a.indices.count { a[it] != b[it] }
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
