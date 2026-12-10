package com.xradiuzz.chessai

import android.content.Context
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.File
import java.io.InputStreamReader
import java.io.OutputStreamWriter

/** Local Stockfish UCI process. All calls are serialized on the caller's worker thread. */
class StockfishEngine(private val context: Context) : AutoCloseable {
    private var process: Process? = null
    private var writer: BufferedWriter? = null
    private var reader: BufferedReader? = null

    @Synchronized
    fun bestMove(fen: String, moveTimeMs: Int = 900): String {
        ensureStarted()
        send("position fen $fen")
        send("go movetime $moveTimeMs")
        while (true) {
            val line = reader?.readLine() ?: throw IllegalStateException("Stockfish завершил работу")
            if (line.startsWith("bestmove ")) {
                val move = line.substringAfter("bestmove ").substringBefore(' ').trim()
                if (move.isBlank() || move == "0000") throw IllegalStateException("Для позиции нет допустимого хода")
                return move
            }
        }
    }

    private fun ensureStarted() {
        if (process?.isAlive == true) return
        closeProcess()

        // Android extracts packaged jniLibs into nativeLibraryDir with executable
        // permissions. Executing a copied asset from app data can be denied by SELinux.
        val engineFile = File(context.applicationInfo.nativeLibraryDir, "libstockfish.so")
        if (!engineFile.isFile || !engineFile.canExecute()) {
            throw IllegalStateException(
                "Stockfish binary is missing or not executable: ${engineFile.absolutePath}"
            )
        }

        val started = ProcessBuilder(engineFile.absolutePath)
            .directory(context.filesDir)
            .redirectErrorStream(true)
            .start()
        process = started
        writer = BufferedWriter(OutputStreamWriter(started.outputStream))
        reader = BufferedReader(InputStreamReader(started.inputStream))

        send("uci")
        readUntil("uciok")
        send("setoption name Threads value 2")
        send("setoption name Hash value 96")
        send("isready")
        readUntil("readyok")
    }

    private fun send(command: String) {
        val out = writer ?: throw IllegalStateException("UCI input is unavailable")
        out.write(command)
        out.newLine()
        out.flush()
    }

    private fun readUntil(expected: String) {
        while (true) {
            val line = reader?.readLine() ?: throw IllegalStateException("Stockfish не ответил на $expected")
            if (line.trim() == expected) return
        }
    }

    @Synchronized
    private fun closeProcess() {
        runCatching { writer?.apply { write("quit"); newLine(); flush() } }
        runCatching { process?.destroy() }
        process = null
        writer = null
        reader = null
    }

    @Synchronized
    override fun close() = closeProcess()
}
