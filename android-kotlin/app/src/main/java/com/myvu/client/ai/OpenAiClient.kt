package com.myvu.client.ai

import com.myvu.client.core.LogBus
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.util.Base64

/** Answers via the OpenAI Chat Completions API with multimodal vision and native tool calling support. */
class OpenAiClient(
    apiKey: String?,
    model: String?,
    systemPrompt: String?
) : AiHttpClient(AiProvider.OPENAI, apiKey, model, systemPrompt) {

    override fun endpoint(): String = ENDPOINT

    override fun supportsToolCalling(): Boolean = true

    override fun authorize(conn: HttpURLConnection) {
        conn.setRequestProperty("authorization", "Bearer " + (apiKey ?: ""))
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
            throw IOException("Could not build chat request: ${e.message}", e)
        }
        val rawResponse = try {
            HttpRetry.execute(provider.displayName) {
                postRaw(body, customReadTimeoutMs)
            }
        } catch (e: IOException) {
            if (jsonMode) {
                LogBus.warn("${provider.displayName} chat with jsonMode failed (${e.message}), retrying without jsonMode...")
                val fallbackBody = try {
                    buildChatBody(messages, tools, jsonMode = false)
                } catch (_: JSONException) {
                    throw e
                }
                HttpRetry.execute(provider.displayName) {
                    postRaw(fallbackBody, customReadTimeoutMs)
                }
            } else {
                throw e
            }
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
        root.put("max_completion_tokens", MAX_TOKENS)

        val messagesArray = JSONArray()
        val hasSystemMsg = messages.any { it.role.equals("system", ignoreCase = true) }
        if (!hasSystemMsg && systemPrompt.isNotBlank()) {
            messagesArray.put(ChatMessage.system(systemPrompt).toJsonObject())
        }
        for (msg in messages) {
            messagesArray.put(msg.toJsonObject())
        }
        root.put("messages", messagesArray)

        if (!tools.isNullOrEmpty()) {
            val toolsArray = JSONArray()
            for (tool in tools) {
                toolsArray.put(tool.toOpenAiJsonObject())
            }
            root.put("tools", toolsArray)
            root.put("tool_choice", "auto")
        }

        if (jsonMode) {
            root.put("response_format", JSONObject().put("type", "json_object"))
        }

        return root.toString()
    }

    @Throws(JSONException::class)
    fun parseChatCompletion(response: String): ChatCompletionResult {
        val clean = response.trim()
        val root = JSONObject(clean)
        val choices = root.optJSONArray("choices")
        if (choices != null && choices.length() > 0) {
            val msgObj = choices.getJSONObject(0).optJSONObject("message")
            if (msgObj != null) {
                val content = if (msgObj.isNull("content")) null else msgObj.optString("content")
                val toolCallsList = mutableListOf<ToolCall>()
                val toolCallsArray = msgObj.optJSONArray("tool_calls")
                if (toolCallsArray != null) {
                    for (i in 0 until toolCallsArray.length()) {
                        val tcObj = toolCallsArray.optJSONObject(i) ?: continue
                        val id = tcObj.optString("id", "call_$i")
                        val fnObj = tcObj.optJSONObject("function")
                        val fnName = fnObj?.optString("name", "") ?: ""
                        val fnArgs = fnObj?.optString("arguments", "{}") ?: "{}"
                        if (fnName.isNotBlank()) {
                            toolCallsList.add(ToolCall(id = id, functionName = fnName, argumentsJson = fnArgs))
                        }
                    }
                }
                return ChatCompletionResult(content = content, toolCalls = toolCallsList, rawJson = clean)
            }
        }
        return ChatCompletionResult(content = extractText(clean), rawJson = clean)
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
            val dataUrl = "data:$mimeType;base64,$b64"
            JSONArray()
                .put(JSONObject().put("type", "text").put("text", question))
                .put(JSONObject().put("type", "image_url").put("image_url", JSONObject().put("url", dataUrl)))
        } else {
            question
        }

        return JSONObject()
            .put("model", model)
            .put("max_completion_tokens", MAX_TOKENS)
            .put("messages", JSONArray()
                .put(JSONObject()
                    .put("role", "system")
                    .put("content", systemPrompt))
                .put(JSONObject()
                    .put("role", "user")
                    .put("content", userContent)))
            .toString()
    }

    @Throws(JSONException::class)
    override fun extractText(response: String): String {
        val message = JSONObject(response)
            .getJSONArray("choices").getJSONObject(0)
            .getJSONObject("message")
        return if (message.isNull("content")) "" else message.optString("content")
    }

    companion object {
        private const val ENDPOINT = "https://api.openai.com/v1/chat/completions"
        private const val MAX_TOKENS = 1024
    }
}
