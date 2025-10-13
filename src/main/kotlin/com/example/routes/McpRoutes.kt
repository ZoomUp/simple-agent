package com.example.routes

import com.example.mcp.McpClient
import io.ktor.server.application.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import java.nio.file.Paths

fun Route.mcpRoutes() {

    // server-everything (echo/add/printEnv и т.д.)
    get("/mcp/everything/tools") {
        McpClient(
            command = "npx",
            args = listOf("-y", "@modelcontextprotocol/server-everything")
            // roots по умолчанию = текущая папка; можно задать явно через параметр roots=
        ).use { client ->
            val tools: JsonElement = client.listTools()
            call.respondText(
                Json { prettyPrint = true }.encodeToString(JsonElement.serializer(), tools),
                contentType = io.ktor.http.ContentType.Application.Json
            )
        }
    }

    // filesystem-сервер (корень — ваш проект)
    get("/mcp/fs/tools") {
        val projectRoot = Paths.get(".").toAbsolutePath().normalize().toString()
        McpClient(
            command = "npx",
            args = listOf("-y", "@modelcontextprotocol/server-filesystem", projectRoot)
        ).use { client ->
            val tools: JsonElement = client.listTools()
            call.respondText(
                Json { prettyPrint = true }.encodeToString(JsonElement.serializer(), tools),
                contentType = io.ktor.http.ContentType.Application.Json
            )
        }
    }
}
