package com.example.mcp

import kotlinx.serialization.json.*
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.PrintWriter
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Простейший MCP STDIO клиент: отправляет initialize -> tools/list.
 * ВНИМАНИЕ: сделан максимально просто для демо (блокирующий).
 */
class McpClient(
    private val command: String,
    private val args: List<String> = emptyList(),
    private val startTimeoutMs: Long = 10_000,
    private val callTimeoutMs: Long = 10_000,
) : AutoCloseable {

    private val process: Process
    private val input: BufferedReader   // stdout сервера
    private val output: PrintWriter     // stdin сервера

    init {
        val pb = ProcessBuilder(listOf(command) + args)
            .redirectErrorStream(false) // stderr читаем отдельно
        process = pb.start()

        // Читаем stderr в отдельном потоке, чтобы не забить буфер
        val errReader = BufferedReader(InputStreamReader(process.errorStream))
        val errPump = Executors.newSingleThreadExecutor()
        errPump.submit {
            var line: String?
            while (true) {
                line = errReader.readLine() ?: break
                println("MCP[stderr]: $line")
            }
        }
        errPump.shutdown()

        input = BufferedReader(InputStreamReader(process.inputStream))
        output = PrintWriter(process.outputStream, true /*autoFlush*/)

        println("MCP: started: $command ${args.joinToString(" ")} (pid=${process.pid()})")

        val initReq = jsonRpc(
            "initialize",
            buildJsonObject {
                put("protocolVersion", JsonPrimitive("2024-11-05"))
                putJsonObject("clientInfo") {
                    put("name", JsonPrimitive("simple-agent"))
                    put("version", JsonPrimitive("0.1.0"))
                }
                // ОБЯЗАТЕЛЬНО: заявляем возможности клиента
                putJsonObject("capabilities") {
                    // можно оставить пусто; позже добавишь sampling/prompts/etc
                }
            },
            id = 1
        )

        send(initReq)
        readResponseOrThrow(1, startTimeoutMs) // дождаться initialize.result
    }

    /** Запрашиваем список tools */
    fun listTools(): JsonElement {
        val req = jsonRpc("tools/list", buildJsonObject { }, id = 2)
        send(req)
        return readResponseOrThrow(2, callTimeoutMs)
            .jsonObject["result"]
            ?: JsonNull
    }

    private fun send(obj: JsonObject) {
        val line = Json.encodeToString(JsonObject.serializer(), obj)
        output.println(line)
        // MCP по stdio — NDJSON (по строке на объект)
    }

    private fun readResponseOrThrow(expectedId: Int, timeoutMs: Long): JsonObject {
        val start = System.nanoTime()
        val timeoutNs = TimeUnit.MILLISECONDS.toNanos(timeoutMs)

        while (true) {
            if (!process.isAlive) {
                throw IllegalStateException("MCP process exited code=${process.exitValue()}")
            }
            // таймаут
            if (System.nanoTime() - start > timeoutNs) {
                throw IllegalStateException("MCP read timeout for id=$expectedId")
            }

            val line = input.readLine() ?: continue
            // сервер иногда пишет служебные строки; фильтруем не-JSON
            val parsed = try {
                Json.parseToJsonElement(line)
            } catch (_: Exception) {
                // Это диагностическая строка, пропустим
                continue
            }

            val obj = parsed.jsonObject
            val id = obj["id"]?.jsonPrimitive?.intOrNull
            if (id == expectedId) {
                obj["error"]?.let { throw IllegalStateException("MCP error: $it") }
                return obj
            }
            // другие нотификации игнорируем
        }
    }

    private fun jsonRpc(method: String, params: JsonObject, id: Int): JsonObject =
        buildJsonObject {
            put("jsonrpc", JsonPrimitive("2.0"))
            put("id", JsonPrimitive(id))
            put("method", JsonPrimitive(method))
            put("params", params)
        }

    override fun close() {
        try {
            output.close()
            input.close()
        } catch (_: Exception) { }
        if (process.isAlive) {
            process.destroy()
            if (!process.waitFor(500, TimeUnit.MILLISECONDS)) {
                process.destroyForcibly()
            }
        }
    }
}
