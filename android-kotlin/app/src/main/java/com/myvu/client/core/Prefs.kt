package com.myvu.client.core

import android.content.Context
import android.content.SharedPreferences
import android.preference.PreferenceManager
import java.util.Currency
import java.util.Locale
import java.util.TimeZone

/** Small typed wrapper over the default SharedPreferences. */
@Suppress("DEPRECATION")
object Prefs {
    private const val KEY_MAC = "target_mac"
    private const val KEY_MIRROR_ENABLED = "mirror_notifications"
    private const val KEY_MIRROR_BLOCKED = "mirror_blocked_packages"
    private const val KEY_MIRROR_ALLOWED = "mirror_allowed_packages"
    private const val KEY_AI_PROVIDER = "ai_provider"
    private const val KEY_STT_PROVIDER = "stt_provider"
    private const val KEY_TTS_PROVIDER = "tts_provider"
    private const val KEY_SYSTEM_PROMPT = "ai_system_prompt"
    private const val KEY_WEATHER_ENABLED = "weather_enabled"
    private const val KEY_WEATHER_PLACE = "weather_place"
    private const val KEY_AUTO_RECONNECT = "auto_reconnect_enabled"
    private const val KEY_PRIMARY_DEVICE_MAC = "primary_device_mac"
    private const val KEY_USER_LOCALE_TAG = "user_locale_tag"
    private const val KEY_USER_CURRENCY_CODE = "user_currency_code"

    const val DEFAULT_MAC = ""
    const val LEGACY_DEFAULT_MAC = "2C:6F:4E:00:DC:47"
    const val DEFAULT_LOCALE_TAG = "es-CO"
    const val DEFAULT_CURRENCY_CODE = "COP"
    const val DEFAULT_LOCAL_AI_ENDPOINT = "http://127.0.0.1:8080/v1/chat/completions"
    const val DEFAULT_LOCAL_STT_ENDPOINT = "http://127.0.0.1:8181/v1/audio/transcriptions"
    const val DEFAULT_WHISPER_CPP_STT_ENDPOINT = "http://127.0.0.1:8282/v1/audio/transcriptions"
    const val DEFAULT_HTTP_TTS_ENDPOINT = "http://10.0.0.2:1236/v1/audio/speech"

    private val DEFAULT_BLOCKED: Set<String> = setOf(
        "android",
        "com.android.systemui",
        "com.myvu.client", // our own foreground-service notice
        "com.upuphone.star.launcher.intl"
    )

    private fun prefs(c: Context): SharedPreferences {
        return PreferenceManager.getDefaultSharedPreferences(c.applicationContext)
    }

    @JvmStatic
    fun targetMac(c: Context): String {
        val stored = prefs(c).getString(KEY_MAC, DEFAULT_MAC) ?: DEFAULT_MAC
        if (stored.equals(LEGACY_DEFAULT_MAC, ignoreCase = true)) {
            // Purge the hardcoded author MAC from previous versions
            setTargetMac(c, "")
            return ""
        }
        return stored
    }

    @JvmStatic
    fun setTargetMac(c: Context, mac: String) {
        prefs(c).edit().putString(KEY_MAC, mac).apply()
    }

    @JvmStatic
    fun primaryDeviceMac(c: Context): String {
        val stored = prefs(c).getString(KEY_PRIMARY_DEVICE_MAC, "") ?: ""
        return stored.ifBlank { targetMac(c) }
    }

    @JvmStatic
    fun setPrimaryDeviceMac(c: Context, mac: String) {
        prefs(c).edit().putString(KEY_PRIMARY_DEVICE_MAC, mac).apply()
    }

    @JvmStatic
    fun mirrorEnabled(c: Context): Boolean {
        return prefs(c).getBoolean(KEY_MIRROR_ENABLED, true)
    }

    @JvmStatic
    fun setMirrorEnabled(c: Context, enabled: Boolean) {
        prefs(c).edit().putBoolean(KEY_MIRROR_ENABLED, enabled).apply()
    }

    @JvmStatic
    fun blockedPackages(c: Context): Set<String> {
        val stored = prefs(c).getStringSet(KEY_MIRROR_BLOCKED, null)
        return stored ?: DEFAULT_BLOCKED
    }

    @JvmStatic
    fun setBlockedPackages(c: Context, packages: Set<String>) {
        prefs(c).edit().putStringSet(KEY_MIRROR_BLOCKED, packages).apply()
    }

    @JvmStatic
    fun allowedPackages(c: Context): Set<String> {
        val stored = prefs(c).getStringSet(KEY_MIRROR_ALLOWED, null)
        return stored ?: emptySet()
    }

