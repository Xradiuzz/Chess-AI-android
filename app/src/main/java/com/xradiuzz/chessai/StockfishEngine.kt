package com.xradiuzz.chessai

import android.content.Context
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.File
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** Local Stockfish UCI process. All calls are serialized on the caller's worker thread. */
class StockfishEngine(private val context: Context) : AutoCloseable {
    private var process: Process? = null
    private var writer: BufferedWriter? = null
    private var outputLines: LinkedBlockingQueue<String>? = null

    @Synchronized
    fun bestMove(fen: String, moveTimeMs: Int = 900): String {
        ensureStarted()
        send("position fen $fen")
        send("go movetime $moveTimeMs")

        val timeoutMs = moveTimeMs.toLong() + 15_000L
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        while (true) {
            val remaining = deadline - System.nanoTime()
            if (remaining <= 0L) {
                closeProcess()
                throw IllegalStateException("Stockfish timeout: bestmove не получен за ${timeoutMs} мс")
            }
            val line = outputLines?.poll(remaining, TimeUnit.NANOSECONDS)
                ?: run {
                    val running = process?.isAlive == true
                    val exit = if (!running) runCatching { process?.exitValue() }.getOrNull() else null
                    closeProcess()
                    throw IllegalStateException(
                        if (exit != null) "Stockfish завершился с кодом $exit до bestmove"
                        else "Stockfish не ответил на bestmove"
                    )
                }
            if (line.startsWith("bestmove ")) {
                val move = line.substringAfter("bestmove ").substringBefore(' ').trim()
                if (move.isBlank() || move == "0000") {
                    throw IllegalStateException("Для позиции нет допустимого хода")
                }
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
        val lines = LinkedBlockingQueue<String>()
        outputLines = lines
        Thread({
            try {
                BufferedReader(InputStreamReader(started.inputStream)).use { reader ->
                    while (true) {
                        val line = reader.readLine() ?: break
                        lines.offer(line)
                    }
                }
            } catch (error: Exception) {
                lines.offer("info string reader-error: ${error.message}")
            }
        }, "Stockfish-UCI-Reader").apply {
            isDaemon = true
            start()
        }

        send("uci")
        readUntil("uciok", 15_000)
        send("setoption name Threads value 2")
        send("setoption name Hash value 96")
        send("isready")
        readUntil("readyok", 15_000)
    }

    private fun send(command: String) {
        val out = writer ?: throw IllegalStateException("Stockfish UCI input is unavailable")
        out.write(command)
        out.newLine()
        out.flush()
    }

    private fun readUntil(expected: String, timeoutMs: Long) {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        while (true) {
            val remaining = deadline - System.nanoTime()
            if (remaining <= 0L) {
                closeProcess()
                throw IllegalStateException("Stockfish startup timeout: не получен $expected")
            }
            val line = outputLines?.poll(remaining, TimeUnit.NANOSECONDS)
                ?: run {
                    val exit = runCatching { process?.exitValue() }.getOrNull()
                    closeProcess()
                    throw IllegalStateException(
                        if (exit != null) "Stockfish завершился с кодом $exit до $expected"
                        else "Stockfish не ответил на $expected"
                    )
                }
            if (line.trim() == expected) return
        }
    }

    @Synchronized
    private fun closeProcess() {
        runCatching { writer?.apply { write("quit"); newLine(); flush() } }
        runCatching { process?.destroy() }
        process = null
        writer = null
        outputLines = null
    }

    @Synchronized
    override fun close() = closeProcess()
}
