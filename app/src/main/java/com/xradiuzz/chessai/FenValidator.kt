package com.xradiuzz.chessai

object FenValidator {
    private val pieceChars = "prnbqkPRNBQK"

    fun isValid(fen: String): Boolean {
        val fields = fen.trim().split(Regex("\\s+"))
        if (fields.size != 6) return false
        val ranks = fields[0].split("/")
        if (ranks.size != 8) return false
        for (rank in ranks) {
            var count = 0
            for (char in rank) {
                if (char in '1'..'8') count += char.digitToInt()
                else if (char in pieceChars) count++
                else return false
            }
            if (count != 8) return false
        }
        if (fields[0].count { it == 'K' } != 1 || fields[0].count { it == 'k' } != 1) return false
        if (fields[1] !in listOf("w", "b")) return false
        if (!Regex("^(?:-|K?Q?k?q?)$").matches(fields[2])) return false
        if (!Regex("^(?:-|[a-h][36])$").matches(fields[3])) return false
        if (fields[4].toIntOrNull()?.let { it >= 0 } != true) return false
        if (fields[5].toIntOrNull()?.let { it >= 1 } != true) return false
        return true
    }
}