    @JvmStatic
    fun setAllowedPackages(c: Context, packages: Set<String>) {
        prefs(c).edit().putStringSet(KEY_MIRROR_ALLOWED, HashSet(packages)).apply()
    }

    @JvmStatic
    fun isPackageAllowed(c: Context, pkg: String?): Boolean {
        return pkg != null && !blockedPackages(c).contains(pkg) && allowedPackages(c).contains(pkg)
    }

    @JvmStatic
    fun aiProvider(c: Context): String {
        return prefs(c).getString(KEY_AI_PROVIDER, "claude") ?: "claude"
    }

    @JvmStatic
    fun setAiProvider(c: Context, providerId: String) {
        prefs(c).edit().putString(KEY_AI_PROVIDER, providerId).apply()
    }

    @JvmStatic
    fun aiApiKey(c: Context, providerId: String): String {
        val key = "${providerId}_api_key"
        val valStr = SecurePrefs.getSecret(c, key, "")
        if (valStr.isEmpty()) {
            val oldVal = prefs(c).getString(key, "") ?: ""
            if (oldVal.isNotEmpty()) {
                SecurePrefs.setSecret(c, key, oldVal)
                prefs(c).edit().remove(key).apply()
                return oldVal
            }
        }
        return valStr
    }

    @JvmStatic
    fun setAiApiKey(c: Context, providerId: String, key: String) {
        val prefKey = "${providerId}_api_key"
        SecurePrefs.setSecret(c, prefKey, key)
        prefs(c).edit().remove(prefKey).apply()
    }

    @JvmStatic
    fun aiModel(c: Context, providerId: String): String {
        return prefs(c).getString("ai_model_$providerId", "") ?: ""
    }

    @JvmStatic
    fun setAiModel(c: Context, providerId: String, model: String) {
        prefs(c).edit().putString("ai_model_$providerId", model).apply()
    }

    @JvmStatic
    fun aiEndpoint(c: Context, providerId: String): String {
        val defaultValue = if ("local" == providerId || "pocket_llm" == providerId) DEFAULT_LOCAL_AI_ENDPOINT else ""
        return prefs(c).getString("ai_endpoint_$providerId", defaultValue) ?: defaultValue
    }

    @JvmStatic
    fun setAiEndpoint(c: Context, providerId: String, endpoint: String) {
        prefs(c).edit().putString("ai_endpoint_$providerId", endpoint).apply()
    }

    @JvmStatic
    fun useAndroidStt(c: Context): Boolean {
        return prefs(c).getBoolean("use_android_stt", true)
    }

    @JvmStatic
    fun setUseAndroidStt(c: Context, use: Boolean) {
        prefs(c).edit().putBoolean("use_android_stt", use).apply()
    }

    @JvmStatic
    fun whisperModelId(c: Context): String {
        return prefs(c).getString("whisper_model_id", "whisper-large-v3-turbo-i4") ?: "whisper-large-v3-turbo-i4"
    }

    @JvmStatic
    fun setWhisperModelId(c: Context, modelId: String) {
        prefs(c).edit().putString("whisper_model_id", modelId).apply()
    }

    @JvmStatic
    fun sttLanguage(c: Context): String {
        return prefs(c).getString("stt_language", "es") ?: "es"
    }

    @JvmStatic
    fun setSttLanguage(c: Context, lang: String) {
        prefs(c).edit().putString("stt_language", lang).apply()
    }

    @JvmStatic
    fun rawSttProvider(c: Context): String {
        return prefs(c).getString(KEY_STT_PROVIDER, "local") ?: "local"
    }

    @JvmStatic
    fun sttProvider(c: Context): String {
        return prefs(c).getString(KEY_STT_PROVIDER, "local") ?: "local"
    }

    @JvmStatic
    fun setSttProvider(c: Context, providerId: String) {
        prefs(c).edit().putString(KEY_STT_PROVIDER, providerId).apply()
    }

    @JvmStatic
    fun sttApiKey(c: Context, providerId: String): String {
        val key = if ("groq" == providerId) "groq_api_key" else "stt_${providerId}_api_key"
        val valStr = SecurePrefs.getSecret(c, key, "")
        if (valStr.isEmpty()) {
            val oldVal = prefs(c).getString(key, "") ?: ""
            if (oldVal.isNotEmpty()) {
                SecurePrefs.setSecret(c, key, oldVal)
                prefs(c).edit().remove(key).apply()
                return oldVal
            }
        }
        return valStr
    }

    @JvmStatic
    fun setSttApiKey(c: Context, providerId: String, key: String) {
        val prefName = if ("groq" == providerId) "groq_api_key" else "stt_${providerId}_api_key"
        SecurePrefs.setSecret(c, prefName, key)
        prefs(c).edit().remove(prefName).apply()
    }

