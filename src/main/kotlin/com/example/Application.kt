package com.example

import com.example.agent.ChatResponse
import com.example.agent.MessageContent
import com.example.agent.OpenAiClient
import com.example.agent.ResponseMessage
import com.example.routes.chatRoutes
import com.example.routes.mcpRoutes
import com.example.routes.mcpChatRoutes
import io.ktor.client.*
import io.ktor.client.engine.apache.*
import io.ktor.client.plugins.contentnegotiation.*
import io.ktor.serialization.kotlinx.json.*
import io.ktor.server.application.*
import io.ktor.server.engine.*
import io.ktor.server.http.content.*
import io.ktor.server.netty.*
import io.ktor.server.plugins.callloging.*
import io.ktor.server.response.respond
import io.ktor.server.routing.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import org.slf4j.LoggerFactory
import java.util.concurrent.atomic.AtomicReference
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation as ServerContentNegotiation

fun main() {
    val port = System.getenv("PORT")?.toIntOrNull() ?: 8080
    val logger = LoggerFactory.getLogger("AgentApplication")
    logger.info("Starting server on port {}", port)

    embeddedServer(Netty, port = port) {
        module()
    }.start(wait = true)
}

fun Application.module() {
    val logger = LoggerFactory.getLogger("AgentModule")
    val apiKey = System.getenv("OPENAI_API_KEY")
        ?: throw IllegalStateException("OPENAI_API_KEY environment variable is not set")
    val model = System.getenv("OPENAI_MODEL") ?: "gpt-4.1"
    val mcpUrl = System.getenv("MCP_SERVER_URL")
        ?: throw IllegalStateException("MCP_SERVER_URL environment variable is not set")

    val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    val httpClient = HttpClient(Apache) {
        install(ContentNegotiation) { json(json) }
        engine {
            connectTimeout = 15_000
            socketTimeout = 60_000
            connectionRequestTimeout = 15_000
            customizeClient { setMaxConnTotal(100); setMaxConnPerRoute(20) }
        }
        install(io.ktor.client.plugins.HttpTimeout) {
            requestTimeoutMillis = 60_000
            connectTimeoutMillis = 15_000
            socketTimeoutMillis = 60_000
        }
    }
    environment.monitor.subscribe(ApplicationStopped) { httpClient.close() }

    val openAiClient = OpenAiClient(httpClient, apiKey, model, json)

    install(ServerContentNegotiation) { json(json) }
    install(CallLogging)

    // храним «последнюю сводку» в памяти
    val lastDigest = AtomicReference("Пока сводок нет. Сервис только запущен.")

    routing {
        staticResources("/", "static")
        chatRoutes(openAiClient)
        mcpRoutes()
        mcpChatRoutes(openAiClient)

        // отдать последнюю авто-сводку (UI будет читать)
        get("/reminders/last") {
            call.respond(ChatResponse(reply = lastDigest.get()))
        }

        // разовая ручка «сводка сейчас» (по желанию)
        get("/reminders/summary") {
            val minutes = call.request.queryParameters["window"]?.toIntOrNull() ?: 60
            val summary = requestSummary(openAiClient, mcpUrl, minutes)
            call.respond(ChatResponse(reply = summary))
        }
    }

    // === Планировщик: раз в N секунд делает «сводку + список» ===
    val schedLog = LoggerFactory.getLogger("ReminderScheduler")
    environment.monitor.subscribe(ApplicationStarted) {
        val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        scope.launch {
            // период в секундах. Для теста можно 30; по умолчанию 60.
            val periodSec = (System.getenv("REMINDER_PERIOD_SEC")?.toLongOrNull() ?: 20L)
            val windowMin = (System.getenv("REMINDER_WINDOW_MIN")?.toIntOrNull() ?: 60)

            while (isActive) {
                try {
                    // 1) сводка
                    val summary = requestSummary(openAiClient, mcpUrl, windowMin)
                    // 2) список невыполненных (done=false)
                    val listText = requestList(openAiClient, mcpUrl)

                    val combined = buildString {
                        appendLine(summary.trim())
                        appendLine()
                        appendLine("Список невыполненных:")
                        appendLine(listText.ifBlank { "Пусто" })
                    }.trim()

                    lastDigest.set(combined)
                    schedLog.info("🔔 Reminder digest:\n$combined")
                } catch (e: Exception) {
                    val msg = "Сводка недоступна: ${e.message}"
                    lastDigest.set(msg)
                    schedLog.warn(msg)
                }
                delay(periodSec * 1000)
            }
        }
    }

    logger.info("Agent module initialized with model {}", model)
}

/** Вспомогалка: попросить LLM вызвать reminder.summary(windowMinutes) и вернуть чистый текст */
private suspend fun requestSummary(
    openAiClient: OpenAiClient,
    mcpUrl: String,
    windowMinutes: Int
): String {
    val msgs = listOf(
        ResponseMessage("system", listOf(MessageContent(text = "Отвечай кратко, одним текстом."))),
        ResponseMessage("user", listOf(MessageContent(text = "Сделай сводку напоминаний на ближайшие $windowMinutes минут и верни текстом.")))
    )
    // Разрешаем только нужный инструмент
    return openAiClient.generateReplyViaMcp(
        messages = msgs,
        mcpServerUrl = mcpUrl,
        mcpLabel = "reminders",
        allowedTools = listOf("reminder.summary")
    ).ifBlank { "Сводка пуста." }
}

/** Вспомогалка: попросить LLM вызвать reminder.list(done=false) */
private suspend fun requestList(
    openAiClient: OpenAiClient,
    mcpUrl: String
): String {
    val msgs = listOf(
        ResponseMessage("system", listOf(MessageContent(text = "Отвечай кратко, списком."))),
        ResponseMessage("user", listOf(MessageContent(text = "Покажи список невыполненных напоминаний и верни текстом.")))
    )
    return openAiClient.generateReplyViaMcp(
        messages = msgs,
        mcpServerUrl = mcpUrl,
        mcpLabel = "reminders",
        allowedTools = listOf("reminder.list")
    ).ifBlank { "Пусто" }
}
