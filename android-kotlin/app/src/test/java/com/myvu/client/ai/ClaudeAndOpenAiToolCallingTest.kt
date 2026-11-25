package com.myvu.client.ai

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.net.HttpURLConnection
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SSLException
import kotlin.concurrent.thread

class ClaudeAndOpenAiToolCallingTest {

    @Test
    fun claudeClientSupportsToolCallingAndBuildsAnthropicRequest() {
        val client = ClaudeClient("sk-ant-test", "claude-haiku-4-5-20251001", "Base system")
        assertTrue(client.supportsToolCalling())

        val tool = ToolDefinition(
            name = "weather_forecast",
            description = "Obtiene el clima",
            parameters = JSONObject()
                .put("type", "object")
                .put("properties", JSONObject().put("city", JSONObject().put("type", "string")))
                .put("required", JSONArray().put("city"))
        )

        val messages = listOf(
            ChatMessage.system("System override"),
            ChatMessage.user("¿Cómo está el clima en Bogotá?"),
            ChatMessage.assistant(
                content = null,
                toolCalls = listOf(ToolCall("toolu_1", "weather_forecast", "{\"city\":\"Bogotá\"}"))
            ),
            ChatMessage.tool("toolu_1", "{\"temp\":18}")
        )

        val body = JSONObject(client.buildChatBody(messages, listOf(tool), jsonMode = false))
        assertEquals("claude-haiku-4-5-20251001", body.getString("model"))
        assertEquals("System override", body.getString("system"))

        val toolsArr = body.getJSONArray("tools")
        assertEquals(1, toolsArr.length())
        assertEquals("weather_forecast", toolsArr.getJSONObject(0).getString("name"))
        assertTrue(toolsArr.getJSONObject(0).has("input_schema"))
        assertEquals("auto", body.getJSONObject("tool_choice").getString("type"))

        val msgArr = body.getJSONArray("messages")
        assertEquals(3, msgArr.length())
        assertEquals("user", msgArr.getJSONObject(0).getString("role"))
        assertEquals("assistant", msgArr.getJSONObject(1).getString("role"))
        val assistantBlocks = msgArr.getJSONObject(1).getJSONArray("content")
        assertEquals("tool_use", assistantBlocks.getJSONObject(0).getString("type"))
        assertEquals("toolu_1", assistantBlocks.getJSONObject(0).getString("id"))

        val toolResultMsg = msgArr.getJSONObject(2)
        assertEquals("user", toolResultMsg.getString("role"))
        val trBlocks = toolResultMsg.getJSONArray("content")
        assertEquals("tool_result", trBlocks.getJSONObject(0).getString("type"))
        assertEquals("toolu_1", trBlocks.getJSONObject(0).getString("tool_use_id"))
    }

    @Test
    fun claudeClientParsesToolUseAndTextResponse() {
        val client = ClaudeClient("sk-ant-test", "", "sys")
        val raw = """
            {
              "id": "msg_1",
              "content": [
                {"type": "text", "text": "Consultando clima..."},
                {"type": "tool_use", "id": "toolu_99", "name": "weather_forecast", "input": {"city": "Medellín"}}
              ]
            }
        """.trimIndent()

        val result = client.parseChatCompletion(raw)
        assertEquals("Consultando clima...", result.content)
        assertTrue(result.hasToolCalls)
        assertEquals(1, result.toolCalls.size)
        assertEquals("toolu_99", result.toolCalls[0].id)
        assertEquals("weather_forecast", result.toolCalls[0].functionName)
        assertEquals("Medellín", JSONObject(result.toolCalls[0].argumentsJson).getString("city"))
    }

    @Test
    fun openAiClientSupportsToolCallingAndBuildsRequest() {
        val client = OpenAiClient("sk-openai-test", "gpt-4o-mini", "System prompt")
        assertTrue(client.supportsToolCalling())

        val tool = ToolDefinition(
            name = "create_note",
            description = "Crea una nota",
            parameters = JSONObject().put("type", "object")
        )

        val body = JSONObject(
            client.buildChatBody(
                messages = listOf(ChatMessage.user("Anota comprar café")),
                tools = listOf(tool),
                jsonMode = true
            )
        )
        assertEquals("gpt-4o-mini", body.getString("model"))
        assertEquals("auto", body.getString("tool_choice"))
        assertEquals("json_object", body.getJSONObject("response_format").getString("type"))
        assertEquals(2, body.getJSONArray("messages").length())

        val response = """
            {
              "choices": [
                {
                  "message": {
                    "role": "assistant",
                    "content": null,
                    "tool_calls": [
                      {
                        "id": "call_openai_1",
                        "type": "function",
                        "function": {"name": "create_note", "arguments": "{\"body\":\"comprar café\"}"}
                      }
                    ]
                  }
                }
              ]
            }
        """.trimIndent()

        val parsed = client.parseChatCompletion(response)
        assertTrue(parsed.hasToolCalls)
        assertEquals("create_note", parsed.toolCalls[0].functionName)
        assertEquals("call_openai_1", parsed.toolCalls[0].id)
    }

    @Test
    fun aiHttpClientStrictTlsFailsClosedOnSslError() {
        val connectionsAccepted = AtomicInteger(0)
        val server = ServerSocket(0)
        val serverThread = thread(isDaemon = true) {
            try {
                while (!server.isClosed) {
                    val socket = server.accept()
                    connectionsAccepted.incrementAndGet()
                    // Write plain HTTP bytes to trigger an immediate TLS record error on the client
                    socket.getOutputStream().write("HTTP/1.1 200 OK\r\n\r\n".toByteArray())
                    socket.close()
                }
            } catch (_: Exception) {
            }
        }

        try {
            val client = object : AiHttpClient(
                provider = AiProvider.LOCAL,
                apiKey = "test-key",
                model = "test-model",
                systemPrompt = "sys",
                ignoreSsl = false
            ) {
                override fun endpoint(): String = "https://127.0.0.1:${server.localPort}/v1/chat/completions"
                override fun authorize(conn: HttpURLConnection) {}
                override fun buildBody(question: String): String = "{}"
                override fun extractText(response: String): String = response
                fun callPostRaw(): String = postRaw("{}")
            }

            try {
                client.callPostRaw()
                fail("Expected SSLException when TLS fails and ignoreSsl=false")
            } catch (_: SSLException) {
                // Must fail closed in a single attempt with no automatic bypassSsl=true retry
                assertEquals(1, connectionsAccepted.get())
            }
        } finally {
            server.close()
            serverThread.join(1000)
        }
    }

    @Test
    fun translationSessionTranslatesAndSplitsFramesForHud() {
        val session = TranslationSession(null)
        session.start("en")
        assertTrue(session.isActive())

        val fakeClient = object : AiClient {
            override fun isConfigured(): Boolean = true
            override fun ask(question: String): String =
                "Hello team, we are starting the quarterly design review now. Please confirm if you can read the slides on your smart glasses clearly."
        }

        val frames = mutableListOf<String>()
        val result = session.translateAndPush("Hola equipo, iniciamos la revisión.", fakeClient) { frame ->
            frames.add(frame)
        }

        assertFalse(result.isBlank())
        assertTrue("Expected at least 2 HUD frames", frames.size >= 2)
        assertTrue("All HUD frames must fit 80 chars", frames.all { it.length <= 80 })
        session.stop()
        assertFalse(session.isActive())
    }
}