    @JvmStatic
    fun sttEndpoint(c: Context, providerId: String): String {
        val defaultValue = when (providerId) {
            "local" -> DEFAULT_LOCAL_STT_ENDPOINT
            "whisper_cpp" -> DEFAULT_WHISPER_CPP_STT_ENDPOINT
            else -> ""
        }
        return prefs(c).getString("stt_endpoint_$providerId", defaultValue) ?: defaultValue
    }

    @JvmStatic
    fun setSttEndpoint(c: Context, providerId: String, endpoint: String) {
        prefs(c).edit().putString("stt_endpoint_$providerId", endpoint).apply()
    }

    @JvmStatic
    fun sttModel(c: Context, providerId: String): String {
        return prefs(c).getString("stt_model_$providerId", "") ?: ""
    }

    @JvmStatic
    fun setSttModel(c: Context, providerId: String, model: String) {
        prefs(c).edit().putString("stt_model_$providerId", model).apply()
    }

    @JvmStatic
    fun ttsProvider(c: Context): String {
        return prefs(c).getString(KEY_TTS_PROVIDER, "system") ?: "system"
    }

    /** Max words of a mirrored notification on the HUD and when spoken. */
    @JvmStatic
    fun notificationMaxWords(c: Context): Int =
        prefs(c).getInt("notification_max_words", com.myvu.client.service.NotificationDigest.DEFAULT_MAX_WORDS)
            .coerceIn(com.myvu.client.service.NotificationDigest.MIN_WORDS, com.myvu.client.service.NotificationDigest.MAX_WORDS)

    @JvmStatic
    fun setNotificationMaxWords(c: Context, words: Int) {
        prefs(c).edit().putInt(
            "notification_max_words",
            words.coerceIn(com.myvu.client.service.NotificationDigest.MIN_WORDS, com.myvu.client.service.NotificationDigest.MAX_WORDS)
        ).apply()
    }

    /** TTS speech rate (1.0 = engine default). Shared by TtsPlayer and TextToSpeechHelper. */
    @JvmStatic
    fun ttsSpeechRate(c: Context): Float = prefs(c).getFloat("tts_speech_rate", 1.0f).coerceIn(0.5f, 2.0f)

    @JvmStatic
    fun setTtsSpeechRate(c: Context, rate: Float) {
        prefs(c).edit().putFloat("tts_speech_rate", rate.coerceIn(0.5f, 2.0f)).apply()
    }

    /** Lower other audio (music, video) by audio focus while a notification is spoken. */
    @JvmStatic
    fun notifDuckEnabled(c: Context): Boolean = prefs(c).getBoolean("notif_duck_enabled", true)

    @JvmStatic
    fun setNotifDuckEnabled(c: Context, enabled: Boolean) {
        prefs(c).edit().putBoolean("notif_duck_enabled", enabled).apply()
    }

    /** Raise the music stream while a notification is spoken, then restore it. */
    @JvmStatic
    fun notifBoostEnabled(c: Context): Boolean = prefs(c).getBoolean("notif_boost_enabled", true)

    @JvmStatic
    fun setNotifBoostEnabled(c: Context, enabled: Boolean) {
        prefs(c).edit().putBoolean("notif_boost_enabled", enabled).apply()
    }

    /** Target music level while boosting, as a percentage of the stream maximum. */
    @JvmStatic
    fun notifBoostPercent(c: Context): Int = prefs(c).getInt("notif_boost_percent", 80).coerceIn(10, 100)

    @JvmStatic
    fun setNotifBoostPercent(c: Context, percent: Int) {
        prefs(c).edit().putInt("notif_boost_percent", percent.coerceIn(10, 100)).apply()
    }

    /** Crash recovery for a raised music level: the level to restore, or -1 when none is pending. */
    @JvmStatic
    fun speechVolumeSavedLevel(c: Context): Int = prefs(c).getInt("speech_volume_saved", -1)

    /** Level the music stream was raised to; -1 when none is pending. */
    @JvmStatic
    fun speechVolumeRaisedLevel(c: Context): Int = prefs(c).getInt("speech_volume_raised", -1)

    /** Written with commit() before the stream changes, so a kill mid-speech still leaves the record. */
    @JvmStatic
    fun setSpeechVolumeRecovery(c: Context, savedLevel: Int, raisedLevel: Int) {
        prefs(c).edit()
            .putInt("speech_volume_saved", savedLevel)
            .putInt("speech_volume_raised", raisedLevel)
            .commit()
    }

