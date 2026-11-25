package com.myvu.client.ai

import android.content.Context
import com.myvu.client.core.LogBus
import com.myvu.client.core.Prefs
import com.myvu.client.skills.SkillRegistry
import com.myvu.client.skills.SkillToolConverter
import java.text.Normalizer
import org.json.JSONObject

/**
 * Result of an agentic ReAct loop execution.
 */
data class AgenticExecutionResult(
    val finalAnswer: String,
    val executedActions: List<ExecutedToolAction> = emptyList(),
    val totalTurns: Int = 1,
    val failed: Boolean = false
)

data class ExecutedToolAction(
    val toolName: String,
    val skillId: String,
    val arguments: JSONObject,
    val success: Boolean,
    val feedback: String
)

/**
 * Multi-turn autonomous tool orchestrator (ReAct loop).
 * Executes tool calls emitted by the model and feeds observations back into the context
 * until a final user-facing response is generated for the HUD / Chat.
 */
class AgenticToolExecutor(
    private val context: Context,
    private val aiClient: AiClient
) {

    suspend fun execute(
        userQuery: String,
        systemPrompt: String = Prefs.systemPrompt(context),
        conversationHistory: List<ChatMessage> = emptyList(),
        maxTurns: Int = 4,
        onToolAction: ((ExecutedToolAction) -> Unit)? = null
    ): AgenticExecutionResult {
        val allTools = SkillRegistry.getToolDefinitions()
        val tools = pruneToolsForQuery(userQuery, allTools)
        val messages = mutableListOf<ChatMessage>()

        if (systemPrompt.isNotBlank()) {
            val fullSys = systemPrompt + SkillRegistry.buildNativeToolsSystemPrompt()
            messages.add(ChatMessage.system(fullSys))
        }

        messages.addAll(conversationHistory)
        messages.add(ChatMessage.user(userQuery))

        val executedActions = mutableListOf<ExecutedToolAction>()
        var turns = 0
        var finalContent: String? = null

        while (turns < maxTurns) {
            turns++
            LogBus.log("AgenticToolExecutor: Turn $turns started (history size: ${messages.size}, available tools: ${tools.size})")

            val response: ChatCompletionResult = try {
                aiClient.chat(messages = messages, tools = tools, jsonMode = false)
            } catch (e: Exception) {
                LogBus.error("AgenticToolExecutor: Error in chat turn $turns", e)
                return AgenticExecutionResult(
                    finalAnswer = finalContent ?: "No pude procesar la consulta con el agente.",
                    executedActions = executedActions,
                    totalTurns = turns,
                    failed = (finalContent == null && executedActions.isEmpty())
                )
            }

            if (!response.hasToolCalls) {
                finalContent = response.content
                LogBus.log("AgenticToolExecutor: Model produced final content on turn $turns (length: ${finalContent?.length ?: 0})")
                break
            }

            LogBus.log("AgenticToolExecutor: Turn $turns produced ${response.toolCalls.size} tool calls")
            messages.add(ChatMessage.assistant(content = response.content, toolCalls = response.toolCalls))

            for (toolCall in response.toolCalls) {
                val skillId = SkillToolConverter.toSkillId(toolCall.functionName)
                val handler = SkillRegistry.getHandler(skillId)

                val argsJson = sanitizeJsonArgs(toolCall.argumentsJson, toolCall.functionName)

                val sensitive = handler != null && SensitiveActionGate.isSensitiveSkill(skillId)
                val decision = SensitiveActionGate.decide(context, sensitive)
                if (decision == SensitiveActionGate.Decision.CONFIRM && handler != null) {
                    val prompt = SensitiveActionGate.hold(SensitiveActionGate.describeSkill(skillId, argsJson)) {
                        handler.execute(context, argsJson).message
                    }
                    return AgenticExecutionResult(
                        finalAnswer = prompt,
                        executedActions = executedActions,
                        totalTurns = turns
                    )
                }

                val actionResult = if (decision == SensitiveActionGate.Decision.DENY) {
                    LogBus.warn("AgenticToolExecutor: Blocked sensitive skill '$skillId' by action policy")
                    ExecutedToolAction(
                        toolName = toolCall.functionName,
                        skillId = skillId,
                        arguments = argsJson,
                        success = false,
                        feedback = SensitiveActionGate.BLOCKED_MESSAGE
                    )
                } else if (handler != null) {
                    try {
                        LogBus.log("AgenticToolExecutor: Executing skill '$skillId' with args: $argsJson")
                        val res = handler.execute(context, argsJson)
                        ExecutedToolAction(
                            toolName = toolCall.functionName,
                            skillId = skillId,
                            arguments = argsJson,
                            success = res.success,
                            feedback = res.message
                        )
                    } catch (e: Exception) {
                        LogBus.error("AgenticToolExecutor: Error executing skill '$skillId'", e)
                        ExecutedToolAction(
                            toolName = toolCall.functionName,
                            skillId = skillId,
                            arguments = argsJson,
                            success = false,
                            feedback = "Error interno al ejecutar habilidad: ${e.message}"
                        )
                    }
                } else {
                    LogBus.warn("AgenticToolExecutor: No handler registered for skill '$skillId'")
                    ExecutedToolAction(
                        toolName = toolCall.functionName,
                        skillId = skillId,
                        arguments = argsJson,
                        success = false,
                        feedback = "La habilidad '$skillId' no está disponible en este dispositivo."
                    )
                }

                executedActions.add(actionResult)
                onToolAction?.invoke(actionResult)

                val observationPayload = JSONObject()
                    .put("status", if (actionResult.success) "success" else "error")
                    .put("message", actionResult.feedback)
                    .toString()

                messages.add(ChatMessage.tool(toolCallId = toolCall.id, content = observationPayload))
            }
        }

        val safeAnswer = if (!finalContent.isNullOrBlank()) {
            finalContent
        } else if (executedActions.isNotEmpty()) {
            val sb = java.lang.StringBuilder("Acciones realizadas:\n")
            for (act in executedActions) {
                val icon = if (act.success) "✅" else "⚠️"
                sb.append("$icon ${act.skillId}: ${act.feedback}\n")
            }
            sb.toString().trim()
        } else {
            "No se recibió respuesta del modelo."
        }

        return AgenticExecutionResult(
            finalAnswer = safeAnswer,
            executedActions = executedActions,
            totalTurns = turns
        )
    }

    companion object {
        private const val MAX_FOCUSED_TOOLS = 8

        internal fun sanitizeJsonArgs(raw: String?, functionName: String = ""): JSONObject {
            val text = raw?.trim().orEmpty()
            if (text.isEmpty()) return JSONObject()
            val clean = text
                .removePrefix("```json")
                .removePrefix("```JSON")
                .removePrefix("```")
                .removeSuffix("```")
                .trim()
            val candidate = if (clean.startsWith("{")) {
                clean
            } else {
                val start = clean.indexOf('{')
                val end = clean.lastIndexOf('}')
                if (start != -1 && end > start) clean.substring(start, end + 1) else clean
            }
            return try {
                JSONObject(candidate)
            } catch (e: Exception) {
                LogBus.warn("AgenticToolExecutor: Could not parse arguments for $functionName: $raw")
                JSONObject()
            }
        }

        /**
         * Prunes the tool schema list down to high-signal domain tools for small LLMs,
         * avoiding bloated context windows and wrong tool selection.
         */
        fun pruneToolsForQuery(query: String, allTools: List<ToolDefinition>): List<ToolDefinition> {
            val q = Normalizer.normalize(query, Normalizer.Form.NFD)
                .replace(Regex("\\p{InCombiningDiacriticalMarks}+"), "")
                .lowercase()
                .trim()

            val domainTools = linkedSetOf<String>()

            // Communication: Calls
            if (q.contains("llama") || q.contains("marcar") || q.contains("contacto") || q.contains("telefono")) {
                domainTools.add("call_contact")
            }

            // Communication: Messaging (WhatsApp, Telegram, Email)
            if (q.contains("whatsapp") || q.contains("mensaje") || q.contains("escribe") || q.contains("telegram") || q.contains("correo") || q.contains("email")) {
                domainTools.add("send_whatsapp")
                domainTools.add("send_telegram")
                domainTools.add("send_email")
                domainTools.add("unread_whatsapp_summary")
                domainTools.add("unread_telegram_summary")
                domainTools.add("unread_emails_summary")
            }

            // Alarms and Timers
            if (q.contains("alarma") || q.contains("temporizador") || q.contains("despiertame") || q.contains("cuenta regresiva")) {
                domainTools.add("quick_alarm_timer")
            }

            // Notes and Reminders
            if (q.contains("nota") || q.contains("recordatorio") || q.contains("anota") || q.contains("recuerdame") || q.contains("apunta")) {
                domainTools.add("create_note")
                domainTools.add("create_reminder")
            }

            // Recurring routines
            if (q.contains("todos los dias") || q.contains("cada dia") || q.contains("cada manana") || q.contains("cada noche") ||
                q.contains("rutina") || q.contains("programa") || q.contains("de lunes a")) {
                domainTools.add("schedule_routine")
            }

            // Voice Recorder
            if (q.contains("graba") || q.contains("audio") || q.contains("dictado")) {
                domainTools.add("ai_voice_recorder")
            }

            // Calendar and Agenda
            if (q.contains("reunion") || q.contains("agenda") || q.contains("calendario") || q.contains("evento") || q.contains("cita") || q.contains("compromiso") || q.contains("hueco") || q.contains("libre")) {
                domainTools.add("calendar_events")
                domainTools.add("smart_agenda_planner")
            }

            // Weather
            if (q.contains("clima") || q.contains("temperatura") || q.contains("tiempo") || q.contains("pronostico") || q.contains("lluvia") || q.contains("llover")) {
                domainTools.add("weather_forecast")
            }

            // Currency & Finance
            if (q.contains("dolar") || q.contains("euro") || q.contains("peso") || q.contains("moneda") || q.contains("tasa") || q.contains("cambio") || q.contains("cop") || q.contains("usd") || q.contains("eur")) {
                domainTools.add("currency_rate")
                domainTools.add("currency_convert")
            }

            // News / Social
            if (q.contains("noticia") || q.contains("titular") || q.contains("twitter") || q.contains("tweet") || q.contains(" x ")) {
                domainTools.add("news_search")
                domainTools.add("x_twitter_search")
            }

            // Navigation
            if (q.contains("navega") || q.contains("mapa") || q.contains("como llegar") || q.contains("ruta") || q.contains("direccion")) {
                domainTools.add("hud_navigation")
            }

            // App opening
            if (q.contains("abre") || q.contains("abrir") || q.contains("lanza") || q.contains("aplicacion") || q.contains("app")) {
                domainTools.add("open_app")
            }

            // Translation
            if (q.contains("traduce") || q.contains("traducir") || q.contains("traduccion") || q.contains("en ingles") || q.contains("en frances")) {
                domainTools.add("smart_translate_hud")
            }

            // OCR / Camera
            if (q.contains("escanea") || q.contains("foto") || q.contains("imagen") || q.contains("texto en") || q.contains("lee la")) {
                domainTools.add("smart_ocr_scanner")
            }

            // History / Memory
            if (q.contains("recuerdas") || q.contains("dijiste") || q.contains("historial") || q.contains("conversacion previa")) {
                domainTools.add("rag_history_search")
            }

            // Web summarizer
            if (q.contains("pagina") || q.contains("link") || q.contains("url") || q.contains("web") || q.contains("articulo")) {
                domainTools.add("web_page_summarizer")
            }

            // Notifications
            if (q.contains("notificacion") || q.contains("notificaciones") || q.contains("avisos")) {
                domainTools.add("unread_notifications")
            }

            // Math explicit
            if (q.contains("calcula") || q.contains("cuanto es") || q.contains("porcentaje") || Regex("\\d+\\s*[+*\\-/]\\s*\\d+").containsMatchIn(q)) {
                domainTools.add("code_calculator_math")
            }

            val wantsSearch = domainTools.isEmpty() ||
                q.contains("busca") || q.contains("investiga") || q.contains("quien es") || q.contains("que es")
            if (wantsSearch) {
                domainTools.add("google_search")
                domainTools.add("wikipedia_search")
                domainTools.add("duckduckgo_search")
                domainTools.add("code_calculator_math")
            }

            val filtered = allTools.filter { tool -> domainTools.contains(tool.name) }
            return if (filtered.isNotEmpty()) filtered.take(MAX_FOCUSED_TOOLS) else allTools.take(MAX_FOCUSED_TOOLS)
        }
    }
}
