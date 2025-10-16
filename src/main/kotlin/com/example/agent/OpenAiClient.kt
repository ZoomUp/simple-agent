package com.example.agent

import io.ktor.client.*
import io.ktor.client.request.*
import io.ktor.client.statement.*
import io.ktor.http.*
import kotlinx.coroutines.delay
import kotlinx.serialization.json.*
import org.slf4j.LoggerFactory

private const val RESPONSES_URL = "https://api.openai.com/v1/responses"

class OpenAiClient(
    private val httpClient: HttpClient,
    private val apiKey: String,
    private val model: String,
    private val json: Json
) {
    private val logger = LoggerFactory.getLogger(OpenAiClient::class.java)

    suspend fun generateReply(messages: List<ResponseMessage>): String {
        val requestBody = FirstResponseRequest(model = model, input = messages)
        logger.info("Sending chat request to OpenAI with {} messages", messages.size)
        val responseText = httpClient.post(RESPONSES_URL) {
            contentType(ContentType.Application.Json)
            headers { append(HttpHeaders.Authorization, "Bearer $apiKey") }
            setBody(requestBody)
        }.bodyAsText()
        logger.debug("Chat response raw payload: {}", responseText)
        return parseResponse(responseText)
    }

    suspend fun generateReplyViaMcp(
        messages: List<ResponseMessage>,
        mcpServerUrl: String,
        mcpLabel: String,
        allowedTools: List<String>
    ): String {
        val req = FirstResponseRequest(
            model = model,
            input = messages,
            tools = listOf(
                McpTool(
                    server_label = mcpLabel,
                    server_url = mcpServerUrl,   // тут даём рабочий SSE-URL или базовый URL из env
                    allowed_tools = allowedTools,
                    require_approval = "never",
                    headers = null               // если MCP приватный: mapOf("Authorization" to "Bearer $TOKEN")
                )
            )
        )

        val r1 = callOnce(req)
        if (r1.second == null) return r1.first

        logger.warn("MCP 424 caught — retrying once after short backoff…")
        delay(300)

        val r2 = callOnce(req)
        if (r2.second == null) return r2.first

        logger.error("Retry after 424 failed: {}", r2.second?.message)
        return "Не удалось связаться с MCP-инструментами (ошибка соединения). Попробуйте ещё раз."
    }

    /** Разовый вызов OpenAI Responses. Возвращает Pair<текст, ошибка> */
    private suspend fun callOnce(body: FirstResponseRequest): Pair<String, Throwable?> {
        return try {
            val responseText = httpClient.post(RESPONSES_URL) {
                contentType(ContentType.Application.Json)
                headers { append(HttpHeaders.Authorization, "Bearer $apiKey") }
                setBody(body)
            }.bodyAsText()
            logger.debug("Chat+MCP raw payload: {}", responseText)

            // безопасная обработка error == null
            val rootEl = json.parseToJsonElement(responseText)
            val root = rootEl.jsonObject
            val errEl = root["error"]
            if (errEl != null && errEl !is JsonNull) {
                val msg = errEl.jsonObject["message"]?.jsonPrimitive?.content ?: "unknown"
                return "" to RuntimeException(msg)
            }

            parseResponse(responseText) to null
        } catch (t: Throwable) {
            "" to t
        }
    }

    private fun parseResponse(raw: String): String {
        val root = json.parseToJsonElement(raw).jsonObject
        val responseId = root["id"]?.jsonPrimitive?.content ?: "unknown"
        val output = root["output"]?.jsonArray ?: JsonArray(emptyList())

        val texts = mutableListOf<String>()
        for (element in output) collectTextFromOutput(element, texts)
        if (texts.isEmpty()) root["output_text"]?.jsonPrimitive?.contentOrNull()?.let { texts.add(it) }

        val messageText = texts.joinToString("\n").trim()
        logger.info("Parsed response {} with text length {}", responseId, messageText.length)
        return messageText
    }

    private fun collectTextFromOutput(element: JsonElement, texts: MutableList<String>) {
        val obj = element.jsonObject
        val contentArray = obj["content"]?.jsonArray ?: return
        for (contentElement in contentArray) {
            val contentObj = contentElement.jsonObject
            if (contentObj["type"]?.jsonPrimitive?.content in listOf("output_text", "text")) {
                contentObj["text"]?.jsonPrimitive?.contentOrNull()?.let { texts.add(it) }
            }
        }
    }
}

/** Маленький хелпер, которого не хватало. */
private fun JsonPrimitive?.contentOrNull(): String? =
    this?.let { p ->
        when {
            p.isString -> p.content
            p.booleanOrNull != null -> p.booleanOrNull.toString()
            p.longOrNull != null -> p.longOrNull.toString()
            p.doubleOrNull != null -> p.doubleOrNull.toString()
            else -> null
        }
    }
