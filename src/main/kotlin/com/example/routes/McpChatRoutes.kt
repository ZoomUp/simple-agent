package com.example.routes

import com.example.agent.*
import io.ktor.server.application.*
import io.ktor.server.request.*
import io.ktor.server.response.*
import io.ktor.server.routing.*

fun Route.mcpChatRoutes(openAiClient: OpenAiClient) {

    post("/chat_mcp") {
        val req = call.receive<ChatRequest>()
        val userText = req.message.trim().ifBlank { "Сделай сводку на ближайшие 60 мин." }

        val nowUtc = java.time.Instant.now().toString()
        val userTz  = java.time.ZoneId.of(System.getenv("USER_TZ") ?: "Europe/Moscow") // ← поставь свою TZ
        val nowLocal = java.time.ZonedDateTime.now(userTz).toString()

        val system = """
        Ты ассистент планировщика.
        Текущее время (UTC): $nowUtc
        Локальное время пользователя ($userTz): $nowLocal
        Всегда интерпретируй относительные даты/время (типа "через 20 минут", "завтра в 9:30")
        относительно локального времени пользователя ($userTz), затем конвертируй в ISO-8601 UTC (например 2025-10-15T14:30:00Z).
        Если просят добавить напоминание — используй `reminder.add`, сводка — `reminder.summary`, список — `reminder.list`, завершение — `reminder.done`.
        Отвечай коротко, без внутренних подробностей.
    """.trimIndent()

        val messages = listOf(
            ResponseMessage(role = "system", content = listOf(MessageContent(text = system))),
            ResponseMessage(role = "user", content = listOf(MessageContent(text = userText)))
        )

        val reply = openAiClient.generateReplyViaMcp(
            messages = messages,
            mcpServerUrl = System.getenv("MCP_SERVER_URL") ?: "https://164.90.210.68.sslip.io/mcp",
            mcpLabel = "reminders",
            allowedTools = listOf("reminder.add","reminder.summary","reminder.list","reminder.done") // ← LLM сам выберет
        ).ifBlank { "Не удалось получить ответ." }

        call.respond(ChatResponse(reply = reply))
    }

    post("/reminders/add") {
        val req = call.receive<AddReminderRequest>()
        val messages = listOf(
            ResponseMessage("system", listOf(MessageContent(text = "Отвечай кратко."))),
            ResponseMessage("user", listOf(
                MessageContent(text = """Добавь напоминание: "${req.text}" на ${req.at}. Верни подтверждение текстом.""")
            ))
        )
        val reply = openAiClient.generateReplyViaMcp(
            messages = messages,
            mcpServerUrl = System.getenv("MCP_SERVER_URL") ?: "https://164.90.210.68.sslip.io/mcp",
            mcpLabel = "reminders",
            allowedTools = listOf("reminder.add")
        ).ifBlank { "Не удалось добавить напоминание." }
        call.respond(ChatResponse(reply = reply))
    }

    get("/reminders/summary") {
        val minutes = call.request.queryParameters["window"]?.toIntOrNull() ?: 60
        val messages = listOf(
            ResponseMessage("system", listOf(MessageContent(text = "Отвечай кратко."))),
            ResponseMessage("user", listOf(
                MessageContent(text = "Сделай сводку напоминаний на ближайшие $minutes минут и верни текстом.")
            ))
        )
        val reply = openAiClient.generateReplyViaMcp(
            messages = messages,
            mcpServerUrl = System.getenv("MCP_SERVER_URL") ?: "https://164.90.210.68.sslip.io/mcp",
            mcpLabel = "reminders",
            allowedTools = listOf("reminder.summary")
        ).ifBlank { "Сводка пуста или произошла ошибка." }
        call.respond(ChatResponse(reply = reply))
    }

    // GET /reminders/list?done=false
    get("/reminders/list") {
        val done = call.request.queryParameters["done"]?.toBooleanStrictOrNull()
        val prompt = if (done == true) {
            "Покажи список выполненных напоминаний и верни текстом."
        } else if (done == false) {
            "Покажи список невыполненных напоминаний и верни текстом."
        } else {
            "Покажи весь список напоминаний и верни текстом."
        }
        val messages = listOf(
            ResponseMessage("system", listOf(MessageContent(text = "Отвечай списком, кратко."))),
            ResponseMessage("user",   listOf(MessageContent(text = prompt)))
        )
        val reply = openAiClient.generateReplyViaMcp(
            messages = messages,
            mcpServerUrl = System.getenv("MCP_SERVER_URL") ?: "https://164.90.210.68.sslip.io/mcp",
            mcpLabel = "reminders",
            allowedTools = listOf("reminder.list")
        )
        call.respond(ChatResponse(reply = reply.ifBlank { "Пусто" }))
    }

// GET /reminders/done?id=...
    get("/reminders/done") {
        val id = call.request.queryParameters["id"].orEmpty()
        if (id.isBlank()) { call.respond(ChatResponse("Нужен id")); return@get }
        val messages = listOf(
            ResponseMessage("system", listOf(MessageContent(text = "Отвечай коротко."))),
            ResponseMessage("user",   listOf(MessageContent(text = "Отметь выполненным напоминание с id=" + id + " и верни подтверждение.")))
        )
        val reply = openAiClient.generateReplyViaMcp(
            messages = messages,
            mcpServerUrl = System.getenv("MCP_SERVER_URL") ?: "https://164.90.210.68.sslip.io/mcp",
            mcpLabel = "reminders",
            allowedTools = listOf("reminder.done")
        )
        call.respond(ChatResponse(reply = reply.ifBlank { "Не удалось отметить выполненным." }))
    }

}