    @JvmStatic
    fun clearSpeechVolumeRecovery(c: Context) {
        prefs(c).edit().remove("speech_volume_saved").remove("speech_volume_raised").apply()
    }

    /** Spoken answers show a short summary on the glasses HUD instead of the full text. */
    @JvmStatic
    fun hudCondensedAnswers(c: Context): Boolean = prefs(c).getBoolean("hud_condensed_answers", true)

    @JvmStatic
    fun setHudCondensedAnswers(c: Context, enabled: Boolean) {
        prefs(c).edit().putBoolean("hud_condensed_answers", enabled).apply()
    }

    @JvmStatic
    fun aiResponseMode(c: Context): String {
        return prefs(c).getString("ai_response_mode", "voice_and_visual") ?: "voice_and_visual"
    }

    @JvmStatic
    fun setAiResponseMode(c: Context, mode: String) {
        prefs(c).edit().putString("ai_response_mode", mode).apply()
    }

    @JvmStatic
    fun setTtsProvider(c: Context, providerId: String) {
        prefs(c).edit().putString(KEY_TTS_PROVIDER, providerId).apply()
    }

    @JvmStatic
    fun ttsEndpoint(c: Context): String {
        return prefs(c).getString("tts_http_endpoint", DEFAULT_HTTP_TTS_ENDPOINT) ?: DEFAULT_HTTP_TTS_ENDPOINT
    }

    @JvmStatic
    fun setTtsEndpoint(c: Context, endpoint: String) {
        prefs(c).edit().putString("tts_http_endpoint", endpoint).apply()
    }

    @JvmStatic
    fun ttsApiKey(c: Context): String {
        val key = "tts_http_api_key"
        val valStr = SecurePrefs.getSecret(c, key, "")
        if (valStr.isEmpty()) {
            val oldVal = prefs(c).getString(key, "") ?: ""
            if (oldVal.isNotEmpty()) {
                SecurePrefs.setSecret(c, key, oldVal)
                prefs(c).edit().remove(key).apply()
                return oldVal
            }
        }
        return valStr
    }

    @JvmStatic
    fun setTtsApiKey(c: Context, key: String) {
        val prefKey = "tts_http_api_key"
        SecurePrefs.setSecret(c, prefKey, key)
        prefs(c).edit().remove(prefKey).apply()
    }

    @JvmStatic
    fun ttsModel(c: Context): String {
        return prefs(c).getString("tts_http_model", "") ?: ""
    }

    @JvmStatic
    fun setTtsModel(c: Context, model: String) {
        prefs(c).edit().putString("tts_http_model", model).apply()
    }

    @JvmStatic
    fun ttsVoice(c: Context): String {
        return prefs(c).getString("tts_http_voice", "") ?: ""
    }

    @JvmStatic
    fun setTtsVoice(c: Context, voice: String) {
        prefs(c).edit().putString("tts_http_voice", voice).apply()
    }

    @JvmStatic
    fun persona(c: Context): String = prefs(c).getString("ai_persona", "aura") ?: "aura"

    @JvmStatic
    fun setPersona(c: Context, id: String) {
        prefs(c).edit().putString("ai_persona", id).apply()
    }

    /** Tarjetas proactivas en el HUD (agenda próxima, batería baja...). Opt-in: por defecto apagado. */
    @JvmStatic
    fun proactiveHudEnabled(c: Context): Boolean = prefs(c).getBoolean("proactive_hud_enabled", false)

    @JvmStatic
    fun setProactiveHudEnabled(c: Context, enabled: Boolean) {
        prefs(c).edit().putBoolean("proactive_hud_enabled", enabled).apply()
    }

    /** Tag BCP-47 configurado para la región/idioma del asistente (ej. "es-CO", "es-MX", "en-US"). */
    @JvmStatic
    fun userLocaleTag(c: Context): String {
        val raw = prefs(c).getString(KEY_USER_LOCALE_TAG, "")?.trim().orEmpty()
        return raw.ifBlank { DEFAULT_LOCALE_TAG }
    }

    @JvmStatic
    fun setUserLocaleTag(c: Context, tag: String) {
        val cleaned = tag.trim().ifBlank { DEFAULT_LOCALE_TAG }
        prefs(c).edit().putString(KEY_USER_LOCALE_TAG, cleaned).apply()
    }

    @JvmStatic
    fun userLocale(c: Context): Locale {
        val parsed = Locale.forLanguageTag(userLocaleTag(c))
        return if (parsed.language.isNotBlank()) parsed else Locale("es", "CO")
    }

