package com.xradiuzz.chessai

import android.content.Context
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.io.File

class StockfishEngine(context: Context) {
    private val executable = File(context.applicationInfo.nativeLibraryDir, "libstockfish.so")

    fun analyze(fen: String, depth: Int): String {
        require(FenValidator.isValid(fen)) { "Некорректная FEN-позиция." }
        require(depth in 1..30) { "Глубина должна быть от 1 до 30." }
        if (!executable.exists()) {
            throw IllegalStateException("Stockfish ещё не встроен в эту сборку. Проверь GitHub Actions.")
        }
        executable.setExecutable(true, false)
        val builder = ProcessBuilder(executable.absolutePath).redirectErrorStream(true)
        builder.environment()["LD_LIBRARY_PATH"] = executable.parentFile?.absolutePath ?: ""
        val process = builder.start()
        val input = BufferedWriter(OutputStreamWriter(process.outputStream))
        val output = BufferedReader(InputStreamReader(process.inputStream))
        try {
            input.write("uci\n")
            input.flush()
            readUntil(output, "uciok")
            input.write("setoption name Threads value 2\n")
            input.write("setoption name Hash value 128\n")
            input.write("isready\n")
            input.flush()
            readUntil(output, "readyok")
            input.write("position fen " + fen + "\n")
            input.write("go depth " + depth + "\n")
            input.flush()

            var latestInfo = ""
            var bestMove = ""
            while (true) {
                val line = output.readLine() ?: break
                if (line.startsWith("info depth ") && line.contains(" pv ")) latestInfo = line
                if (line.startsWith("bestmove ")) {
                    bestMove = line.substringAfter("bestmove ").substringBefore(' ')
                    break
                }
            }
            input.write("quit\n")
            input.flush()
            if (bestMove.isBlank() || bestMove == "(none)") return "В этой позиции нет доступных ходов.\n" + latestInfo
            return buildString {
                append("Лучший ход: ")
                append(bestMove)
                append("\n")
                if (latestInfo.isNotBlank()) {
                    val score = Regex("score (cp|mate) (-?\\d+)").find(latestInfo)
                    if (score != null) {
                        append("Оценка: ")
                        append(if (score.groupValues[1] == "mate") "мат в " else "")
                        append(if (score.groupValues[1] == "cp") "%.2f".format(score.groupValues[2].toInt() / 100.0) else score.groupValues[2])
                        append("\n")
                    }
                    val pv = latestInfo.substringAfter(" pv ", "")
                    if (pv.isNotBlank()) append("Вариант: ").append(pv)
                }
            }
        } finally {
            try { input.write("quit\n"); input.flush() } catch (_: Exception) { }
            process.destroy()
        }
    }

    private fun readUntil(reader: BufferedReader, marker: String) {
        while (true) {
            val line = reader.readLine() ?: throw IllegalStateException("Stockfish завершился до ответа " + marker)
            if (line.trim() == marker) return
        }
    }
}
