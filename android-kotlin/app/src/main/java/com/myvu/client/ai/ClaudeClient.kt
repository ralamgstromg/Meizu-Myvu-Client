package com.myvu.client.ai

import com.myvu.client.core.LogBus
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.util.Base64

/** Answers via the Claude Messages API with multimodal vision and native tool calling support. */
class ClaudeClient(
    apiKey: String?,
    model: String?,
    systemPrompt: String?
) : AiHttpClient(AiProvider.CLAUDE, apiKey, model, systemPrompt) {

    override fun endpoint(): String = ENDPOINT

    override fun supportsToolCalling(): Boolean = true

    override fun authorize(conn: HttpURLConnection) {
        conn.setRequestProperty("x-api-key", apiKey ?: "")
        conn.setRequestProperty("anthropic-version", API_VERSION)
    }

    @Throws(IOException::class)
    override fun chat(
        messages: List<ChatMessage>,
        tools: List<ToolDefinition>?,
        jsonMode: Boolean,
        customReadTimeoutMs: Int?
    ): ChatCompletionResult {
        if (!isConfigured()) {
            throw IOException("${provider.displayName} is not fully configured")
        }
        val body = try {
            buildChatBody(messages, tools, jsonMode)
        } catch (e: JSONException) {
            throw IOException("Could not build Claude chat request: ${e.message}", e)
        }
        val rawResponse = HttpRetry.execute(provider.displayName) {
            postRaw(body, customReadTimeoutMs)
        }
        return try {
            parseChatCompletion(rawResponse)
        } catch (e: JSONException) {
            throw IOException("Unparseable ${provider.displayName} chat response: ${e.message}", e)
        }
    }

    @Throws(JSONException::class)
    fun buildChatBody(
        messages: List<ChatMessage>,
        tools: List<ToolDefinition>?,
        jsonMode: Boolean = false
    ): String {
        val root = JSONObject()
        root.put("model", model)
        root.put("max_tokens", MAX_TOKENS)

        val explicitSystem = messages
            .filter { it.role.equals("system", ignoreCase = true) }
            .mapNotNull { it.content?.takeIf { c -> c.isNotBlank() } }
            .joinToString("\n\n")
        val resolvedSystem = buildString {
            append(explicitSystem.ifBlank { systemPrompt })
            if (jsonMode && tools.isNullOrEmpty()) {
                append("\n\nRespond ONLY with a valid JSON object matching the requested schema.")
            }
        }
        if (resolvedSystem.isNotBlank()) {
            root.put("system", resolvedSystem)
        }

        val messagesArray = JSONArray()
        val pendingToolResults = mutableListOf<JSONObject>()

        fun flushToolResults() {
            if (pendingToolResults.isEmpty()) return
            val contentArr = JSONArray()
            for (tr in pendingToolResults) {
                contentArr.put(tr)
            }
            messagesArray.put(JSONObject().put("role", "user").put("content", contentArr))
            pendingToolResults.clear()
        }

        for (msg in messages) {
            if (msg.role.equals("system", ignoreCase = true)) continue
            if (msg.role.equals("tool", ignoreCase = true)) {
                pendingToolResults.add(
                    JSONObject()
                        .put("type", "tool_result")
                        .put("tool_use_id", msg.toolCallId ?: "")
                        .put("content", msg.content ?: "")
                )
                continue
            }

            flushToolResults()

            if (msg.role.equals("assistant", ignoreCase = true)) {
                if (!msg.toolCalls.isNullOrEmpty()) {
                    val contentArr = JSONArray()
                    if (!msg.content.isNullOrBlank()) {
                        contentArr.put(JSONObject().put("type", "text").put("text", msg.content))
                    }
                    for (tc in msg.toolCalls) {
                        val inputObj = try {
                            if (tc.argumentsJson.isBlank()) JSONObject() else JSONObject(tc.argumentsJson)
                        } catch (e: JSONException) {
                            LogBus.trace("ClaudeClient: invalid tool input JSON for ${tc.functionName}: ${e.message}")
                            JSONObject()
                        }
                        contentArr.put(
                            JSONObject()
                                .put("type", "tool_use")
                                .put("id", tc.id)
                                .put("name", tc.functionName)
                                .put("input", inputObj)
                        )
                    }
                    messagesArray.put(JSONObject().put("role", "assistant").put("content", contentArr))
                } else {
                    messagesArray.put(JSONObject().put("role", "assistant").put("content", msg.content ?: ""))
                }
            } else {
                val content: Any = if (!msg.images.isNullOrEmpty()) {
                    val arr = JSONArray()
                    for ((mime, b64) in msg.images) {
                        val cleanMime = if (mime.isNotBlank()) mime else "image/jpeg"
                        arr.put(
                            JSONObject()
                                .put("type", "image")
                                .put(
                                    "source",
                                    JSONObject()
                                        .put("type", "base64")
                                        .put("media_type", cleanMime)
                                        .put("data", b64)
                                )
                        )
                    }
                    if (!msg.content.isNullOrBlank()) {
                        arr.put(JSONObject().put("type", "text").put("text", msg.content))
                    }
                    arr
                } else {
                    msg.content ?: ""
                }
                messagesArray.put(JSONObject().put("role", "user").put("content", content))
            }
        }
        flushToolResults()
        root.put("messages", messagesArray)

        if (!tools.isNullOrEmpty()) {
            val toolsArr = JSONArray()
            for (tool in tools) {
                toolsArr.put(
                    JSONObject()
                        .put("name", tool.name)
                        .put("description", tool.description)
                        .put("input_schema", tool.parameters)
                )
            }
            root.put("tools", toolsArr)
            root.put("tool_choice", JSONObject().put("type", "auto"))
        }

        return root.toString()
    }

    @Throws(JSONException::class)
    fun parseChatCompletion(response: String): ChatCompletionResult {
        val clean = response.trim()
        val content = JSONObject(clean).getJSONArray("content")
        val textSb = StringBuilder()
        val toolCalls = mutableListOf<ToolCall>()
        for (i in 0 until content.length()) {
            val block = content.getJSONObject(i)
            when (block.optString("type")) {
                "text" -> textSb.append(block.optString("text"))
                "tool_use" -> {
                    val name = block.optString("name", "")
                    if (name.isNotBlank()) {
                        val id = block.optString("id", "toolu_$i")
                        val inputObj = block.optJSONObject("input") ?: JSONObject()
                        toolCalls.add(
                            ToolCall(
                                id = id,
                                functionName = name,
                                argumentsJson = inputObj.toString()
                            )
                        )
                    }
                }
            }
        }
        val text = textSb.toString().ifEmpty { null }
        return ChatCompletionResult(content = text, toolCalls = toolCalls, rawJson = clean)
    }

    @Throws(IOException::class)
    override fun askWithImage(question: String, imageBytes: ByteArray?, mimeType: String): String {
        if (imageBytes == null || imageBytes.isEmpty()) {
            return ask(question)
        }
        if (!isConfigured()) {
            throw IOException("${provider.displayName} is not fully configured")
        }
        val body = try {
            buildBodyWithImage(question, imageBytes, mimeType)
        } catch (e: JSONException) {
            throw IOException("could not build the multimodal request: ${e.message}", e)
        }
        return HttpRetry.execute(provider.displayName) {
            askOnce(body)
        }
    }

    @Throws(JSONException::class)
    override fun buildBody(question: String): String {
        return buildBodyWithImage(question, null, "image/jpeg")
    }

    @Throws(JSONException::class)
    fun buildBodyWithImage(question: String, imageBytes: ByteArray?, mimeType: String = "image/jpeg"): String {
        val userContent: Any = if (imageBytes != null && imageBytes.isNotEmpty()) {
            val b64 = Base64.getEncoder().encodeToString(imageBytes)
            JSONArray()
                .put(JSONObject()
                    .put("type", "image")
                    .put("source", JSONObject()
                        .put("type", "base64")
                        .put("media_type", mimeType)
                        .put("data", b64)))
                .put(JSONObject()
                    .put("type", "text")
                    .put("text", question))
        } else {
            question
        }

        return JSONObject()
            .put("model", model)
            .put("max_tokens", MAX_TOKENS)
            .put("system", systemPrompt)
            .put("messages", JSONArray().put(JSONObject()
                .put("role", "user")
                .put("content", userContent)))
            .toString()
    }

    @Throws(JSONException::class)
    override fun extractText(response: String): String {
        val content = JSONObject(response).getJSONArray("content")
        val sb = StringBuilder()
        for (i in 0 until content.length()) {
            val block = content.getJSONObject(i)
            if ("text" == block.optString("type")) {
                sb.append(block.optString("text"))
            }
        }
        return sb.toString()
    }

    companion object {
        private const val ENDPOINT = "https://api.anthropic.com/v1/messages"
        private const val API_VERSION = "2023-06-01"
        private const val MAX_TOKENS = 1024
    }
}
