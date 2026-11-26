package com.myvu.client.ui

import android.app.Application
import com.myvu.client.ai.AiResponseMode
import com.myvu.client.core.GlassesConfig
import com.myvu.client.core.Prefs
import com.myvu.client.data.BluetoothDeviceEntity
import com.myvu.client.data.BluetoothDeviceType
import com.myvu.client.data.CommonDeviceActions
import com.myvu.client.data.DeviceNotificationMode
import com.myvu.client.database.AppDatabase
import com.myvu.client.service.BluetoothDeviceManager
import com.myvu.client.ui.device.GlassesSettingsViewModel
import com.myvu.client.ui.device.HeadphoneSettingsViewModel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/** Lógica de ajustes de gafas y audífonos, probada sin UI a través de los ViewModels. */
@Suppress("DEPRECATION")
@RunWith(RobolectricTestRunner::class)
class SettingsGestureConfigTest {

    private val testMac = "11:22:33:44:55:66"
    private val app: Application get() = RuntimeEnvironment.getApplication()
    private val dao get() = AppDatabase.getInstance(app).bluetoothDeviceDao()

    @Before
    fun setUp() {
        android.preference.PreferenceManager.getDefaultSharedPreferences(app).edit().clear().apply()
        runBlocking {
            dao.getAllDevices().forEach { dao.deleteDevice(it.macAddress) }
            dao.insertOrUpdate(
                BluetoothDeviceEntity(
                    macAddress = testMac,
                    name = "MYVU Test Glasses",
                    deviceType = BluetoothDeviceType.SMART_GLASSES.name,
                    tap1Action = "NONE",
                    tap2Action = "LAUNCH_GEMINI",
                    tap3Action = "LAUNCH_PHONE_ASSISTANT",
                    swipeForwardAction = "MEDIA_NEXT",
                    swipeBackwardAction = "MEDIA_PREV",
                    longPressAction = "VOICE_AGENT_AURA"
                )
            )
            BluetoothDeviceManager.getInstance(app).refreshActiveDevice()
        }
    }

    @After
    fun tearDown() {
        android.preference.PreferenceManager.getDefaultSharedPreferences(app).edit().clear().apply()
    }

    @Test
    fun glassesLoadReflectsStoredDeviceAndSavePersistsEverything() = runBlocking {
        val vm = GlassesSettingsViewModel(app)
        vm.load(testMac, null)
        val loaded = vm.state.value
        assertTrue(loaded.loaded)
        assertEquals("MYVU Test Glasses", loaded.name)
        assertEquals("NONE", loaded.tap)
        assertEquals("VOICE_AGENT_AURA", loaded.longPress)

        vm.setBrightness(4); vm.setVolume(10); vm.setStandby(2); vm.setScreenOff(15); vm.setNotifDuration(7)
        vm.edit { it.copy(responseMode = AiResponseMode.VOICE_ONLY, continuousDialogue = true, voiceWakeup = false, forceGeminiSco = true) }
        assertTrue(vm.save())

        assertEquals(4, GlassesConfig.getBrightness(app))
        assertEquals(10, GlassesConfig.getVolume(app))
        assertEquals(2, GlassesConfig.getStandbyPosition(app))
        assertEquals(15, GlassesConfig.getScreenOffTime(app))
        assertEquals(7, GlassesConfig.getNotificationDuration(app))
        assertEquals(AiResponseMode.VOICE_ONLY.id, Prefs.aiResponseMode(app))
        assertTrue(Prefs.continuousDialogueEnabled(app))
        assertFalse(Prefs.voiceWakeupEnabled(app))
        assertTrue(Prefs.isGeminiForceScoEnabled(app))
        assertEquals(80, dao.getDevice(testMac)?.hudBrightness)
    }

    @Test
    fun glassesWithoutExtraFallsBackToConfiguredMac() = runBlocking {
        Prefs.setTargetMac(app, testMac)
        val vm = GlassesSettingsViewModel(app)
        vm.load(null, null)
        vm.setBrightness(5)
        assertTrue(vm.save())
        assertEquals(5, GlassesConfig.getBrightness(app))
        assertEquals(100, dao.getDevice(testMac)?.hudBrightness)
    }

