package com.myvu.client.ui.settings

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.myvu.client.data.UserProfileAnalyzer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class ProfileUiState(
    val loaded: Boolean = false,
    val name: String = "",
    val interests: String = "",
    val instructions: String = "",
    val saved: Boolean = false
)

/** Perfil del usuario que se inyecta en el contexto de la IA: nombre, intereses e instrucciones propias. */
class ProfileViewModel(app: Application) : AndroidViewModel(app) {

    private val _state = MutableStateFlow(ProfileUiState())
    val state: StateFlow<ProfileUiState> = _state.asStateFlow()

    init {
        viewModelScope.launch {
            val profile = UserProfileAnalyzer.getInstance(app).getOrCreateProfile()
            val instructions = try { org.json.JSONObject(profile.preferencesJson).optString("customInstructions") } catch (_: Exception) { "" }
            _state.value = ProfileUiState(loaded = true, name = profile.name, interests = profile.interestTags, instructions = instructions)
        }
    }

    fun edit(transform: (ProfileUiState) -> ProfileUiState) = _state.update { transform(it).copy(saved = false) }

    fun save() {
        val s = _state.value
        viewModelScope.launch {
            UserProfileAnalyzer.getInstance(getApplication()).saveProfile(s.name.trim(), s.interests.trim(), s.instructions.trim())
            _state.update { it.copy(saved = true) }
        }
    }
}
