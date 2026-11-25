package com.myvu.client.ui

import com.myvu.client.core.errors.userMessage
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.widget.ArrayAdapter
import android.widget.AutoCompleteTextView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.gms.auth.api.signin.GoogleSignIn
import com.google.android.gms.common.api.ApiException
import com.google.android.material.button.MaterialButton
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.slider.Slider
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import com.myvu.client.R
import com.myvu.client.ai.AiClient
import com.myvu.client.ai.AiProvider
import com.myvu.client.ai.AiResponseMode
import com.myvu.client.ai.SttProvider
import com.myvu.client.ai.TtsProvider
import com.myvu.client.app.feature.GestureAction
import com.myvu.client.app.feature.SystemSettings
import com.myvu.client.app.feature.TouchGestureManager
import com.myvu.client.core.BackupManager
import com.myvu.client.core.GlassesConfig
import com.myvu.client.core.GoogleDriveSyncHelper
import com.myvu.client.core.LogBus
import com.myvu.client.core.Prefs
import com.myvu.client.core.TotalDisconnectHelper
import com.myvu.client.service.MyvuService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class SettingsActivity : AppCompatActivity() {

    private lateinit var layApiKey: TextInputLayout
    private lateinit var layModel: TextInputLayout
    private lateinit var layAiEndpoint: TextInputLayout
    private lateinit var laySttApiKey: TextInputLayout
    private lateinit var laySttEndpoint: TextInputLayout
    private lateinit var laySttModel: TextInputLayout
    private lateinit var layTtsEndpoint: TextInputLayout
    private lateinit var layTtsApiKey: TextInputLayout
    private lateinit var layTtsModel: TextInputLayout
    private lateinit var layTtsVoice: TextInputLayout


    // Backup & Cloud Sync UI
    private var txtGoogleAccountName: TextView? = null
    private var txtCloudBackupTime: TextView? = null
    private var btnConnectGoogleDrive: MaterialButton? = null
    private var btnGenerateBackup: MaterialButton? = null
    private var btnRestoreBackup: MaterialButton? = null
    private var progressBackup: ProgressBar? = null
    private var txtBackupStatus: TextView? = null

    private val googleWebAuthLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == RESULT_OK) {
            updateGoogleDriveUi()
            Toast.makeText(this, "¡Google Drive vinculado exitosamente!", Toast.LENGTH_SHORT).show()
        }
    }

    private val googleSignInLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val task = GoogleSignIn.getSignedInAccountFromIntent(result.data)
        try {
            val account = task.getResult(ApiException::class.java)
            if (account != null) {
                Toast.makeText(this, "Conectado a Google Drive: ${account.email}", Toast.LENGTH_SHORT).show()
                updateGoogleDriveUi()
            }
        } catch (e: Exception) {
            LogBus.error("Google Sign-In failed", e)
            Toast.makeText(this, "Error Play Services. ${e.userMessage("SettingsActivity")}\nUsa 'Conexión Web' o 'Token'.", Toast.LENGTH_LONG).show()
            updateGoogleDriveUi()
        }
    }

    private val restoreFilePickerLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            performRestoreFromUri(uri)
        }
    }

    private lateinit var txtApiKey: TextInputEditText
    private lateinit var txtModel: TextInputEditText
    private lateinit var txtAiEndpoint: TextInputEditText
    private lateinit var txtSttApiKey: TextInputEditText
    private lateinit var txtSttEndpoint: TextInputEditText
    private lateinit var txtSttModel: TextInputEditText
    private lateinit var txtTtsEndpoint: TextInputEditText
    private lateinit var txtTtsApiKey: TextInputEditText
    private lateinit var txtTtsModel: TextInputEditText
    private lateinit var txtTtsVoice: TextInputEditText

    private var chkIgnoreSsl: MaterialSwitch? = null

    private lateinit var aiProvider: AiProvider
    private lateinit var sttProvider: SttProvider
    private lateinit var ttsProvider: TtsProvider
    private var bindingAi: Boolean = false
    private var bindingStt: Boolean = false
    private var bindingTts: Boolean = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        com.myvu.client.core.LockScreenHelper.setupShowWhenLocked(this)
        setContentView(R.layout.activity_settings)
        // La configuración de IA vive ahora en AiSettingsActivity (Compose); la tarjeta antigua queda oculta
        // solo porque el resto de esta pantalla aún enlaza sus vistas.
        findViewById<View>(R.id.cardAiProvider)?.visibility = View.GONE
        com.myvu.client.core.EdgeToEdgeHelper.padSystemBars(this)
        bindViews()
        configureProviderSelectors()
        configureThemeSelector()
        bindStoredValues()
        configurePersistence()
        configureButtons()
        setupBackupRestoreUi()
        setupLockScreenSettings()
        configureAutoSendUi()
    }

    private fun configureThemeSelector() {
        val btnThemeSystem: MaterialButton? = findViewById(R.id.btnThemeSystem)
        val btnThemeLight: MaterialButton? = findViewById(R.id.btnThemeLight)
        val btnThemeDark: MaterialButton? = findViewById(R.id.btnThemeDark)

        fun updateButtons() {
            val current = Prefs.themeMode(this)
            btnThemeSystem?.strokeWidth = if (current == Prefs.THEME_MODE_SYSTEM) 3 else 1
            btnThemeLight?.strokeWidth = if (current == Prefs.THEME_MODE_LIGHT) 3 else 1
            btnThemeDark?.strokeWidth = if (current == Prefs.THEME_MODE_DARK) 3 else 1
        }

        updateButtons()

        btnThemeSystem?.setOnClickListener {
            Prefs.setThemeMode(this, Prefs.THEME_MODE_SYSTEM)
            updateButtons()
            Toast.makeText(this, "Tema automático (sigue el sistema)", Toast.LENGTH_SHORT).show()
            recreate()
        }
        btnThemeLight?.setOnClickListener {
            Prefs.setThemeMode(this, Prefs.THEME_MODE_LIGHT)
            updateButtons()
            Toast.makeText(this, "Modo Claro activado", Toast.LENGTH_SHORT).show()
            recreate()
        }
        btnThemeDark?.setOnClickListener {
            Prefs.setThemeMode(this, Prefs.THEME_MODE_DARK)
            updateButtons()
            Toast.makeText(this, "Modo Oscuro activado", Toast.LENGTH_SHORT).show()
            recreate()
        }
    }


    private fun bindViews() {
        layApiKey = findViewById(R.id.layApiKey)
        layModel = findViewById(R.id.layModel)
        layAiEndpoint = findViewById(R.id.layAiEndpoint)
        chkIgnoreSsl = findViewById(R.id.chkIgnoreSsl)
        laySttApiKey = findViewById(R.id.laySttApiKey)
        laySttEndpoint = findViewById(R.id.laySttEndpoint)
        laySttModel = findViewById(R.id.laySttModel)
        layTtsEndpoint = findViewById(R.id.layTtsEndpoint)
        layTtsApiKey = findViewById(R.id.layTtsApiKey)
        layTtsModel = findViewById(R.id.layTtsModel)
        layTtsVoice = findViewById(R.id.layTtsVoice)

        txtApiKey = findViewById(R.id.txtApiKey)
        txtModel = findViewById(R.id.txtModel)
        txtAiEndpoint = findViewById(R.id.txtAiEndpoint)
        txtSttApiKey = findViewById(R.id.txtSttApiKey)
        txtSttEndpoint = findViewById(R.id.txtSttEndpoint)
        txtSttModel = findViewById(R.id.txtSttModel)
        txtTtsEndpoint = findViewById(R.id.txtTtsEndpoint)
        txtTtsApiKey = findViewById(R.id.txtTtsApiKey)
        txtTtsModel = findViewById(R.id.txtTtsModel)
        txtTtsVoice = findViewById(R.id.txtTtsVoice)


        // Backup views
        txtGoogleAccountName = findViewById(R.id.txtGoogleAccountName)
        txtCloudBackupTime = findViewById(R.id.txtCloudBackupTime)
        btnConnectGoogleDrive = findViewById(R.id.btnConnectGoogleDrive)
        btnGenerateBackup = findViewById(R.id.btnGenerateBackup)
        btnRestoreBackup = findViewById(R.id.btnRestoreBackup)
        progressBackup = findViewById(R.id.progressBackup)
        txtBackupStatus = findViewById(R.id.txtBackupStatus)

        setupUserProfileControls()
    }

    private val providerClickListener = View.OnClickListener { v ->
        aiProvider = aiProviderFor(v.id)
        Prefs.setAiProvider(this@SettingsActivity, aiProvider.id)
        bindAiFields()
    }

    private fun configureProviderSelectors() {
        aiProvider = AiProvider.fromId(Prefs.aiProvider(this))
        val buttonIds = intArrayOf(
            R.id.btnProviderOpenai, R.id.btnProviderClaude, R.id.btnProviderGroq,
            R.id.btnProviderNvidia, R.id.btnProviderLocal
        )
        for (id in buttonIds) {
            findViewById<View?>(id)?.setOnClickListener(providerClickListener)
        }

        val swUseAndroidStt: com.google.android.material.materialswitch.MaterialSwitch? = findViewById(R.id.swUseAndroidStt)
        swUseAndroidStt?.isChecked = Prefs.useAndroidStt(this)
        swUseAndroidStt?.setOnCheckedChangeListener { _, isChecked ->
            Prefs.setUseAndroidStt(this, isChecked)
        }

        sttProvider = SttProvider.fromId(Prefs.sttProvider(this))
        val sttGroup: MaterialButtonToggleGroup = findViewById(R.id.btnSttProviderGroup)
        sttGroup.check(
            when (sttProvider) {
                SttProvider.LOCAL -> R.id.btnSttLocal
                SttProvider.WHISPER_CPP -> R.id.btnSttWhisperCpp
                else -> R.id.btnSttGroq
            }
        )
        sttGroup.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked) return@addOnButtonCheckedListener
            sttProvider = when (checkedId) {
                R.id.btnSttLocal -> SttProvider.LOCAL
                R.id.btnSttWhisperCpp -> SttProvider.WHISPER_CPP
                else -> SttProvider.GROQ
            }
            Prefs.setSttProvider(this, sttProvider.id)
            bindSttFields()
        }
        bindSttFields()

        ttsProvider = TtsProvider.fromId(Prefs.ttsProvider(this))
        val ttsGroup: MaterialButtonToggleGroup = findViewById(R.id.btnTtsProviderGroup)
        ttsGroup.check(if (ttsProvider == TtsProvider.HTTP) R.id.btnTtsHttp else R.id.btnTtsSystem)
        ttsGroup.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked) return@addOnButtonCheckedListener
            ttsProvider = if (checkedId == R.id.btnTtsHttp) TtsProvider.HTTP else TtsProvider.SYSTEM
            Prefs.setTtsProvider(this, ttsProvider.id)
            bindTtsFields()
        }
    }

    private fun bindStoredValues() {
        bindAiFields()
        bindSttFields()
        bindTtsFields()
    }

    private fun configurePersistence() {
        persist(txtApiKey) { value ->
            if (!bindingAi) Prefs.setAiApiKey(this, aiProvider.id, value)
        }
        persist(txtModel) { value ->
            if (!bindingAi) Prefs.setAiModel(this, aiProvider.id, value.trim())
        }
        persist(txtAiEndpoint) { value ->
            if (!bindingAi) Prefs.setAiEndpoint(this, aiProvider.id, value.trim())
        }
        persist(txtSttApiKey) { value ->
            if (!bindingStt) Prefs.setSttApiKey(this, sttProvider.id, value)
        }
        persist(txtSttEndpoint) { value ->
            if (!bindingStt) Prefs.setSttEndpoint(this, sttProvider.id, value.trim())
        }
        persist(txtSttModel) { value ->
            if (!bindingStt) Prefs.setSttModel(this, sttProvider.id, value.trim())
        }
        persist(txtTtsEndpoint) { value ->
            if (!bindingTts) Prefs.setTtsEndpoint(this, value.trim())
        }
        persist(txtTtsApiKey) { value ->
            if (!bindingTts) Prefs.setTtsApiKey(this, value)
        }
        persist(txtTtsModel) { value ->
            if (!bindingTts) Prefs.setTtsModel(this, value.trim())
        }
        persist(txtTtsVoice) { value ->
            if (!bindingTts) Prefs.setTtsVoice(this, value.trim())
        }
        chkIgnoreSsl?.setOnCheckedChangeListener { _, isChecked ->
            Prefs.setIgnoreSsl(this, isChecked)
        }
    }

    private fun configureButtons() {
        wireWeather()
        wireMirror()
        wireActionPolicy()
        wireSpeechAndNotificationSliders()
        wireLogging()
        wireAutoReLock()
        findViewById<View>(R.id.btnPickApps).setOnClickListener {
            startActivity(Intent(this, NotificationAppsActivity::class.java))
        }
        val navigateToDashboard = {
            if (isTaskRoot) {
                val intent = Intent(this, com.myvu.client.ui.chat.ChatActivity::class.java)
                intent.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                startActivity(intent)
            }
            finish()
        }
        findViewById<View>(R.id.btnSettingsBack).setOnClickListener { navigateToDashboard() }
        findViewById<View?>(R.id.btnSettingsDrawer)?.setOnClickListener { navigateToDashboard() }
        findViewById<View?>(R.id.btnOpenGlassesSettings)?.setOnClickListener {
            val mac = Prefs.targetMac(this)
            GlassesSettingsActivity.start(this, mac, "Gafas Meizu MYVU")
        }
        findViewById<View?>(R.id.btnOpenHeadphoneSettings)?.setOnClickListener {
            HeadphoneSettingsActivity.start(this)
        }
        findViewById<View?>(R.id.btnOpenDeviceManager)?.setOnClickListener {
            DeviceManagementBottomSheet.show(supportFragmentManager)
        }
        findViewById<View?>(R.id.btnSettingsDevices)?.setOnClickListener {
            DeviceManagementBottomSheet.show(supportFragmentManager)
        }
        wireServiceMasterToggle()
    }

    private fun wireServiceMasterToggle() {
        val swService: MaterialSwitch? = findViewById(R.id.swSettingsMasterService)
        val btnTotalDisconnect: View? = findViewById(R.id.btnSettingsTotalDisconnect)

        swService?.isChecked = Prefs.autoReconnectEnabled(this)
        swService?.setOnClickListener {
            val isChecked = (it as MaterialSwitch).isChecked
            if (isChecked) {
                LogBus.log("Settings: Activando servicios en segundo plano y reconexión...")
                Prefs.setAutoReconnectEnabled(this, true)
                val intent = Intent(this, MyvuService::class.java).apply {
                    action = MyvuService.ACTION_START
                }
                startForegroundService(intent)
                Toast.makeText(this, "Servicios en segundo plano activados", Toast.LENGTH_SHORT).show()
            } else {
                LogBus.log("Settings: Inactivando servicios en segundo plano...")
                TotalDisconnectHelper.performTotalDisconnect(this) {
                    swService.isChecked = false
                }
            }
        }

        btnTotalDisconnect?.setOnClickListener {
            TotalDisconnectHelper.performTotalDisconnect(this) {
                swService?.isChecked = false
            }
        }
    }

    private fun wireAutoReLock() {
        val sliderReLock: Slider? = findViewById(R.id.sliderScreenReLockTimeout)
        val lblReLock: TextView? = findViewById(R.id.lblScreenReLockTimeout)
        val currentReLockSeconds = Prefs.screenReLockTimeoutSeconds(this)

        fun formatReLockText(sec: Int): String {
            return if (sec % 60 == 0) {
                val mins = sec / 60
                "Tiempo para volver a bloquear: ${sec}s (${mins} ${if (mins == 1) "minuto" else "minutos"})"
            } else {
                "Tiempo para volver a bloquear: ${sec}s"
            }
        }

        if (sliderReLock != null) {
            sliderReLock.value = currentReLockSeconds.toFloat()
            lblReLock?.text = formatReLockText(currentReLockSeconds)
            sliderReLock.addOnChangeListener { _, value, _ ->
                val valInt = value.toInt()
                Prefs.setScreenReLockTimeoutSeconds(this, valInt)
                lblReLock?.text = formatReLockText(valInt)
            }
        }
    }

    private fun wireLogging() {
        val sw: MaterialSwitch? = findViewById(R.id.swLogging)
        if (sw != null) {
            sw.isChecked = Prefs.loggingEnabled(this)
            sw.setOnCheckedChangeListener { _, checked ->
                Prefs.setLoggingEnabled(this, checked)
            }
        }
        findViewById<View>(R.id.btnOpenActivityLog)?.setOnClickListener {
            startActivity(Intent(this, ActivityLogActivity::class.java))
        }
    }

    private fun wireSpeechAndNotificationSliders() {
        val rateLabel: TextView? = findViewById(R.id.lblTtsSpeechRate)
        findViewById<com.google.android.material.slider.Slider?>(R.id.sliderTtsSpeechRate)?.let { slider ->
            val rate = Prefs.ttsSpeechRate(this)
            slider.value = (Math.round(rate * 20f) / 20f).coerceIn(slider.valueFrom, slider.valueTo)
            rateLabel?.text = String.format(java.util.Locale("es", "CO"), "Velocidad de voz: %.2fx", slider.value)
            slider.addOnChangeListener { _, value, fromUser ->
                rateLabel?.text = String.format(java.util.Locale("es", "CO"), "Velocidad de voz: %.2fx", value)
                if (fromUser) Prefs.setTtsSpeechRate(this, value)
            }
        }
        val wordsLabel: TextView? = findViewById(R.id.lblNotificationMaxWords)
        findViewById<com.google.android.material.slider.Slider?>(R.id.sliderNotificationMaxWords)?.let { slider ->
            val words = Prefs.notificationMaxWords(this)
            slider.value = (Math.round(words / 5f) * 5f).coerceIn(slider.valueFrom, slider.valueTo)
            wordsLabel?.text = "Resumir notificaciones a ${slider.value.toInt()} palabras"
            slider.addOnChangeListener { _, value, fromUser ->
                wordsLabel?.text = "Resumir notificaciones a ${value.toInt()} palabras"
                if (fromUser) Prefs.setNotificationMaxWords(this, value.toInt())
            }
        }
        findViewById<com.google.android.material.materialswitch.MaterialSwitch?>(R.id.swNotifDuck)?.let { sw ->
            sw.isChecked = Prefs.notifDuckEnabled(this)
            sw.setOnCheckedChangeListener { _, checked -> Prefs.setNotifDuckEnabled(this, checked) }
        }
        findViewById<com.google.android.material.materialswitch.MaterialSwitch?>(R.id.swNotifBoost)?.let { sw ->
            sw.isChecked = Prefs.notifBoostEnabled(this)
            sw.setOnCheckedChangeListener { _, checked -> Prefs.setNotifBoostEnabled(this, checked) }
        }
        val boostLabel: TextView? = findViewById(R.id.lblNotifBoostPercent)
        findViewById<com.google.android.material.slider.Slider?>(R.id.sliderNotifBoostPercent)?.let { slider ->
            val percent = Prefs.notifBoostPercent(this)
            slider.value = (Math.round(percent / 5f) * 5f).coerceIn(slider.valueFrom, slider.valueTo)
            boostLabel?.text = "Volumen de la voz: ${slider.value.toInt()}% del máximo"
            slider.addOnChangeListener { _, value, fromUser ->
                boostLabel?.text = "Volumen de la voz: ${value.toInt()}% del máximo"
                if (fromUser) Prefs.setNotifBoostPercent(this, value.toInt())
            }
        }
    }

    /** On: CONFIRM_SENSITIVE (default). Off: ALLOW_ALL, after an explicit warning. */
    private fun wireActionPolicy() {
        val sw: MaterialSwitch = findViewById(R.id.swConfirmSensitiveActions) ?: return
        sw.isChecked = Prefs.actionPolicy(this) != com.myvu.client.ai.ActionPolicy.ALLOW_ALL
        sw.setOnCheckedChangeListener { _, checked ->
            if (checked) {
                Prefs.setActionPolicy(this, com.myvu.client.ai.ActionPolicy.CONFIRM_SENSITIVE)
                return@setOnCheckedChangeListener
            }
            AlertDialog.Builder(this)
                .setTitle("Desactivar confirmación")
                .setMessage("La IA podrá enviar mensajes y hacer llamadas sin preguntarte. Un mensaje o una página que la IA lea podría intentar engañarla para enviar algo en tu nombre.\n\n¿Desactivar de todos modos?")
                .setPositiveButton("Desactivar") { _, _ ->
                    Prefs.setActionPolicy(this, com.myvu.client.ai.ActionPolicy.ALLOW_ALL)
                }
                .setNegativeButton("Cancelar") { _, _ -> sw.isChecked = true }
                .setOnCancelListener { sw.isChecked = true }
                .show()
        }
    }

    private fun wireMirror() {
        val sw: MaterialSwitch? = findViewById(R.id.swMirror)
        if (sw != null) {
            sw.isChecked = Prefs.mirrorEnabled(this)
            sw.setOnCheckedChangeListener { _, checked ->
                Prefs.setMirrorEnabled(this, checked)
            }
        }
    }

    private fun bindAiFields() {
        bindingAi = true
        val local = aiProvider == AiProvider.LOCAL

        val selectedId = aiButtonFor(aiProvider)
        val buttonIds = intArrayOf(
            R.id.btnProviderOpenai, R.id.btnProviderClaude, R.id.btnProviderGroq,
            R.id.btnProviderNvidia, R.id.btnProviderLocal
        )
        for (id in buttonIds) {
            val btn: MaterialButton? = findViewById(id)
            btn?.alpha = if (id == selectedId) 1.0f else 0.45f
        }

        layApiKey.visibility = View.VISIBLE
        layModel.visibility = View.VISIBLE
        layAiEndpoint.visibility = if (local) View.VISIBLE else View.GONE
        chkIgnoreSsl?.let {
            it.visibility = if (local) View.VISIBLE else View.GONE
            it.isChecked = Prefs.ignoreSsl(this)
        }

        layApiKey.hint = aiProvider.label + " API key"
        layApiKey.helperText = if (local) "Token Opcional (si tu servidor local requiere autenticación Bearer)" else "Create one at " + aiProvider.console
        layAiEndpoint.hint = "URL Endpoint API (OpenAI Compatible)"
        layModel.helperText = if (local) "Opcional: ID de modelo expuesto en el servidor local" else "Blank uses " + aiProvider.defaultModel
        txtApiKey.setText(Prefs.aiApiKey(this, aiProvider.id))
        txtModel.setText(Prefs.aiModel(this, aiProvider.id))
        txtAiEndpoint.setText(Prefs.aiEndpoint(this, aiProvider.id))
        bindingAi = false
    }

    private fun bindSttFields() {
        bindingStt = true
        val local = sttProvider == SttProvider.LOCAL
        val whisperCpp = sttProvider == SttProvider.WHISPER_CPP
        val isLocalOrWhisperCpp = local || whisperCpp

        laySttApiKey.visibility = View.VISIBLE
        laySttModel.visibility = View.VISIBLE
        laySttEndpoint.visibility = if (isLocalOrWhisperCpp) View.VISIBLE else View.GONE

        laySttApiKey.hint = if (whisperCpp) "Whisper.cpp Token / Bearer Key (Opcional)" else sttProvider.label + " API key"
        laySttApiKey.helperText = if (isLocalOrWhisperCpp) {
            "Opcional (si tu servidor local requiere token Bearer)"
        } else {
            "Obtén una key gratuita en console.groq.com"
        }
        laySttEndpoint.hint = if (whisperCpp) "URL Endpoint whisper-server (default: http://127.0.0.1:8282/v1/audio/transcriptions)" else "URL Endpoint STT Local"
        laySttModel.helperText = if (whisperCpp) "Opcional/Omitir: Modelo predeterminado cargado por whisper-server" else "Dejar en blanco para usar " + sttProvider.defaultModel
        txtSttApiKey.setText(Prefs.sttApiKey(this, sttProvider.id))
        txtSttEndpoint.setText(Prefs.sttEndpoint(this, sttProvider.id))
        txtSttModel.setText(Prefs.sttModel(this, sttProvider.id))
        bindingStt = false
    }

    private fun bindTtsFields() {
        bindingTts = true
        val http = ttsProvider == TtsProvider.HTTP
        val visibility = if (http) View.VISIBLE else View.GONE
        layTtsEndpoint.visibility = visibility
        layTtsApiKey.visibility = visibility
        layTtsModel.visibility = visibility
        layTtsVoice.visibility = visibility
        txtTtsEndpoint.setText(Prefs.ttsEndpoint(this))
        txtTtsApiKey.setText(Prefs.ttsApiKey(this))
        txtTtsModel.setText(Prefs.ttsModel(this))
        txtTtsVoice.setText(Prefs.ttsVoice(this))
        bindingTts = false
    }

    override fun onResume() {
        super.onResume()
        findViewById<MaterialSwitch?>(R.id.swSettingsMasterService)?.isChecked = Prefs.autoReconnectEnabled(this)
        val count = Prefs.allowedPackages(this).size
        findViewById<TextView>(R.id.txtAllowedSummary).text = if (count == 0) {
            "No apps selected — nothing is mirrored"
        } else {
            "$count app${if (count == 1) "" else "s"} selected"
        }
        updateAutoSendStatus()
    }

    private fun configureAutoSendUi() {
        findViewById<View>(R.id.btnOpenAccessibilitySettings)?.setOnClickListener {
            try {
                val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                startActivity(intent)
            } catch (e: Exception) {
                Toast.makeText(this, "No se pudo abrir Ajustes de Accesibilidad", Toast.LENGTH_SHORT).show()
            }
        }
        findViewById<View>(R.id.btnCopyAdbSettings)?.setOnClickListener {
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            val clip = ClipData.newPlainText("MYVU ADB Command", com.myvu.client.service.AutoSendAccessibilityService.ADB_GRANT_COMMAND)
            clipboard?.setPrimaryClip(clip)
            Toast.makeText(this, "Comando ADB copiado al portapapeles", Toast.LENGTH_LONG).show()
        }
    }

    private fun updateAutoSendStatus() {
        val isEnabled = com.myvu.client.service.AutoSendAccessibilityService.isAccessibilityServiceEnabled(this)
        val txtStatus = findViewById<TextView>(R.id.txtAutoSendStatus)
        if (txtStatus != null) {
            if (isEnabled) {
                txtStatus.text = "Activo"
                txtStatus.setTextColor(android.graphics.Color.parseColor("#4CAF50"))
            } else {
                txtStatus.text = "Inactivo"
                txtStatus.setTextColor(android.graphics.Color.parseColor("#FFB74D"))
            }
        }
    }

    private fun wireWeather() {
        val sw: MaterialSwitch = findViewById(R.id.swWeather)
        val place: TextInputEditText = findViewById(R.id.txtWeatherPlace)
        val sliderInterval: Slider? = findViewById(R.id.sliderWeatherInterval)
        val lblInterval: TextView? = findViewById(R.id.lblWeatherInterval)

        sw.isChecked = Prefs.weatherEnabled(this)
        place.setText(Prefs.weatherPlace(this))

        val currentInterval = Prefs.weatherIntervalMinutes(this)
        if (sliderInterval != null) {
            sliderInterval.value = currentInterval.toFloat()
            lblInterval?.text = "Sync interval: $currentInterval min (Default: 60 min)"
            sliderInterval.addOnChangeListener { _, value, _ ->
                val min = value.toInt()
                Prefs.setWeatherIntervalMinutes(this, min)
                lblInterval?.text = "Sync interval: $min min (Default: 60 min)"
            }
        }

        sw.setOnCheckedChangeListener { _, checked ->
            Prefs.setWeatherEnabled(this, checked)
            if (checked) syncWeatherNow(false)
        }
        persist(place) { v -> Prefs.setWeatherPlace(this, v) }
        findViewById<View>(R.id.btnSyncWeather).setOnClickListener { syncWeatherNow(true) }
    }

    private fun syncWeatherNow(announce: Boolean) {
        val c = MyvuService.activeConnection()
        if (c == null) {
            if (announce) {
                Toast.makeText(this, "Connect to the glasses first", Toast.LENGTH_SHORT).show()
            }
            return
        }
        c.syncWeatherNow()
        if (announce) Toast.makeText(this, "Syncing weather…", Toast.LENGTH_SHORT).show()
    }



    // ==================== BACKUP & CLOUD SYNC ====================

    private fun setupBackupRestoreUi() {
        updateGoogleDriveUi()

        btnConnectGoogleDrive?.setOnClickListener {
            if (GoogleDriveSyncHelper.isConnected(this)) {
                val email = GoogleDriveSyncHelper.getSignedInEmail(this) ?: "esta cuenta"
                AlertDialog.Builder(this)
                    .setTitle("Google Drive")
                    .setMessage("¿Deseas desvincular la cuenta $email de la aplicación?")
                    .setPositiveButton("Desvincular") { _, _ ->
                        GoogleDriveSyncHelper.disconnect(this)
                        Toast.makeText(this, "Cuenta de Google Drive desvinculada", Toast.LENGTH_SHORT).show()
                        updateGoogleDriveUi()
                    }
                    .setNegativeButton("Cancelar", null)
                    .show()
            } else {
                showGoogleDriveConnectDialog()
            }
        }

        btnGenerateBackup?.setOnClickListener {
            performGenerateBackup()
        }

        btnRestoreBackup?.setOnClickListener {
            showRestoreOptionsDialog()
        }
    }

    private fun showGoogleDriveConnectDialog() {
        val options = arrayOf(
            "🔑 1. Configurar Client ID / Token (Recomendado)",
            "🌐 2. Iniciar Sesión Web (Requiere Client ID previo)",
            "📱 3. Conexión Nativa (Google Play Services)",
            "📋 4. Ver SHA-1 y Package Name (Para Google Cloud)"
        )

        AlertDialog.Builder(this)
            .setTitle("Vincular Google Drive")
            .setItems(options) { _, which ->
                when (which) {
                    0 -> showCustomCredentialsDialog()
                    1 -> {
                        if (GoogleDriveSyncHelper.hasValidClientId(this)) {
                            val intent = Intent(this, GoogleOAuthActivity::class.java)
                            googleWebAuthLauncher.launch(intent)
                        } else {
                            AlertDialog.Builder(this)
                                .setTitle("Configuración Requerida")
                                .setMessage("Para usar la conexión web necesitas ingresar tu Client ID de Google Cloud (tipo Web o Desktop).\n\n¿Deseas configurarlo ahora?")
                                .setPositiveButton("Configurar") { _, _ -> showCustomCredentialsDialog() }
                                .setNegativeButton("Cancelar", null)
                                .show()
                        }
                    }
                    2 -> {
                        val gso = GoogleDriveSyncHelper.getGoogleSignInOptions()
                        val client = GoogleSignIn.getClient(this, gso)
                        googleSignInLauncher.launch(client.signInIntent)
                    }
                    3 -> showSha1InfoDialog()
                }
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun showSha1InfoDialog() {
        val sha1 = GoogleDriveSyncHelper.getAppSha1Fingerprint(this)
        val pkg = packageName
        val msg = "Para registrar esta app en tu Google Cloud Console:\n\n" +
                "📦 Package Name:\n$pkg\n\n" +
                "🔑 SHA-1 Fingerprint:\n$sha1\n\n" +
                "🌐 Redirect URI (OAuth Web):\nhttp://localhost/oauth2callback"

        AlertDialog.Builder(this)
            .setTitle("Información de Firma del APK")
            .setMessage(msg)
            .setPositiveButton("Copiar SHA-1") { _, _ ->
                val clipboard = getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                val clip = android.content.ClipData.newPlainText("MYVU SHA-1", sha1)
                clipboard.setPrimaryClip(clip)
                Toast.makeText(this, "SHA-1 copiado al portapapeles", Toast.LENGTH_SHORT).show()
            }
            .setNeutralButton("Copiar Todo") { _, _ ->
                val clipboard = getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                val clip = android.content.ClipData.newPlainText("MYVU App Info", "Package: $pkg\nSHA-1: $sha1\nRedirect: http://localhost/oauth2callback")
                clipboard.setPrimaryClip(clip)
                Toast.makeText(this, "Información copiada al portapapeles", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Cerrar", null)
            .show()
    }

    private fun showCustomCredentialsDialog() {
        val view = layoutInflater.inflate(R.layout.dialog_gdrive_custom_token, null, false)
        val txtEmail = view.findViewById<TextInputEditText>(R.id.txtCustomEmail)
        val txtToken = view.findViewById<TextInputEditText>(R.id.txtCustomToken)
        val txtClientId = view.findViewById<TextInputEditText>(R.id.txtCustomClientId)
        val txtClientSecret = view.findViewById<TextInputEditText>(R.id.txtCustomClientSecret)

        txtClientId.setText(GoogleDriveSyncHelper.getClientId(this))
        txtClientSecret.setText(GoogleDriveSyncHelper.getClientSecret(this))
        txtEmail.setText(GoogleDriveSyncHelper.getSignedInEmail(this) ?: "")

        AlertDialog.Builder(this)
            .setTitle("Credenciales de Google Drive")
            .setView(view)
            .setPositiveButton("Guardar") { _, _ ->
                val email = txtEmail.text?.toString()?.trim() ?: "usuario@google.com"
                val token = txtToken.text?.toString()?.trim() ?: ""
                val cId = txtClientId.text?.toString()?.trim() ?: ""
                val cSec = txtClientSecret.text?.toString()?.trim() ?: ""

                if (cId.isNotBlank()) {
                    GoogleDriveSyncHelper.saveClientCredentials(this, cId, cSec)
                }

                if (token.isNotBlank()) {
                    GoogleDriveSyncHelper.saveCustomToken(this, token, email)
                    Toast.makeText(this, "Token de Google Drive guardado", Toast.LENGTH_SHORT).show()
                } else if (cId.isNotBlank()) {
                    Toast.makeText(this, "Client ID guardado. Ahora puedes pulsar 'Iniciar Sesión Web'.", Toast.LENGTH_LONG).show()
                }
                updateGoogleDriveUi()
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun updateGoogleDriveUi() {
        val isConnected = GoogleDriveSyncHelper.isConnected(this)
        val email = GoogleDriveSyncHelper.getSignedInEmail(this)

        if (isConnected && !email.isNullOrBlank()) {
            txtGoogleAccountName?.text = "Google Drive: $email"
            btnConnectGoogleDrive?.text = "Desconectar"

            lifecycleScope.launch {
                val info = GoogleDriveSyncHelper.checkCloudBackupInfo(this@SettingsActivity)
                if (info.exists) {
                    val sizeKb = info.sizeBytes / 1024
                    txtCloudBackupTime?.text = "En la nube (/myvu/backup/data.zip): $sizeKb KB"
                } else {
                    txtCloudBackupTime?.text = "Google Drive conectado. Sin respaldo en /myvu/backup/"
                }
            }
        } else {
            txtGoogleAccountName?.text = "Google Drive: No vinculado"
            txtCloudBackupTime?.text = "Última sincronización: Sin respaldo en la nube"
            btnConnectGoogleDrive?.text = "Vincular"
        }
    }

    private fun performGenerateBackup() {
        progressBackup?.visibility = View.VISIBLE
        txtBackupStatus?.visibility = View.VISIBLE
        txtBackupStatus?.text = "Iniciando respaldo de datos..."
        btnGenerateBackup?.isEnabled = false
        btnRestoreBackup?.isEnabled = false

        lifecycleScope.launch {
            try {
                val backupFile = BackupManager.createBackup(this@SettingsActivity) { status ->
                    runOnUiThread { txtBackupStatus?.text = status }
                }

                var cloudUploaded = false
                val isConnected = GoogleDriveSyncHelper.isConnected(this@SettingsActivity)
                if (isConnected) {
                    txtBackupStatus?.text = "Subiendo a Google Drive (/myvu/backup/data.zip)..."
                    cloudUploaded = GoogleDriveSyncHelper.uploadBackupToDrive(this@SettingsActivity, backupFile) { status ->
                        runOnUiThread { txtBackupStatus?.text = status }
                    }
                }

                progressBackup?.visibility = View.GONE
                btnGenerateBackup?.isEnabled = true
                btnRestoreBackup?.isEnabled = true

                val sizeKb = backupFile.length() / 1024
                val cloudMsg = if (cloudUploaded) "\n☁️ Subido a Google Drive: /myvu/backup/data.zip" else if (!isConnected) "\n💡 Google Drive no vinculado (solo local)" else "\n⚠️ No se pudo sincronizar en la nube"

                AlertDialog.Builder(this@SettingsActivity)
                    .setTitle("Copia de Seguridad Generada")
                    .setMessage("¡Respaldo creado con éxito!\n\n📁 Archivo: ${backupFile.name} ($sizeKb KB)\n💾 Guardado en: /Download/MYVU/${backupFile.name}\n🔒 Las claves de IA y los tokens no se incluyen en el respaldo.$cloudMsg")
                    .setPositiveButton("Aceptar", null)
                    .show()

                updateGoogleDriveUi()
            } catch (e: Exception) {
                LogBus.error("SettingsActivity -> Generate backup error", e)
                progressBackup?.visibility = View.GONE
                btnGenerateBackup?.isEnabled = true
                btnRestoreBackup?.isEnabled = true
                txtBackupStatus?.text = "Error. ${e.userMessage("SettingsActivity")}"
                Toast.makeText(this@SettingsActivity, "Error al generar respaldo. ${e.userMessage("SettingsActivity")}", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun showRestoreOptionsDialog() {
        val isConnected = GoogleDriveSyncHelper.isConnected(this)
        val options = if (isConnected) {
            arrayOf("☁️ Restaurar desde Google Drive (/myvu/backup/data.zip)", "📁 Seleccionar archivo .zip local")
        } else {
            arrayOf("📁 Seleccionar archivo .zip local", "☁️ Vincular Google Drive para restaurar")
        }

        AlertDialog.Builder(this)
            .setTitle("Restaurar Copia de Seguridad")
            .setItems(options) { _, which ->
                if (isConnected) {
                    if (which == 0) confirmAndRestoreFromDrive()
                    else restoreFilePickerLauncher.launch(arrayOf("application/zip", "application/x-zip-compressed", "*/*"))
                } else {
                    if (which == 0) restoreFilePickerLauncher.launch(arrayOf("application/zip", "application/x-zip-compressed", "*/*"))
                    else {
                        showGoogleDriveConnectDialog()
                    }
                }
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun confirmAndRestoreFromDrive() {
        AlertDialog.Builder(this)
            .setTitle("Confirmar Restauración")
            .setMessage("Se descargarán y restaurarán las notas, recordatorios, tareas, grabaciones y configuraciones desde Google Drive (/myvu/backup/data.zip).\n\n¿Deseas sobreescribir los datos actuales?")
            .setPositiveButton("Restaurar") { _, _ ->
                performRestoreFromDrive()
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun performRestoreFromDrive() {
        progressBackup?.visibility = View.VISIBLE
        txtBackupStatus?.visibility = View.VISIBLE
        txtBackupStatus?.text = "Descargando respaldo desde Google Drive..."
        btnGenerateBackup?.isEnabled = false
        btnRestoreBackup?.isEnabled = false

        lifecycleScope.launch {
            try {
                val downloadedZip = GoogleDriveSyncHelper.downloadBackupFromDrive(this@SettingsActivity) { status ->
                    runOnUiThread { txtBackupStatus?.text = status }
                }

                if (downloadedZip == null || !downloadedZip.exists()) {
                    progressBackup?.visibility = View.GONE
                    btnGenerateBackup?.isEnabled = true
                    btnRestoreBackup?.isEnabled = true
                    txtBackupStatus?.text = "No se pudo descargar el archivo desde Google Drive."
                    Toast.makeText(this@SettingsActivity, "Error al descargar respaldo de Drive", Toast.LENGTH_LONG).show()
                    return@launch
                }

                txtBackupStatus?.text = "Procesando y restaurando datos..."
                val result = withContext(Dispatchers.IO) {
                    downloadedZip.inputStream().use { stream ->
                        BackupManager.restoreBackup(this@SettingsActivity, stream) { status ->
                            runOnUiThread { txtBackupStatus?.text = status }
                        }
                    }
                }
                downloadedZip.delete()

                progressBackup?.visibility = View.GONE
                btnGenerateBackup?.isEnabled = true
                btnRestoreBackup?.isEnabled = true

                if (result.success) {
                    showRestoreSuccessDialog(result)
                } else {
                    txtBackupStatus?.text = result.message
                    Toast.makeText(this@SettingsActivity, result.message, Toast.LENGTH_LONG).show()
                }
            } catch (e: Exception) {
                LogBus.error("SettingsActivity -> Restore from drive error", e)
                progressBackup?.visibility = View.GONE
                btnGenerateBackup?.isEnabled = true
                btnRestoreBackup?.isEnabled = true
                txtBackupStatus?.text = "Error. ${e.userMessage("SettingsActivity")}"
                Toast.makeText(this@SettingsActivity, "Error al restaurar. ${e.userMessage("SettingsActivity")}", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun performRestoreFromUri(uri: Uri) {
        AlertDialog.Builder(this)
            .setTitle("Confirmar Restauración")
            .setMessage("Se restaurarán todos los datos contenidos en el archivo ZIP seleccionado.\n\n¿Deseas sobreescribir los datos actuales?")
            .setPositiveButton("Restaurar") { _, _ ->
                progressBackup?.visibility = View.VISIBLE
                txtBackupStatus?.visibility = View.VISIBLE
                txtBackupStatus?.text = "Restaurando archivo local..."
                btnGenerateBackup?.isEnabled = false
                btnRestoreBackup?.isEnabled = false

                lifecycleScope.launch {
                    try {
                        val result = withContext(Dispatchers.IO) {
                            contentResolver.openInputStream(uri)?.use { stream ->
                                BackupManager.restoreBackup(this@SettingsActivity, stream) { status ->
                                    runOnUiThread { txtBackupStatus?.text = status }
                                }
                            } ?: BackupManager.RestoreResult(false, "No se pudo abrir el archivo seleccionado.")
                        }

                        progressBackup?.visibility = View.GONE
                        btnGenerateBackup?.isEnabled = true
                        btnRestoreBackup?.isEnabled = true

                        if (result.success) {
                            showRestoreSuccessDialog(result)
                        } else {
                            txtBackupStatus?.text = result.message
                            Toast.makeText(this@SettingsActivity, result.message, Toast.LENGTH_LONG).show()
                        }
                    } catch (e: Exception) {
                        LogBus.error("SettingsActivity -> Restore from URI error", e)
                        progressBackup?.visibility = View.GONE
                        btnGenerateBackup?.isEnabled = true
                        btnRestoreBackup?.isEnabled = true
                        txtBackupStatus?.text = "Error. ${e.userMessage("SettingsActivity")}"
                        Toast.makeText(this@SettingsActivity, "Error. ${e.userMessage("SettingsActivity")}", Toast.LENGTH_LONG).show()
                    }
                }
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun showRestoreSuccessDialog(result: BackupManager.RestoreResult) {
        AlertDialog.Builder(this)
            .setTitle("¡Restauración Exitosa!")
            .setMessage("Se han restaurado correctamente:\n\n" +
                    "📝 Notas: ${result.notesRestored}\n" +
                    "⏰ Recordatorios: ${result.remindersRestored}\n" +
                    "🎙️ Grabaciones de voz: ${result.recordingsRestored}\n" +
                    "📋 Tareas: ${result.todosRestored}\n" +
                    "🎵 Archivos multimedia: ${result.mediaFilesRestored}\n\n" +
                    "Las configuraciones fueron restauradas. Las claves de IA y la cuenta de Google Drive no se incluyen en el respaldo: vuelve a ingresarlas si es necesario.\n\n" +
                    "La app debe reiniciarse para cargar los datos restaurados.")
            .setCancelable(false)
            .setPositiveButton("Reiniciar ahora") { _, _ -> restartApp() }
            .show()
    }

    /** Relaunches the app in a fresh process so every singleton reloads the restored data. */
    private fun restartApp() {
        val launch = packageManager.getLaunchIntentForPackage(packageName)
            ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        if (launch != null) startActivity(launch)
        finishAffinity()
        Runtime.getRuntime().exit(0)
    }

    companion object {
        private fun aiButtonFor(provider: AiProvider): Int {
            return when (provider) {
                AiProvider.OPENAI -> R.id.btnProviderOpenai
                AiProvider.GROQ -> R.id.btnProviderGroq
                AiProvider.NVIDIA -> R.id.btnProviderNvidia
                AiProvider.LOCAL -> R.id.btnProviderLocal
                else -> R.id.btnProviderClaude
            }
        }

        private fun aiProviderFor(buttonId: Int): AiProvider {
            return when (buttonId) {
                R.id.btnProviderOpenai -> AiProvider.OPENAI
                R.id.btnProviderGroq -> AiProvider.GROQ
                R.id.btnProviderNvidia -> AiProvider.NVIDIA
                R.id.btnProviderLocal -> AiProvider.LOCAL
                else -> AiProvider.CLAUDE
            }
        }

        private fun persist(field: TextView, saver: (String) -> Unit) {
            field.addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(text: Editable?) {
                    saver(text?.toString() ?: "")
                }
            })
        }
    }

    private fun setupUserProfileControls() {
        val edtUserName: android.widget.EditText? = findViewById(R.id.edtUserName)
        val edtUserInterests: android.widget.EditText? = findViewById(R.id.edtUserInterests)
        val edtUserCustomInstructions: android.widget.EditText? = findViewById(R.id.edtUserCustomInstructions)
        val btnSaveUserProfile: MaterialButton? = findViewById(R.id.btnSaveUserProfile)

        lifecycleScope.launch {
            val analyzer = com.myvu.client.data.UserProfileAnalyzer.getInstance(this@SettingsActivity)
            val profile = analyzer.getOrCreateProfile()
            edtUserName?.setText(profile.name)
            edtUserInterests?.setText(profile.interestTags)
            try {
                val json = org.json.JSONObject(profile.preferencesJson)
                edtUserCustomInstructions?.setText(json.optString("customInstructions"))
            } catch (_: Exception) {}
        }

        btnSaveUserProfile?.setOnClickListener {
            val name = edtUserName?.text?.toString()?.trim() ?: ""
            val interests = edtUserInterests?.text?.toString()?.trim() ?: ""
            val custom = edtUserCustomInstructions?.text?.toString()?.trim() ?: ""

            lifecycleScope.launch {
                com.myvu.client.data.UserProfileAnalyzer.getInstance(this@SettingsActivity).saveProfile(name, interests, custom)
                Toast.makeText(this@SettingsActivity, "Perfil de usuario actualizado correctamente", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun setupLockScreenSettings() {
        val btnId = resources.getIdentifier("btnLockScreenPermissions", "id", packageName)
        val txtId = resources.getIdentifier("txtLockScreenStatus", "id", packageName)
        val btnLockScreenPermissions: MaterialButton? = if (btnId != 0) findViewById(btnId) else null
        val txtLockScreenStatus: TextView? = if (txtId != 0) findViewById(txtId) else null

        fun updateStatus() {
            val hasOverlay = com.myvu.client.core.LockScreenHelper.canDrawOverlays(this)
            val isBatteryIgnored = com.myvu.client.core.ServiceKeepAliveHelper.isBatteryOptimizationIgnored(this)

            val statusText = StringBuilder()
            statusText.append("• Mostrar sobre otras apps: ").append(if (hasOverlay) "Concedido ✅" else "Pendiente ❌").append("\n")
            statusText.append("• Exención batería: ").append(if (isBatteryIgnored) "Activa ✅" else "Pendiente ❌")

            txtLockScreenStatus?.text = statusText.toString()
        }

        updateStatus()

        btnLockScreenPermissions?.setOnClickListener {
            if (!com.myvu.client.core.LockScreenHelper.canDrawOverlays(this)) {
                com.myvu.client.core.LockScreenHelper.requestOverlayPermission(this)
            } else if (!com.myvu.client.core.ServiceKeepAliveHelper.isBatteryOptimizationIgnored(this)) {
                com.myvu.client.core.ServiceKeepAliveHelper.requestIgnoreBatteryOptimization(this)
            } else {
                Toast.makeText(this, "Todos los permisos para pantalla bloqueada están concedidos ✅", Toast.LENGTH_SHORT).show()
            }
            updateStatus()
        }
    }
}
