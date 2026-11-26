# Plan de Implementación: Corrección de Gestos, Doble/Triple Toque y Configuración Real por Dispositivo

## 1. Causas Raíz Detectadas
1. **Catálogo roto entre UI (`CommonDeviceActions`) y Ejecución (`GestureAction` / `HeadphoneGestureManager`)**:
   - `CommonDeviceActions.ALL_ACTIONS` ofrecía `CREATE_AI_NOTE`, `DAILY_BRIEFING` y `READ_UNREAD_NOTIFICATIONS`, pero `GestureAction` no los incluía (`fromId` resolvía a `NONE`).
   - `GestureAction` tenía `TOGGLE_MIRROR` y `LAUNCH_LOCAL_AI` (`"ai_assistant"`), ausentes en `CommonDeviceActions.ALL_ACTIONS`, provocando normalización a `"NONE"` al cargar/guardar en `GlassesSettingsViewModel`.
   - `HeadphoneGestureManager.executeAction` omitía `WEATHER_SYNC`, `TOGGLE_MIRROR`, `OPEN_TELEPROMPTER`, `ZEN_MODE`, `LAUNCH_LOCAL_AI`, usaba comparaciones frágiles por `actionName` exacto y abría Activities sin `LockScreenHelper.wakeUpScreen` + `SendTrampolineActivity.launchWithKeyguardDismiss`.
2. **Decodificación y Colisión Multi-Toque (`GlassGesture`, `InboundRouter`, `TouchGestureManager`)**:
   - `GlassGesture.fromCode(3, "touch_gesture")` devolvía `ACTION_BUTTON` en lugar de `TRIPLE_TAP`.
   - `"tap"` / `"click"` se evaluaban antes que `"long"` / `"press"`, clasificando `"long_tap"` / `"long_click"` como `TAP`.
   - `TouchGestureManager.handleGesture` ejecutaba `TAP` en Tap 1 y `DOUBLE_TAP` inmediato en Tap 2 aunque `TRIPLE_TAP` estuviera configurado, aplastando el Tap 3 o disparando ambas acciones; además, con `DOUBLE_TAP == NONE && TRIPLE_TAP != NONE`, Tap 2 caía a `TAP`.
   - `InboundRouter.dispatchGestureBatch` acotaba síntesis a `180L..500L`.
3. **Split-Brain de Configuración (`Prefs` vs Room DB) y Dispositivos Ignorados (`GENERIC`, `isPrimary`)**:
   - `TouchGestureManager` y `GlassesEventHandler` leían solo `Prefs` en lugar de consultar `BluetoothDeviceManager.getActiveGlasses()`.
   - `GlassesSettingsViewModel.save()` forzaba `setMusicTpControl(true)` ignorando `Prefs.musicTouchPanelEnabled(ctx)` y exponía riesgos de fila huérfana con `"MYVU-GLASSES-01"`.
   - `DeviceRules.configureTarget(GENERIC)` retornaba `ConfigureTarget.NONE`, impidiendo configurar periféricos/relojes/controles BT clasificados como `GENERIC`.
   - `BluetoothDeviceDao`, `BluetoothDeviceManager`, `HeadphoneGestureManager`, `HeadphoneSettingsViewModel` y `MyvuService.onMediaButtonEvent` no respetaban prioridad `isPrimary` ni dispositivos `GENERIC` conectados.
   - `MirrorNotificationListener` podía descartar notificaciones visuales si las gafas acababan de conectar antes de reflejarse en `getConnectedDevices()` mientras había auriculares `AUDIO_ONLY`.

## 2. Plan Aplicado
- **Catálogo 1:1**: Alinear `GestureAction` y `CommonDeviceActions.ALL_ACTIONS` (17 acciones + `LAUNCH_APP`) y unificar despacho en `TouchGestureManager`, `GlassesEventHandler` y `HeadphoneGestureManager`.
- **Decodificación & Estado Diferido Multi-Toque**: Corregir `GlassGesture.fromCode`, ampliar síntesis en lote en `InboundRouter` (`30L..1100L`/`1350L`) e introducir `TouchGestureManager.TapScheduler` (`350ms` solo cuando `hasDouble || hasTriple`) para que `DOUBLE_TAP` no colisione con `TRIPLE_TAP` y `TAP` ejecute inmediato cuando no hay multi-toque configurado.
- **Fuente Única por Dispositivo**: Priorizar `isPrimary DESC, lastConnectedTime DESC` en `BluetoothDeviceDao` y cachés de `BluetoothDeviceManager` (`getActiveGlasses()`, `getActiveNonGlassesDevice()`), migrar/limpiar `"MYVU-GLASSES-01"`, abrir configuración `HEADPHONES` a `GENERIC` en `DeviceRules`, respetar `isPrimary` en `MyvuService.onMediaButtonEvent`, `HeadphoneSettingsViewModel`, `DevicesViewModel`, `GlassPanelViewModel` y `MirrorNotificationListener`.
- **Pruebas y Verificación**: Actualizar `TouchGestureManagerTest`, `InboundGestureTest`, `GlassesEventHandlerPolicyTest`, `SettingsGestureConfigTest`, `DeviceRulesTest` y añadir `HeadphoneGestureManagerTest`. Validar con `testDebugUnitTest`, `lintDebug`, `assembleDebug` y `trivy`.
