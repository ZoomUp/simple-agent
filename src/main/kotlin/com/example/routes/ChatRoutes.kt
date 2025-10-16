package com.example.routes

import com.example.agent.*
import io.ktor.http.*
import io.ktor.server.application.*
import io.ktor.server.request.*
import io.ktor.server.response.*
import io.ktor.server.routing.*

fun Route.chatRoutes(openAiClient: OpenAiClient) {

    post("/chat") {
        val req = call.receive<ChatRequest>()
        val msg = req.message.trim()
        if (msg.isEmpty()) {
            call.respond(HttpStatusCode.BadRequest, ErrorResponse("Message must not be blank."))
            return@post
        }
        val messages = listOf(
            ResponseMessage("system", listOf(MessageContent(text = "Отвечай кратко и по делу."))),
            ResponseMessage("user", listOf(MessageContent(text = msg)))
        )
        val reply = openAiClient.generateReply(messages).ifBlank { "Извини, не удалось ответить." }
        call.respond(ChatResponse(reply = reply))
    }

    post("/chat_mcp") {
        val req = call.receive<ChatRequest>()
        val msg = req.message.trim().ifBlank { "Скажи, какие есть новые дни и как собрать дайджест." }

        val system = """
            Ты ассистент. Когда уместно — используй MCP-инструменты:
            - comments.list_unprocessed
            - comments.read_day
            Возвращай кратко и по делу; для действий вызывай инструменты.
        """.trimIndent()

        val messages = listOf(
            ResponseMessage("system", listOf(MessageContent(text = system))),
            ResponseMessage("user", listOf(MessageContent(text = msg)))
        )

        val reply = openAiClient.generateReplyViaMcp(
            messages = messages,
            mcpServerUrl = System.getenv("MCP_SERVER_URL") ?: "https://decisive-jade-peafowl.fastmcp.app/mcp",
            mcpLabel = "comments",
            allowedTools = listOf("comments.list_unprocessed","comments.read_day")
        ).ifBlank { "Не удалось получить ответ." }

        call.respond(ChatResponse(reply = reply))
    }
}