    @Test
    fun glassesFullReopenReflectsSavedParametersIncludingAllActions() = runBlocking {
        val first = GlassesSettingsViewModel(app)
        first.load(testMac, null)
        first.setBrightness(2); first.setVolume(8); first.setStandby(1); first.setScreenOff(20); first.setNotifDuration(12)
        first.edit {
            it.copy(
                responseMode = AiResponseMode.VISUAL_ONLY, continuousDialogue = true, voiceWakeup = true, forceGeminiSco = false,
                tap = "HUD_DASHBOARD", doubleTap = "TOGGLE_MIRROR", tripleTap = "CREATE_AI_NOTE",
                swipeForward = "DAILY_BRIEFING", swipeBackward = "READ_UNREAD_NOTIFICATIONS",
                longPress = "LAUNCH_LOCAL_AI", notificationMode = DeviceNotificationMode.VISUAL_ONLY
            )
        }
        assertTrue(first.save())

        val second = GlassesSettingsViewModel(app)
        second.load(testMac, null)
        val s = second.state.value
        assertEquals(2, s.brightness); assertEquals(8, s.volume); assertEquals(1, s.standby)
        assertEquals(20, s.screenOff); assertEquals(12, s.notifDuration)
        assertEquals(AiResponseMode.VISUAL_ONLY, s.responseMode)
        assertTrue(s.continuousDialogue); assertTrue(s.voiceWakeup); assertFalse(s.forceGeminiSco)
        assertEquals("HUD_DASHBOARD", s.tap)
        assertEquals("TOGGLE_MIRROR", s.doubleTap)
        assertEquals("CREATE_AI_NOTE", s.tripleTap)
        assertEquals("DAILY_BRIEFING", s.swipeForward)
        assertEquals("READ_UNREAD_NOTIFICATIONS", s.swipeBackward)
        assertEquals("LAUNCH_LOCAL_AI", s.longPress)
        assertEquals(DeviceNotificationMode.VISUAL_ONLY, s.notificationMode)
    }

    @Test
    fun glassesSaveDoesNotPersistPlaceholderMacToPrefsAndReusesRealGlassesRow() = runBlocking {
        dao.deleteDevice(testMac)
        val placeholderVm = GlassesSettingsViewModel(app)
        placeholderVm.load(null, null)
        placeholderVm.edit { it.copy(doubleTap = "DAILY_BRIEFING", tripleTap = "CREATE_AI_NOTE") }
        assertTrue(placeholderVm.save())

        assertEquals("", Prefs.targetMac(app))
        assertNotNull(dao.getDevice(BluetoothDeviceManager.PLACEHOLDER_GLASSES_MAC))

        // Real glasses connect -> placeholder configuration migrates and placeholder row is deleted
        BluetoothDeviceManager.getInstance(app).setGlassesConnected(testMac, true)
        kotlinx.coroutines.delay(150L)

        val migrated = dao.getDevice(testMac)
        assertNotNull(migrated)
        assertEquals("DAILY_BRIEFING", migrated?.tap2Action)
        assertEquals("CREATE_AI_NOTE", migrated?.tap3Action)
        assertNull(dao.getDevice(BluetoothDeviceManager.PLACEHOLDER_GLASSES_MAC))
    }

    @Test
    fun glassesSaveBeforeLoadDoesNothing() = runBlocking {
        val vm = GlassesSettingsViewModel(app)
        assertFalse(vm.save())
        assertEquals("NONE", dao.getDevice(testMac)?.tap1Action)
    }

    @Test
    fun glassesActiveListeningPersistsPerDevice() = runBlocking {
        val otherMac = "AA:BB:CC:11:22:33"
        dao.insertOrUpdate(
            BluetoothDeviceEntity(macAddress = otherMac, name = "Otras", deviceType = BluetoothDeviceType.SMART_GLASSES.name)
        )
        val vm = GlassesSettingsViewModel(app)
        vm.load(testMac, null)
        assertFalse(vm.state.value.continuousDialogue)
        vm.edit { it.copy(continuousDialogue = true) }
        vm.save()
        assertTrue(dao.getDevice(testMac)!!.activeListeningEnabled)
        assertFalse(dao.getDevice(otherMac)!!.activeListeningEnabled)
    }