    @JvmStatic
    fun userCurrencyCode(c: Context): String {
        val explicit = prefs(c).getString(KEY_USER_CURRENCY_CODE, "")?.trim()?.uppercase(Locale.US).orEmpty()
        if (explicit.isNotEmpty()) return explicit
        val locale = userLocale(c)
        return runCatching { Currency.getInstance(locale).currencyCode }.getOrNull() ?: DEFAULT_CURRENCY_CODE
    }

    @JvmStatic
    fun setUserCurrencyCode(c: Context, code: String) {
        val cleaned = code.trim().uppercase(Locale.US)
        prefs(c).edit().putString(KEY_USER_CURRENCY_CODE, cleaned).apply()
    }

    @JvmStatic
    fun userCurrencySymbol(c: Context): String {
        val locale = userLocale(c)
        val code = userCurrencyCode(c)
        return runCatching { Currency.getInstance(code).getSymbol(locale) }.getOrNull()?.ifBlank { "$" } ?: "$"
    }

    @JvmStatic
    fun systemPrompt(c: Context): String {
        val stored = prefs(c).getString("custom_system_prompt", null) ?: prefs(c).getString(KEY_SYSTEM_PROMPT, null)
        val locale = userLocale(c)
        val langTag = userLocaleTag(c)
        val langName = locale.getDisplayName(locale).replaceFirstChar {
            if (it.isLowerCase()) it.titlecase(locale) else it.toString()
        }.ifBlank { "Español (Colombia)" }
        val country = locale.getDisplayCountry(locale).ifBlank { "Colombia" }
        val currencyCode = userCurrencyCode(c)
        val currencySymbol = userCurrencySymbol(c)
        val tz = TimeZone.getDefault()
        val tzName = tz.id

        var template = stored?.ifBlank { null } ?: com.myvu.client.ai.AiClient.DEFAULT_SYSTEM_PROMPT
        if (stored.isNullOrBlank() && (!langTag.equals(DEFAULT_LOCALE_TAG, ignoreCase = true) || !currencyCode.equals(DEFAULT_CURRENCY_CODE, ignoreCase = true))) {
            template = template.replace(
                "Español de Colombia (es-CO, peso COP)",
                "$langName ($langTag, moneda $currencyCode)"
            )
        }

        val personaStyle = com.myvu.client.ai.Persona.fromId(persona(c)).styleInstruction
        return (if (personaStyle.isBlank()) template else template.trimEnd() + "\n\n" + personaStyle)
            .replace("{COUNTRY}", country)
            .replace("{CURRENCY_CODE}", currencyCode)
            .replace("{CURRENCY_SYMBOL}", currencySymbol)
            .replace("{TIMEZONE}", tzName)
            .replace("{STT_LANGUAGE}", langTag)
            .replace("{LOCALE}", langTag)
            .replace("{LANGUAGE}", langTag)
            .replace("{LANGUAGE_NAME}", langName)
    }

    @JvmStatic
    fun setSystemPrompt(c: Context, prompt: String) {
        val trimmed = prompt.trim()
        prefs(c).edit()
            .putString("custom_system_prompt", trimmed)
            .putString(KEY_SYSTEM_PROMPT, trimmed)
            .apply()
    }

    @JvmStatic
    fun weatherEnabled(c: Context): Boolean {
        return prefs(c).getBoolean(KEY_WEATHER_ENABLED, true)
    }

    @JvmStatic
    fun setWeatherEnabled(c: Context, enabled: Boolean) {
        prefs(c).edit().putBoolean(KEY_WEATHER_ENABLED, enabled).apply()
    }

    @JvmStatic
    fun ignoreSsl(c: Context): Boolean {
        return prefs(c).getBoolean("ai_ignore_ssl", false)
    }

    @JvmStatic
    fun setIgnoreSsl(c: Context, ignore: Boolean) {
        prefs(c).edit().putBoolean("ai_ignore_ssl", ignore).apply()
    }

    @JvmStatic
    fun brightness(c: Context): Int {
        return prefs(c).getInt("glasses_brightness", 2)
    }

    @JvmStatic
    fun setBrightness(c: Context, brightness: Int) {
        val clamped = brightness.coerceIn(1, 5)
        prefs(c).edit().putInt("glasses_brightness", clamped).apply()
    }

    @JvmStatic
    fun volume(c: Context): Int {
        return prefs(c).getInt("glasses_volume", 12)
    }

    @JvmStatic
    fun setVolume(c: Context, volume: Int) {
        val clamped = volume.coerceIn(0, 15)
        prefs(c).edit().putInt("glasses_volume", clamped).apply()
    }

    @JvmStatic
    fun standbyPosition(c: Context): Int {
        return prefs(c).getInt("glasses_standby_position", 0)
    }

