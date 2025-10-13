package com.example.routes

import com.example.mcp.McpClient
import io.ktor.server.application.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import java.nio.file.Paths

fun Route.mcpRoutes() {
    get("/mcp/tools") {
        val projectRoot = Paths.get(".").toAbsolutePath().normalize().toString()

        McpClient(
            command = "npx",
            args = listOf(
                "-y",
                "@modelcontextprotocol/server-filesystem",
                projectRoot              // ← просто путь, позиционно
            ),
            startTimeoutMs = 15_000,
            callTimeoutMs = 10_000
        ).use { client ->
            val result = client.listTools()
            call.respondText(
                Json { prettyPrint = true }.encodeToString(JsonElement.serializer(), result),
                contentType = io.ktor.http.ContentType.Application.Json
            )
        }
    }
}

