package com.example.routes

import com.example.agent.*
import io.ktor.server.application.*
import io.ktor.server.request.*
import io.ktor.server.response.*
import io.ktor.server.routing.*

fun Route.mcpChatRoutes(openAiClient: OpenAiClient) {

    post("/chat_mcp") {
        val req = call.receive<ChatRequest>()
        val userText = req.message.trim().ifBlank { "Сколько открытых задач в tasks.md? Верни только число." }

        val messages = listOf(
            ResponseMessage(
                role = "system",
                content = listOf(
                    MessageContent(
                        text = """
                            Отвечай кратко и по делу. 
                            Если спрашивают про открытые задачи, используй подключённый MCP-инструмент `tasks.count_open`
                            и верни итог. Если это уместно — верни только число.
                        """.trimIndent()
                    )
                )
            ),
            ResponseMessage(role = "user", content = listOf(MessageContent(text = userText)))
        )

        val reply = openAiClient.generateReplyViaMcp(
            messages = messages,
            mcpServerUrl = "https://164.90.210.68.sslip.io/mcp",
            mcpLabel = "tasks",
            allowedTools = listOf("tasks.count_open")
        ).ifBlank { "Не удалось получить ответ." }

        call.respond(ChatResponse(reply = reply))
    }
}