    @JvmStatic
    fun setStandbyPosition(c: Context, position: Int) {
        val clamped = position.coerceIn(0, 3)
        prefs(c).edit().putInt("glasses_standby_position", clamped).apply()
    }

    @JvmStatic
    fun screenOffTime(c: Context): Int {
        return prefs(c).getInt("glasses_screen_off_time", 15)
    }

    @JvmStatic
    fun setScreenOffTime(c: Context, seconds: Int) {
        val clamped = seconds.coerceIn(3, 60)
        prefs(c).edit().putInt("glasses_screen_off_time", clamped).apply()
    }

    @JvmStatic
    fun notificationDuration(c: Context): Int {
        return prefs(c).getInt("notification_display_duration", 5)
    }

    @JvmStatic
    fun setNotificationDuration(c: Context, seconds: Int) {
        val clamped = seconds.coerceIn(1, 30)
        prefs(c).edit().putInt("notification_display_duration", clamped).apply()
    }

    @JvmStatic
    fun wifiEnabled(c: Context): Boolean {
        return prefs(c).getBoolean("system_wifi_enabled", false)
    }

    @JvmStatic
    fun setWifiEnabled(c: Context, enabled: Boolean) {
        prefs(c).edit().putBoolean("system_wifi_enabled", enabled).apply()
    }

    @JvmStatic
    fun zenModeEnabled(c: Context): Boolean {
        return prefs(c).getBoolean("system_zen_mode_enabled", false)
    }

    @JvmStatic
    fun setZenModeEnabled(c: Context, enabled: Boolean) {
        prefs(c).edit().putBoolean("system_zen_mode_enabled", enabled).apply()
    }

    @JvmStatic
    fun wearDetectionEnabled(c: Context): Boolean {
        return prefs(c).getBoolean("system_wear_detection_enabled", true)
    }

    @JvmStatic
    fun setWearDetectionEnabled(c: Context, enabled: Boolean) {
        prefs(c).edit().putBoolean("system_wear_detection_enabled", enabled).apply()
    }

    @JvmStatic
    fun musicTouchPanelEnabled(c: Context): Boolean {
        return prefs(c).getBoolean("system_music_tp_enabled", true)
    }

    @JvmStatic
    fun setMusicTouchPanelEnabled(c: Context, enabled: Boolean) {
        prefs(c).edit().putBoolean("system_music_tp_enabled", enabled).apply()
    }

    @JvmStatic
    fun airModeEnabled(c: Context): Boolean {
        return prefs(c).getBoolean("system_air_mode_enabled", false)
    }

    @JvmStatic
    fun setAirModeEnabled(c: Context, enabled: Boolean) {
        prefs(c).edit().putBoolean("system_air_mode_enabled", enabled).apply()
    }

    @JvmStatic
    fun weatherPlace(c: Context): String {
        return prefs(c).getString(KEY_WEATHER_PLACE, "") ?: ""
    }

    @JvmStatic
    fun setWeatherPlace(c: Context, place: String) {
        prefs(c).edit().putString(KEY_WEATHER_PLACE, place).apply()
    }

    @JvmStatic
    fun voiceWakeupEnabled(c: Context): Boolean {
        return prefs(c).getBoolean("voice_wakeup_enabled", false)
    }

    @JvmStatic
    fun setVoiceWakeupEnabled(c: Context, enabled: Boolean) {
        prefs(c).edit().putBoolean("voice_wakeup_enabled", enabled).apply()
    }

    @JvmStatic
    fun continuousDialogueEnabled(c: Context): Boolean {
        return prefs(c).getBoolean("continuous_dialogue_enabled", false)
    }

    @JvmStatic
    fun setContinuousDialogueEnabled(c: Context, enabled: Boolean) {
        prefs(c).edit().putBoolean("continuous_dialogue_enabled", enabled).apply()
    }

    @JvmStatic
    fun weatherIntervalMinutes(c: Context): Int {
        return prefs(c).getInt("weather_interval_minutes", 60)
    }

    @JvmStatic
    fun setWeatherIntervalMinutes(c: Context, minutes: Int) {
        val clamped = minutes.coerceIn(15, 720)
        prefs(c).edit().putInt("weather_interval_minutes", clamped).apply()
    }

    @JvmStatic
    fun loggingEnabled(c: Context): Boolean {
        val enabled = prefs(c).getBoolean("logging_enabled", true)
        LogBus.isEnabled = enabled
        return enabled
    }

    @JvmStatic
    fun setLoggingEnabled(c: Context, enabled: Boolean) {
        prefs(c).edit().putBoolean("logging_enabled", enabled).apply()
        LogBus.isEnabled = enabled
    }