    @Test
    fun appActionIdsSurviveLoadAndSave() = runBlocking {
        dao.insertOrUpdate(dao.getDevice(testMac)!!.copy(tap1Action = "app:com.spotify.music"))
        val vm = GlassesSettingsViewModel(app)
        vm.load(testMac, null)
        assertEquals("app:com.spotify.music", vm.state.value.tap)
        vm.save()
        assertEquals("app:com.spotify.music", dao.getDevice(testMac)?.tap1Action)
    }

    @Test
    fun normalizeKeepsKnownActionsAndFallsBackToNone() {
        assertEquals("MEDIA_NEXT", CommonDeviceActions.normalize("media_next"))
        assertEquals("TOGGLE_MIRROR", CommonDeviceActions.normalize("toggle_mirror"))
        assertEquals("LAUNCH_LOCAL_AI", CommonDeviceActions.normalize("ai_assistant"))
        assertEquals("NONE", CommonDeviceActions.normalize("???"))
        assertEquals("NONE", CommonDeviceActions.normalize(""))
    }

    @Test
    fun headphonesReopenReflectsSavedParameters() = runBlocking {
        val mac = "AA:BB:CC:DD:EE:FF"
        val first = HeadphoneSettingsViewModel(app)
        first.load(mac)
        first.edit {
            it.copy(tap1 = "LAUNCH_GEMINI", tap2 = "LAUNCH_PHONE_ASSISTANT", tap3 = "MEDIA_PREV", longPress = "DAILY_BRIEFING", tts = true)
        }
        first.setNotificationMode(DeviceNotificationMode.AUDIO_ONLY)
        assertTrue(first.save())

        val second = HeadphoneSettingsViewModel(app)
        second.load(mac)
        val s = second.state.value
        assertEquals("LAUNCH_GEMINI", s.tap1)
        assertEquals("LAUNCH_PHONE_ASSISTANT", s.tap2)
        assertEquals("MEDIA_PREV", s.tap3)
        assertEquals("DAILY_BRIEFING", s.longPress)
        assertTrue(s.tts)
        assertEquals(DeviceNotificationMode.AUDIO_ONLY, s.notificationMode)
    }

    @Test
    fun headphonesLoadPrefersConnectedGenericOverDisconnectedHeadphonesAndPreservesType() = runBlocking {
        val disconnectedHeadphones = "AA:00:00:00:00:01"
        val connectedGeneric = "BB:00:00:00:00:02"
        dao.insertOrUpdate(
            BluetoothDeviceEntity(
                macAddress = disconnectedHeadphones,
                name = "Old Buds",
                deviceType = BluetoothDeviceType.HEADPHONES.name,
                isConnected = false
            )
        )
        dao.insertOrUpdate(
            BluetoothDeviceEntity(
                macAddress = connectedGeneric,
                name = "Smart Ring",
                deviceType = BluetoothDeviceType.GENERIC.name,
                isConnected = true,
                tap2Action = "ZEN_MODE"
            )
        )

        val vm = HeadphoneSettingsViewModel(app)
        vm.load(null)
        assertEquals(connectedGeneric, vm.state.value.mac)
        assertEquals("ZEN_MODE", vm.state.value.tap2)

        vm.edit { it.copy(tap3 = "TOGGLE_MIRROR") }
        assertTrue(vm.save())
        val saved = dao.getDevice(connectedGeneric)
        assertEquals(BluetoothDeviceType.GENERIC.name, saved?.deviceType)
        assertEquals("TOGGLE_MIRROR", saved?.tap3Action)
    }

