package com.example.routes

import com.example.agent.ChatResponse
import com.example.agent.OpenAiClient
import com.example.agent.ResponseMessage
import com.example.agent.MessageContent
import io.ktor.http.*
import io.ktor.server.application.*
import io.ktor.server.response.*
import io.ktor.server.routing.*

/**
 * Пайплайн для комментариев (без сохранения на диск):
 * 1) comments.list_unprocessed -> берём ПЕРВУЮ дату
 * 2) comments.read_day         -> читаем отзывы этого дня
 * 3) модель делает краткий summary (плюсы/минусы)
 * 4) Возвращаем короткий итог одной строкой
 */
fun Route.pipelineRoutes(openAiClient: OpenAiClient) {

    post("/pipeline/comments/run-next") {
        val mcpUrl = System.getenv("MCP_SERVER_URL")
            ?: "https://decisive-jade-peafowl.fastmcp.app/mcp" // рабочий SSE-URL

        val system = """
            Ты — пайплайн-ассистент. Используй ТОЛЬКО MCP-инструменты:
            - comments.list_unprocessed({commentsDir:"comments", summaryDir:"summary"})
            - comments.read_day({date:"YYYY-MM-DD", dir:"comments"})

            Алгоритм:
            1) Вызови comments.list_unprocessed. Если dates пуст — ответь одной строкой "Новых дней нет." и завершай.
            2) Возьми dates[0] как <date>.
            3) Вызови comments.read_day для <date>. Ответ в content[0].text — это JSON {valid[], count, avg}.
            4) Составь краткий дайджест одной строкой:
               "Дайджест за <date>: <count> отзывов, средняя <avg округлённая до 2 знаков>. 
               Плюсы: <до 2 коротких>. Минусы: <до 2 коротких>."
            НЕ выводи промежуточные структуры.
        """.trimIndent()

        val messages = listOf(
            ResponseMessage("system", listOf(MessageContent(text = system))),
            ResponseMessage("user", listOf(MessageContent(text = "Запусти пайплайн по следующему новому дню.")))
        )

        val reply = openAiClient.generateReplyViaMcp(
            messages = messages,
            mcpServerUrl = mcpUrl,
            mcpLabel = "comments",
            allowedTools = listOf("comments.list_unprocessed", "comments.read_day")
        ).ifBlank { "Пустой ответ от модели." }

        call.respond(ChatResponse(reply = reply))
    }

    get("/pipeline/comments/run-day/{date}") {
        val date = call.parameters["date"] ?: return@get call.respond(HttpStatusCode.BadRequest, "date required")
        val mcpUrl = System.getenv("MCP_SERVER_URL")
            ?: "https://decisive-jade-peafowl.fastmcp.app/mcp"

        val system = """
            Ты — пайплайн-ассистент для конкретного дня "<$date>".
            Используй MCP инструменты:
            - comments.read_day

            Алгоритм:
            1) Вызови comments.read_day({date:"$date", dir:"comments"}).
            2) Составь краткий дайджест одной строкой как в основном пайплайне.
        """.trimIndent()

        val messages = listOf(
            ResponseMessage("system", listOf(MessageContent(text = system))),
            ResponseMessage("user", listOf(MessageContent(text = "Собери дайджест за указанный день.")))
        )

        val reply = openAiClient.generateReplyViaMcp(
            messages = messages,
            mcpServerUrl = mcpUrl,
            mcpLabel = "comments",
            allowedTools = listOf("comments.read_day")
        ).ifBlank { "Пустой ответ от модели." }

        call.respond(ChatResponse(reply = reply))
    }
}