    @JvmStatic
    fun glassesActionButtonAction(c: Context): String {
        return prefs(c).getString("glasses_action_button_action", "VOICE_AI_FIXED") ?: "VOICE_AI_FIXED"
    }

    @JvmStatic
    fun setGlassesActionButtonAction(c: Context, action: String) {
        prefs(c).edit().putString("glasses_action_button_action", action).apply()
    }

    @JvmStatic
    fun touchpadTapAction(c: Context): String {
        return prefs(c).getString("touchpad_tap_action", "none") ?: "none"
    }

    @JvmStatic
    fun setTouchpadTapAction(c: Context, action: String) {
        prefs(c).edit().putString("touchpad_tap_action", action).apply()
    }

    @JvmStatic
    fun touchpadDoubleTapAction(c: Context): String {
        return prefs(c).getString("touchpad_double_tap_action", "launch_gemini") ?: "launch_gemini"
    }

    @JvmStatic
    fun setTouchpadDoubleTapAction(c: Context, action: String) {
        prefs(c).edit().putString("touchpad_double_tap_action", action).apply()
    }

    @JvmStatic
    fun touchpadTripleTapAction(c: Context): String {
        return prefs(c).getString("touchpad_triple_tap_action", "phone_assistant") ?: "phone_assistant"
    }

    @JvmStatic
    fun setTouchpadTripleTapAction(c: Context, action: String) {
        prefs(c).edit().putString("touchpad_triple_tap_action", action).apply()
    }

    @JvmStatic
    fun touchpadSwipeForwardAction(c: Context): String {
        return prefs(c).getString("touchpad_swipe_forward_action", "media_next") ?: "media_next"
    }

    @JvmStatic
    fun setTouchpadSwipeForwardAction(c: Context, action: String) {
        prefs(c).edit().putString("touchpad_swipe_forward_action", action).apply()
    }

    @JvmStatic
    fun touchpadSwipeBackwardAction(c: Context): String {
        return prefs(c).getString("touchpad_swipe_backward_action", "media_prev") ?: "media_prev"
    }

    @JvmStatic
    fun setTouchpadSwipeBackwardAction(c: Context, action: String) {
        prefs(c).edit().putString("touchpad_swipe_backward_action", action).apply()
    }

    @JvmStatic
    fun touchpadLongPressAction(c: Context): String {
        return prefs(c).getString("touchpad_long_press_action", "ai_assistant") ?: "ai_assistant"
    }

    @JvmStatic
    fun setTouchpadLongPressAction(c: Context, action: String) {
        prefs(c).edit().putString("touchpad_long_press_action", action).apply()
    }

    /** How AI-initiated sensitive actions (send message, call) are gated. See SensitiveActionGate. */
    @JvmStatic
    fun actionPolicy(c: Context): com.myvu.client.ai.ActionPolicy {
        val raw = prefs(c).getString("ai_action_policy", null)
        return com.myvu.client.ai.ActionPolicy.values().firstOrNull { it.name == raw }
            ?: com.myvu.client.ai.ActionPolicy.CONFIRM_SENSITIVE
    }

    @JvmStatic
    fun setActionPolicy(c: Context, policy: com.myvu.client.ai.ActionPolicy) {
        prefs(c).edit().putString("ai_action_policy", policy.name).apply()
    }

    @JvmStatic
    fun autoReconnectEnabled(c: Context): Boolean {
        return prefs(c).getBoolean(KEY_AUTO_RECONNECT, true)
    }

    @JvmStatic
    fun setAutoReconnectEnabled(c: Context, enabled: Boolean) {
        prefs(c).edit().putBoolean(KEY_AUTO_RECONNECT, enabled).apply()
    }

    // --- Memoria Espacial: Estacionamiento ---

    @JvmStatic
    fun setParkingLocation(c: Context, lat: Double, lon: Double, note: String = "") {
        prefs(c).edit()
            .putString("spatial_parking_lat", lat.toString())
            .putString("spatial_parking_lon", lon.toString())
            .putLong("spatial_parking_time", System.currentTimeMillis())
            .putString("spatial_parking_note", note)
            .apply()
    }

    @JvmStatic
    fun parkingLatitude(c: Context): Double {
        return prefs(c).getString("spatial_parking_lat", null)?.toDoubleOrNull() ?: 0.0
    }

    @JvmStatic
    fun parkingLongitude(c: Context): Double {
        return prefs(c).getString("spatial_parking_lon", null)?.toDoubleOrNull() ?: 0.0
    }

    @JvmStatic
    fun parkingTime(c: Context): Long {
        return prefs(c).getLong("spatial_parking_time", 0L)
    }

