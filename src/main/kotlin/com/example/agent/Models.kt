package com.example.agent

import kotlinx.serialization.Serializable

@Serializable
data class MessageContent(
    val type: String = "input_text",
    val text: String
)

@Serializable
data class ResponseMessage(
    val role: String,
    val content: List<MessageContent>
)

@Serializable
data class McpTool(
    val type: String = "mcp",
    val server_label: String,
    val server_url: String,
    val allowed_tools: List<String>? = null,
    val require_approval: String? = "never",
    val headers: Map<String, String>? = null
)

@Serializable
data class FirstResponseRequest(
    val model: String,
    val input: List<ResponseMessage>,
    val tools: List<McpTool>? = null
)

@Serializable
data class ChatRequest(val message: String)

@Serializable
data class ChatResponse(val reply: String)

@Serializable
data class ErrorResponse(val error: String)

@Serializable
data class AddReminderRequest(val text: String, val at: String)