    @Test
    fun headphonesLoadIgnoresDefaultPlaceholderWhenRealDeviceExists() = runBlocking {
        dao.insertOrUpdate(
            BluetoothDeviceEntity(
                macAddress = BluetoothDeviceManager.DEFAULT_HEADPHONES_MAC,
                name = "Auriculares Bluetooth",
                deviceType = BluetoothDeviceType.HEADPHONES.name,
                isPrimary = true,
                tap2Action = "NONE"
            )
        )
        val realMac = "CC:11:22:33:44:55"
        dao.insertOrUpdate(
            BluetoothDeviceEntity(
                macAddress = realMac,
                name = "Soundcore Liberty",
                deviceType = BluetoothDeviceType.HEADPHONES.name,
                tap2Action = "DAILY_BRIEFING"
            )
        )

        val vm = HeadphoneSettingsViewModel(app)
        vm.load(null)
        assertEquals(realMac, vm.state.value.mac)
        assertEquals("DAILY_BRIEFING", vm.state.value.tap2)
    }

    @Test
    fun headphonesNeverOverwriteGlasses() = runBlocking {
        val vm = HeadphoneSettingsViewModel(app)
        vm.load(null)
        vm.save()
        val glasses = dao.getDevice(testMac)
        assertNotNull(glasses)
        assertEquals(BluetoothDeviceType.SMART_GLASSES.name, glasses?.deviceType)
    }

    @Test
    fun headphonesActiveListeningIsIndependentFromGlasses() = runBlocking {
        val headphoneMac = "DD:EE:FF:44:55:66"
        dao.insertOrUpdate(
            BluetoothDeviceEntity(macAddress = headphoneMac, name = "Sony WH-1000XM5", deviceType = BluetoothDeviceType.HEADPHONES.name)
        )
        val vm = HeadphoneSettingsViewModel(app)
        vm.load(headphoneMac)
        assertFalse(vm.state.value.activeListening)
        vm.edit { it.copy(activeListening = true) }
        vm.save()
        assertTrue(dao.getDevice(headphoneMac)!!.activeListeningEnabled)
        assertFalse(dao.getDevice(testMac)!!.activeListeningEnabled)
    }

    @Test
    fun headphonesBothNotificationsAndAutoReadStayInSync() = runBlocking {
        val mac = "55:44:33:22:11:00"
        val vm = HeadphoneSettingsViewModel(app)
        vm.load(mac)
        vm.setNotificationMode(DeviceNotificationMode.BOTH)
        assertTrue(vm.state.value.autoRead)
        vm.setAutoRead(false)
        assertEquals(DeviceNotificationMode.NONE, vm.state.value.notificationMode)
        vm.setNotificationMode(DeviceNotificationMode.BOTH)
        vm.save()
        val dev = dao.getDevice(mac)!!
        assertEquals(DeviceNotificationMode.BOTH.name, dev.notificationMode)
        assertTrue(dev.isVisualNotificationEnabled())
        assertTrue(dev.isAudioNotificationEnabled())
    }

    @Test
    fun updateDeviceGesturesCreatesNewIfAbsent() = runBlocking {
        val newMac = "99:88:77:66:55:44"
        BluetoothDeviceManager.getInstance(app).updateDeviceGestures(
            mac = newMac, tap1 = "MEDIA_PLAY_PAUSE", tap2 = "LAUNCH_GEMINI", tap3 = "NONE", longPress = "CREATE_AI_NOTE",
            tts = true, readNotifs = true, notificationMode = DeviceNotificationMode.AUDIO_ONLY.name
        )
        val created = dao.getDevice(newMac)
        assertNotNull(created)
        assertEquals("MEDIA_PLAY_PAUSE", created?.tap1Action)
        assertEquals(DeviceNotificationMode.AUDIO_ONLY.name, created?.notificationMode)
    }

    @Test
    fun activeListeningDisabledByDefaultOnAllDevices() = runBlocking {
        val defaultEntity = BluetoothDeviceEntity(macAddress = "DEFAULT-01", name = "Test Device")
        assertFalse(defaultEntity.activeListeningEnabled)
        dao.insertOrUpdate(defaultEntity.copy(isConnected = true))
        assertFalse(BluetoothDeviceManager.getInstance(app).isActiveListeningEnabled())
    }
}