    @JvmStatic
    fun parkingNote(c: Context): String {
        return prefs(c).getString("spatial_parking_note", "") ?: ""
    }

    @JvmStatic
    fun clearParkingLocation(c: Context) {
        prefs(c).edit()
            .remove("spatial_parking_lat")
            .remove("spatial_parking_lon")
            .remove("spatial_parking_time")
            .remove("spatial_parking_note")
            .apply()
    }

    // --- Rutinas y Modos Activos ---

    @JvmStatic
    fun activeRoutineMode(c: Context): String {
        return prefs(c).getString("active_routine_mode", "none") ?: "none"
    }

    @JvmStatic
    fun setActiveRoutineMode(c: Context, mode: String) {
        prefs(c).edit().putString("active_routine_mode", mode).apply()
    }

    // --- Audio Routing para Gemini ---

    private const val KEY_GEMINI_FORCE_SCO = "gemini_force_sco"
    private const val KEY_GEMINI_KEEP_LIVE_AUDIO_ON_SCREEN_OFF = "gemini_keep_live_audio_on_screen_off"
    private const val KEY_GEMINI_LIVE_TIMEOUT_MINUTES = "gemini_live_timeout_min"

    @JvmStatic
    fun isGeminiForceScoEnabled(c: Context): Boolean {
        return prefs(c).getBoolean(KEY_GEMINI_FORCE_SCO, true)
    }

    @JvmStatic
    fun setGeminiForceScoEnabled(c: Context, enabled: Boolean) {
        prefs(c).edit().putBoolean(KEY_GEMINI_FORCE_SCO, enabled).apply()
    }

    @JvmStatic
    fun isGeminiKeepLiveAudioOnScreenOff(c: Context): Boolean {
        return prefs(c).getBoolean(KEY_GEMINI_KEEP_LIVE_AUDIO_ON_SCREEN_OFF, true)
    }

    @JvmStatic
    fun setGeminiKeepLiveAudioOnScreenOff(c: Context, enabled: Boolean) {
        prefs(c).edit().putBoolean(KEY_GEMINI_KEEP_LIVE_AUDIO_ON_SCREEN_OFF, enabled).apply()
    }

    @JvmStatic
    fun geminiLiveScoTimeoutMinutes(c: Context): Int {
        return prefs(c).getInt(KEY_GEMINI_LIVE_TIMEOUT_MINUTES, 15).coerceIn(1, 60)
    }

    @JvmStatic
    fun setGeminiLiveScoTimeoutMinutes(c: Context, minutes: Int) {
        prefs(c).edit().putInt(KEY_GEMINI_LIVE_TIMEOUT_MINUTES, minutes.coerceIn(1, 60)).apply()
    }

    // --- Temporizador de Bloqueo de Pantalla tras Acciones ---

    private const val KEY_SCREEN_RELOCK_TIMEOUT_SECONDS = "screen_relock_timeout_sec"
    const val DEFAULT_SCREEN_RELOCK_TIMEOUT_SECONDS = 60

    @JvmStatic
    fun screenReLockTimeoutSeconds(c: Context): Int {
        return prefs(c).getInt(KEY_SCREEN_RELOCK_TIMEOUT_SECONDS, DEFAULT_SCREEN_RELOCK_TIMEOUT_SECONDS)
    }

    @JvmStatic
    fun setScreenReLockTimeoutSeconds(c: Context, seconds: Int) {
        val clamped = seconds.coerceIn(15, 600)
        prefs(c).edit().putInt(KEY_SCREEN_RELOCK_TIMEOUT_SECONDS, clamped).apply()
    }

    // --- Modo de Interfaz (Claro / Oscuro / Sistema) ---

    private const val KEY_THEME_MODE = "ui_theme_mode"
    const val THEME_MODE_SYSTEM = "system"
    const val THEME_MODE_LIGHT = "light"
    const val THEME_MODE_DARK = "dark"

    @JvmStatic
    fun themeMode(c: Context): String {
        return prefs(c).getString(KEY_THEME_MODE, THEME_MODE_SYSTEM) ?: THEME_MODE_SYSTEM
    }

    @JvmStatic
    fun setThemeMode(c: Context, mode: String) {
        prefs(c).edit().putString(KEY_THEME_MODE, mode).apply()
        applyTheme(c)
    }

    @JvmStatic
    fun applyTheme(c: Context) {
        val mode = themeMode(c)
        val nightMode = when (mode) {
            THEME_MODE_LIGHT -> androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_NO
            THEME_MODE_DARK -> androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_YES
            else -> androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
        }
        androidx.appcompat.app.AppCompatDelegate.setDefaultNightMode(nightMode)
    }
}
