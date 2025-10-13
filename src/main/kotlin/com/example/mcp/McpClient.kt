package com.example.mcp

import kotlinx.serialization.json.*
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.PrintWriter
import java.nio.file.Paths
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * STDIO MCP-клиент:
 *  - стартует подпроцесс (Node MCP-сервер)
 *  - делает initialize (advertise capabilities)
 *  - умеет ОТВЕЧАТЬ на входящие запросы (roots/list и т.п.)
 *  - затем можно слать исходящие (tools/list и др.)
 *
 * NB: MCP по STDIO = NDJSON (каждая JSON-строка — отдельное сообщение).
 */
class McpClient(
    private val command: String,
    private val args: List<String> = emptyList(),
    private val startTimeoutMs: Long = 10_000,
    private val callTimeoutMs: Long = 10_000,
    // какие корни мы отдадим серверу по запросу roots/list
    private val roots: List<Root> = listOf(Root.fromCwd("project"))
) : AutoCloseable {

    data class Root(val uri: String, val name: String?) {
        companion object {
            fun fromCwd(name: String? = null): Root {
                val uri = Paths.get(".").toAbsolutePath().normalize().toUri().toString()
                return Root(uri = uri, name = name)
            }
        }
        fun toJson(): JsonObject = buildJsonObject {
            put("uri", JsonPrimitive(uri))
            if (!name.isNullOrBlank()) put("name", JsonPrimitive(name))
        }
    }

    private val process: Process
    private val input: BufferedReader    // stdout сервера
    private val output: PrintWriter      // stdin сервера

    init {
        val pb = ProcessBuilder(listOf(command) + args).redirectErrorStream(false)
        process = pb.start()

        // не даём stderr забить буфер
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
        output = PrintWriter(process.outputStream, true)

        println("MCP started: $command ${args.joinToString(" ")} (pid=${process.pid()})")

        // --- initialize ---
        val initReq = buildJsonObject {
            put("jsonrpc", JsonPrimitive("2.0"))
            put("id", JsonPrimitive(1))
            put("method", JsonPrimitive("initialize"))
            putJsonObject("params") {
                // актуальная версия на момент написания
                put("protocolVersion", JsonPrimitive("2024-11-05"))
                putJsonObject("clientInfo") {
                    put("name", JsonPrimitive("simple-agent"))
                    put("version", JsonPrimitive("0.1.0"))
                }
                // объявляем клиентские возможности; roots — важно
                putJsonObject("capabilities") {
                    putJsonObject("roots") { /* можно оставить пусто */ }
                }
            }
        }

        send(initReq)
        // ждём успешный ответ на initialize
        // ждём успешный initialize
        readUntilResponse(idWanted = "1", timeoutMs = startTimeoutMs)

        // MCP: клиент должен уведомить, что готов
        val initialized = buildJsonObject {
            put("jsonrpc", JsonPrimitive("2.0"))
            put("method", JsonPrimitive("notifications/initialized"))
            putJsonObject("params") {}     // пустые параметры
        }
        // уведомление без id
        send(initialized)

    }

    /** Запросить у сервера список инструментов */
    fun listTools(): JsonElement {
        val req = buildJsonObject {
            put("jsonrpc", JsonPrimitive("2.0"))
            put("id", JsonPrimitive(2))
            put("method", JsonPrimitive("tools/list"))
            putJsonObject("params") {}
        }
        send(req)

        val resp = readUntilResponse(idWanted = "2", timeoutMs = callTimeoutMs)
        return resp.jsonObject["result"] ?: JsonNull
    }

    // ---------- внутренности ----------

    /** Универсальный цикл чтения, который также обрабатывает входящие запросы от сервера. */
    private fun readUntilResponse(idWanted: String, timeoutMs: Long): JsonObject {
        val start = System.nanoTime()
        val limit = TimeUnit.MILLISECONDS.toNanos(timeoutMs)

        while (true) {
            if (!process.isAlive) {
                throw IllegalStateException("MCP process exited code=${process.exitValue()}")
            }
            if (System.nanoTime() - start > limit) {
                throw IllegalStateException("MCP read timeout waiting id=$idWanted")
            }

            val line = input.readLine() ?: continue
            val parsed = try { Json.parseToJsonElement(line) } catch (_: Exception) { continue }
            if (parsed !is JsonObject) continue

            // Входящий запрос от сервера?
            val maybeMethod = parsed["method"]?.jsonPrimitive?.contentOrNull
            val maybeIdElem = parsed["id"]

            if (maybeMethod != null && maybeIdElem != null) {
                handleServerRequest(maybeMethod, maybeIdElem, parsed["params"] ?: JsonObject(emptyMap()))
                continue
            }

            // Ответ на наш запрос?
            val idStr = idToString(parsed["id"])
            if (idStr == idWanted) {
                parsed["error"]?.let { throw IllegalStateException("MCP error: $it") }
                return parsed
            }

            // Нотификация — игнорируем
        }
    }

    /** Ответить на запрос сервера (server -> client). Сейчас поддерживаем roots/list. */
    private fun handleServerRequest(method: String, idElem: JsonElement, params: JsonElement) {
        when (method) {
            "roots/list" -> {
                val result = buildJsonObject {
                    putJsonArray("roots") {
                        roots.forEach { add(it.toJson()) }
                    }
                }
                val resp = buildJsonObject {
                    put("jsonrpc", JsonPrimitive("2.0"))
                    put("id", idElem)            // важно: отзеркалить тип id (число/строка)
                    put("result", result)
                }
                send(resp)
            }

            // Можно добавлять и прочие методы по мере необходимости.
            // ИМХО для server-everything на старте хватает roots/list.

            else -> {
                // Вежливо сообщим, что метод нам неизвестен
                val err = buildJsonObject {
                    put("code", JsonPrimitive(-32601)) // Method not found
                    put("message", JsonPrimitive("Client does not implement '$method'"))
                }
                val resp = buildJsonObject {
                    put("jsonrpc", JsonPrimitive("2.0"))
                    put("id", idElem)
                    put("error", err)
                }
                send(resp)
            }
        }
    }

    private fun idToString(elem: JsonElement?): String? {
        val p = elem as? JsonPrimitive ?: return null
        return if (p.isString) p.content else p.longOrNull?.toString()
    }

    private fun send(obj: JsonObject) {
        output.println(Json.encodeToString(JsonObject.serializer(), obj))
    }

    override fun close() {
        try { output.close(); input.close() } catch (_: Exception) {}
        if (process.isAlive) {
            process.destroy()
            if (!process.waitFor(500, TimeUnit.MILLISECONDS)) process.destroyForcibly()
        }
    }
}
