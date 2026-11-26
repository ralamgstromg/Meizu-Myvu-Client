# Plan de Implementación — Auriculares Bluetooth, Accesibilidad Auto-Send y Crash FGS `disconnect`

**Fecha:** 2026-11-25  
**Diagnóstico basado en:** `/home/rcastro/Descargas/myvu_activity_log.txt` y análisis en `codegraph` / `codebase-memory`.

## 1. Hallazgos y Causas Raíz
1. **Crash `ForegroundServiceDidNotStartInTimeException` x3 (`DevicesViewModel.kt:111`)**:
   - `DevicesViewModel.disconnect()` invocaba `ContextCompat.startForegroundService(..., ACTION_STOP)`, mientras `MyvuService.onStartCommand(ACTION_STOP)` llamaba `stopSelf()` sin llamar previamente `startForeground()`.
2. **Auriculares Bluetooth ignoran configuraciones (1/2/3 toques y notificaciones/audio)**:
   - `HeadphoneGestureManager` no procesaba `KEYCODE_MEDIA_PLAY` ni `KEYCODE_MEDIA_PAUSE`, y hardcodeaba `KEYCODE_MEDIA_NEXT` / `KEYCODE_MEDIA_PREVIOUS` a `"MEDIA_NEXT"` / `"MEDIA_PREV"` en lugar de leer `tap2Action` / `tap3Action` (cuando la mayoría de TWS envían doble toque = `NEXT` y triple toque = `PREVIOUS`).
   - `MyvuService.setupMediaSession()` solo implementaba `onMediaButtonEvent()` (sin `onPlay`, `onPause`, `onSkipToNext`, `onSkipToPrevious`, `onFastForward`, `onRewind`, `onStop`) ni reclamaba prioridad `MediaSession` cuando no había música reproduciéndose, dejando la sesión inactiva (`MediaSession initialized (idle until device connected)`).
   - `BluetoothDeviceManager.syncPairedDevices()` no consultaba proxies `BluetoothProfile.A2DP` / `HEADSET` ni escuchaba `ACTION_CONNECTION_STATE_CHANGED`, podía sobreescribir `isConnected = false` si `AudioDeviceInfo` no coincidía por alias/MAC, no migraba `"HEADPHONES-DEFAULT"` al aparecer MAC real y creaba audífonos nuevos con `DeviceNotificationMode.BOTH` + `autoReadNotifications = false`.
   - `MediaPlaybackHelper.sendMediaKeyEvent()` podía re-entrar en bucle al `MediaSession` de `MyvuService` si no se excluía el propio paquete o suspendía momentáneamente la sesión.
   - `HeadphoneSettingsScreen.kt` mostraba `"Escucha activa — El asistente escucha sin tocar nada"` como si aplicara a auriculares BT sin DSP hardware.
3. **Excepciones / Mal funcionamiento en `AutoSendAccessibilityService` (`MYVU Auto-Send Assistant`)**:
   - `dispatchGesture()` solo verificaba `rect.width() > 0 && rect.height() > 0`, lanzando `IllegalArgumentException` cuando un nodo off-screen tenía `centerX < 0` o `centerY < 0`.
   - `onAccessibilityEvent()` no tenía `try/catch` global ni límite/debounce para ráfagas `TYPE_WINDOW_CONTENT_CHANGED`, y no cancelaba lambdas pendientes ni limpiaba `activeInstance`/`unlockReceiver` en `onUnbind()`.

## 2. Pasos de Ejecución
1. Blindar `BluetoothDeviceManager.kt` (proxies `A2DP`/`HEADSET`, `ACTION_CONNECTION_STATE_CHANGED`, alias, migración `HEADPHONES-DEFAULT`, defaults `AUDIO_ONLY`).
2. Actualizar `HeadphoneGestureManager.kt` y `MediaPlaybackHelper.kt` (`PLAY`/`PAUSE`, `NEXT` -> `tap2`, `PREV` -> `tap3`, inmediato si `tap2 == NONE && tap3 == NONE`, exclusión anti-reentrada en `MediaPlaybackHelper`).
3. Actualizar `MyvuService.kt`, crear `MediaButtonReceiver.kt` y registrarlo en `AndroidManifest.xml` (callbacks completos, prioridad idle segura, `ACTION_STOP` FGS-safe).
4. Corregir `DevicesViewModel.kt`, `HeadphoneSettingsViewModel.kt` y `HeadphoneSettingsScreen.kt`.
5. Blindar `AutoSendAccessibilityService.kt` y `accessibility_service_config.xml`.
6. Añadir y ejecutar tests Robolectric + `lintDebug assembleDebug` + `trivy` + documentación + `codegraph sync`.
