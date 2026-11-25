package com.myvu.client.ai

import android.content.Context
import com.myvu.client.core.Prefs

enum class AiProvider(
    @JvmField val id: String,
    @JvmField val label: String,
    @JvmField val console: String,
    @JvmField val defaultModel: String,
    val suggestedModels: List<String>
) {
    CLAUDE(
        "claude",
        "Claude (Anthropic)",
        "console.anthropic.com",
        "claude-haiku-4-5-20251001",
        listOf("claude-haiku-4-5-20251001", "claude-sonnet-4-5-20250929", "claude-opus-4-1-20250805")
    ),
    OPENAI(
        "openai",
        "ChatGPT (OpenAI)",
        "platform.openai.com",
        "gpt-4o-mini",
        listOf("gpt-4o-mini", "gpt-4o", "gpt-4.1-mini", "gpt-4.1")
    ),
    GROQ(
        "groq",
        "Groq (Ultra-Fast)",
        "console.groq.com",
        "llama-3.3-70b-versatile",
        listOf("llama-3.3-70b-versatile", "llama-3.1-8b-instant", "qwen/qwen3-32b")
    ),
    NVIDIA(
        "nvidia",
        "NVIDIA NIM (Free Credits)",
        "build.nvidia.com",
        "meta/llama-3.3-70b-instruct",
        listOf("meta/llama-3.3-70b-instruct", "qwen/qwen2.5-72b-instruct", "mistralai/mistral-large-2-instruct")
    ),
    LOCAL(
        "local",
        "Custom / Local API",
        "",
        "",
        emptyList()
    );

    val displayName: String get() = label

    fun newClient(
        apiKey: String,
        model: String,
        endpoint: String,
        systemPrompt: String
    ): AiClient {
        return newClient(null, apiKey, model, endpoint, systemPrompt)
    }

    fun newClient(
        context: Context?,
        apiKey: String,
        model: String,
        endpoint: String,
        systemPrompt: String
    ): AiClient {
        val effectivePrompt = if (systemPrompt.isNotBlank()) {
            systemPrompt
        } else {
            context?.let { Prefs.systemPrompt(it) } ?: AiClient.DEFAULT_SYSTEM_PROMPT
        }
        val ignoreSsl = context != null && Prefs.ignoreSsl(context)
        return when (this) {
            OPENAI -> OpenAiClient(apiKey, model, effectivePrompt)
            GROQ -> LocalAiClient("https://api.groq.com/openai/v1/chat/completions", apiKey, model, effectivePrompt, false)
            NVIDIA -> LocalAiClient("https://integrate.api.nvidia.com/v1/chat/completions", apiKey, model, effectivePrompt, false)
            LOCAL -> LocalAiClient(endpoint, apiKey, model, effectivePrompt, ignoreSsl)
            else -> ClaudeClient(apiKey, model, effectivePrompt)
        }
    }

    companion object {
        @JvmStatic
        fun fromId(id: String?): AiProvider {
            for (p in values()) {
                if (p.id == id) return p
            }
            return CLAUDE // mismo valor por defecto que Prefs.aiProvider
        }
    }
}
