package com.myvu.client.ui.home

import androidx.annotation.DrawableRes
import com.myvu.client.R
import com.myvu.client.search.SearchIndex.Kind

/** Pestañas de la pantalla principal. */
enum class HomeTab(val label: String, val icon: String, @DrawableRes val iconRes: Int) {
    TODAY("Hoy", "☀️", R.drawable.ic_ios_hub),
    LIBRARY("Biblioteca", "📚", R.drawable.ic_note),
    AGENT("Agente", "✨", R.drawable.ic_sparkle),
    SETTINGS("Ajustes", "⚙️", R.drawable.ic_settings);

    companion object {
        fun fromName(name: String?): HomeTab = entries.firstOrNull { it.name == name } ?: TODAY
    }
}

/** Reglas puras de las pantallas de inicio. */
object HomeRules {
    fun greeting(hour: Int): String = when (hour) {
        in 5..11 -> "Buenos días"
        in 12..18 -> "Buenas tardes"
        else -> "Buenas noches"
    }

    fun deviceSummary(name: String?, battery: Int?, glassesReady: Boolean): String = when {
        name != null -> buildString {
            append("🔗 ").append(name)
            battery?.takeIf { it in 0..100 }?.let { append(" · ").append(it).append(" %") }
            if (glassesReady) append(" · Gafas listas")
        }
        glassesReady -> "🔗 Gafas conectadas"
        else -> "Sin dispositivos conectados · Toca para conectar"
    }

    /** El chat se busca pero no entra en «Todo» para que no inunde lo reciente. */
    val DEFAULT_KINDS: Set<Kind> = setOf(Kind.NOTE, Kind.RECORDING, Kind.REMINDER, Kind.TODO)

    /** Filtros de la biblioteca: «Todo» y uno por tipo. */
    fun libraryFilters(): List<Pair<String, Set<Kind>>> =
        listOf("Todo" to DEFAULT_KINDS) + Kind.values().map { "${it.label}s" to setOf(it) }

    fun emptyLibraryText(query: String): String =
        if (query.isBlank()) "Todavía no hay contenido. Crea una nota o graba una reunión." else "Sin resultados para «$query»"
}
