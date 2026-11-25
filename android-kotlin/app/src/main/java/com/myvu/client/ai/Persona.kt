package com.myvu.client.ai

/**
 * Estilo de respuesta del asistente. Se añade al final del system prompt (no lo reemplaza), así el
 * prompt personalizado del usuario sigue mandando y la persona solo ajusta tono y longitud.
 */
enum class Persona(val id: String, val label: String, val description: String, val styleInstruction: String) {
    AURA("aura", "Aura", "Equilibrada y natural (por defecto)", ""),
    CONCISE(
        "concise", "Conciso", "Respuestas muy cortas, ideal para el HUD",
        "Estilo: responde en una o dos frases cortas, sin saludos ni relleno."
    ),
    COACH(
        "coach", "Coach", "Motivador, orientado a acción",
        "Estilo: tono motivador y práctico; termina con el siguiente paso concreto cuando aplique."
    ),
    TRANSLATOR(
        "translator", "Traductor", "Traduce lo que le dices",
        "Estilo: si el usuario dicta una frase sin pedir otra cosa, tradúcela al otro idioma (español<->inglés) y responde solo con la traducción."
    );

    companion object {
        @JvmStatic
        fun fromId(id: String?): Persona = entries.firstOrNull { it.id == id } ?: AURA
    }
}
