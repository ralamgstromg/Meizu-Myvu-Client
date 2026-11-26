# Especificación de Arquitectura Técnica — Meizu Myvu Client

Este documento describe la arquitectura interna, diseño de capas, flujo de datos, codecs binarios y ciclo de vida de los servicios del cliente Android para las gafas inteligentes **Meizu Myvu AR**.

---

## 0. Navegación Principal (`ui/home`)
- **`HomeActivity`** es el launcher en **Jetpack Compose** (`HomeScreens.kt`, sin Fragments ni ViewBinding), con barra inferior y cuatro pestañas respaldadas por ViewModels:
  - **Hoy** (`TodayScreen` + `TodayViewModel`): estado de dispositivos, tarjeta de error accionable (`AppError` con botón **Reintentar**), barra "Preguntar al agente" (abre `ChatActivity` con `EXTRA_INITIAL_QUERY` o STT), "Tu día" compuesto con `RoutineRunner.compose` (agenda, recordatorios, tareas, cumpleaños; TRM y clima usando `Prefs.userLocale`/`userCurrency`) y acciones rápidas.
  - **Biblioteca** (`LibraryScreen` + `LibraryViewModel`): lista unificada respaldada por `SearchIndex` (recientes o búsqueda en vivo), con filtros por tipo. Abre `NoteDetailActivity` / `RecordingDetailActivity`.
  - **Agente** (`AgentScreen` + `AgentViewModel`): chat y voz, estado de `ActionPolicy`, rutinas (plantillas, editor, activar/desactivar, "Probar", borrado).
  - **Ajustes** (`MoreScreen`): accesos a Dispositivos, Gafas, Audífonos, Hub de Ajustes (`SettingsActivity`), IA, Apps de notificaciones, Permisos y Registro de actividad.
- **`PermissionsActivity`** (`ui/permissions/PermissionCatalog`): centro de permisos Compose (propósito, estado y botón para conceder). Se muestra una vez en el primer arranque si falta un permiso esencial.

## 0.1 Servicios del Asistente
- **Búsqueda** (`search/SearchIndex`): FTS4 en `myvu_search.db`, un dato derivado que se reconstruye cuando cambia la firma del contenido. Indexa notas, grabaciones (título, transcripción, resumen, puntos de acción), recordatorios, tareas y chat. Texto normalizado sin acentos, prefijos y ranking (título ×3). Lo usan la Biblioteca y la skill `rag-history-search`.
- **Rutinas** (`routines/`): `ScheduledRoutine` + `RoutineStore` (JSON en preferencias), `RoutineRunner` (componer y entregar por notificación, voz o HUD), `RoutineScheduler`/`RoutineReceiver` (alarma exacta por rutina, se reprograma en `BootReceiver`), skill `schedule-routine`.
- **Datos**: `BirthdayService` (eventos de cumpleaños de los contactos) y `GmailService` (no leídos de la bandeja principal con la API de Gmail y el scope `gmail.readonly`; si no está disponible, usa las notificaciones).
- **Errores** (`core/errors/AppError`): `AppError.from(Throwable)` → mensaje localizado + log técnico; `Throwable.userMessage(where)`; `attempt(what) { }` para trabajo best-effort registrado; `ConnectionManager.lastErrorFlow` alimenta directamente a `TodayViewModel` y `GlassPanelViewModel` para mostrar tarjetas de error con acción **Reintentar**. `CrashReporter` guarda y rota `filesDir/logs/crash_log*.txt` (1 MB × 5) en almacenamiento interno sin absorber excepciones en release, y el Registro de actividad los incluye al compartir.
- **Voz y notificaciones**: `core/locale/SpeechNormalizer` (es-CO) y `service/NotificationDigest` (N palabras).


## 1. Visión General y Topología

La aplicación actúa como puente bidireccional entre el sistema operativo Android y el hardware de las gafas Meizu Myvu (pantalla micro-LED monocromática/verde, micrófonos duales, sensores IMU y trackpad táctil).

```
   ┌─────────────────────────────┐
   │    Meizu Myvu AR Glasses    │
   │  (HUD Micro-LED / Sensors)  │
   └──────────────┬──────────────┘
                  │  Bluetooth RFCOMM (SPP) / BLE GATT
                  ▼
   ┌─────────────────────────────┐
   │       Transport Layer       │
   │   - BtTransport (SPP)       │
   │   - BleTransport (GATT)     │
   │   - FrameReassembler        │
   └──────────────┬──────────────┘
                  │  Raw Frames / Stream
                  ▼
   ┌─────────────────────────────┐
   │       Protocol Layer        │
   │   - LinkProtocol            │
   │   - TlvBox / TlvTags        │
   │   - Pb (Protobuf Codecs)    │
   │   - Relay / RelaySequencer  │
   └──────────────┬──────────────┘
                  │  Decoded Events / Commands
                  ▼
   ┌─────────────────────────────┐
   │     Core Service Layer      │
   │   - MyvuService (Foreground)│
   │   - MirrorNotification      │
   │   - AutoSendAccessibility   │
   └──────────────┬──────────────┘
                  │  Event Bus / Flow
                  ▼
   ┌─────────────────────────────┬─────────────────────────────┐
   │        Skills Engine        │        UI & Storage         │
   │ - SkillManager              │ - Room Database (Notes/Rem) │
   │ - AI Engine (Local/Cloud)   │ - Material 3 Activities     │
   │ - Built-in Skills Handlers  │ - Live StateFlow Observers  │
   └─────────────────────────────┴─────────────────────────────┘
```

---

## 2. Capa de Transporte (`com.myvu.client.transport`)

### 2.1 Bluetooth SPP (`com.myvu.client.transport.bt`)
- **`BtTransport`**: Administra la conexión mediante sockets RFCOMM estándar de Android utilizando el UUID SPP (`00001101-0000-1000-8000-00805F9B34FB`).
- **`RfcommFraming`**: Aplica delimitación de tramas con encabezados de longitud y números de secuencia para evitar corrupción en flujos continuos.
- **`FrameReassembler`**: Ensambla paquetes fragmentados debido a los límites MTU del buffer de transmisión Bluetooth.

### 2.2 Bluetooth Low Energy (`com.myvu.client.transport.ble`)
- **`BleTransport`**: Gestiona el canal GATT para dispositivos emparejados o modo bajo consumo. Reintenta fallos transitorios de conexión inicial diferenciando `133` (`GATT_ERROR`, `MAX_CONNECT_ATTEMPTS = 3`) y `147` (`GATT_CONNECTION_TIMEOUT`, acotado a `MAX_TIMEOUT_147_ATTEMPTS = 1` vía `maxAttemptsForDisconnectStatus`) antes de abrir la sesión, marca `disconnectReported = true` y detiene el heartbeat al inicio de `close()` para suprimir falsos `onDisconnected` tras cierres intencionales, rastrea fallos consecutivos de escritura (`MAX_CONSECUTIVE_WRITE_FAILURES = 4`, reiniciado ante `GATT_SUCCESS` o notificaciones entrantes) y cachea `lastRequestedPriority` para evitar llamadas redundantes a `requestConnectionPriority` (`BALANCED` durante burst inicial, `LOW_POWER` tras estabilización y `HIGH` temporal en ráfagas activas).
- **`GlassesScanner`**: Escáner BLE que detecta anuncios de gafas Myvu aplicando `ScanFilter` por UUIDs (`0x0bd3`, `0x0bd1`) o MAC objetivo conocida en modo `LOW_POWER` por defecto (`LOW_LATENCY` solo en emparejado inicial), con fallback sin filtro cuando no existen coincidencias para compatibilidad con anuncios únicamente por nombre ("MYVU").
- **`GattQueue`**: Cola secuencial de operaciones GATT (`MAX_RETRIES = 8`, `RETRY_DELAY_MS = 60L`, `WATCHDOG_MS = 5000L`) con callback `onOpFailed: ((GattOp, String) -> Unit)?` que propaga timeouts, `status != GATT_SUCCESS`, pérdida de conexión o agotamiento de reintentos hacia `BleTransport.handleGattOpFailed()`, evitando que fallos en `enableNotifications` o `discoverServices` dejen el enlace colgado sin `BleHeartbeat`.
- **`BleHeartbeat`**: Envío periódico de pings (`HEARTBEAT_DATA` cada `20s` estándar, `25s` tras actividad reciente y `30s` en reposo profundo tras `60s` sin datos) con guardia `isLinkActive: (() -> Boolean)?` para detenerse limpiamente sin encolar escrituras muertas si el enlace cayó.
- **`BleReassembler` / `BleMessageChannel`**: Manejo de fragmentación y reensamblado en características BLE con MTU variable (23 a 517 bytes).

---

## 3. Capa de Protocolo y Serialización (`com.myvu.client.protocol`)

El hardware Meizu Myvu utiliza un protocolo híbrido compuesto por:

### 3.1 Link Protocol (`com.myvu.client.protocol.link`)
- **`LinkProtocol`**: Capa base de intercambio de información del dispositivo (`DeviceInfo`, `DeviceId`).
- Negocia capacidades al conectar: versión de firmware, soporte de audio, resolución de HUD y estado de carga.
- **`LinkCommands`**: Comandos de control para encendido de pantalla, apagado, ajuste de brillo y reseteo de display.

### 3.2 Formato TLV (`TlvBox`, `TlvTags`)
Los metadatos y configuraciones se empaquetan en estructuras **Type-Length-Value (TLV)**:
- **Tag (16-bit / 8-bit)**: Identificador del atributo o acción.
- **Length (16-bit)**: Longitud exacta del payload en bytes.
- **Value**: Bytes de datos (cadenas UTF-8, enteros little-endian, o sub-cajas TLV anidadas).

### 3.3 Protocol Buffers y Mensajería Relay (`Pb`, `Relay`, `RelayMessage`)
- Para el contenido visual rico (tarjetas del HUD, teleprompter, previsión del clima, notificaciones complejas), se serializan estructuras compactas estilo Protobuf binario (`Pb`, `PbValue`).
- **`RelaySequencer`**: Asigna identificadores de secuencia únicos a cada mensaje saliente, gestionando acuses de recibo (ACK) y reintentos.

---

## 4. Servicios de Segundo Plano (`com.myvu.client.service`)

### 4.1 `MyvuService` (Foreground Service) y Perfil Cero en Reposo
- Configurado con tipos de servicio en primer plano `connectedDevice` y `microphone` (requeridos por Android 14/15/16) con manejo de `onTimeout` y captura segura de `ForegroundServiceStartNotAllowedException`.
- Mantiene la sesión de transporte BLE/RFCOMM y coordina recursos bajo demanda (`applyIdleResourceState` / `syncIdleResources`):
  - `MediaSession` se inicializa inactiva (`isActive = false`) y solo se activa mientras exista un dispositivo conectado o en conexión (incluidos auriculares Bluetooth sin gafas vía `ACTION_START_HEADPHONE_SESSION` / `ensureStartedForHeadphones`, sin disparar escaneo BLE de gafas); al quedar 0 dispositivos conectados vuelve a inactivo y se libera `TextToSpeechHelper.shutdown()`. Asimismo, `screenOffReceiver` respeta `GeminiAudioRouter.shouldPreserveAudioOnScreenOff()` para no cortar sesiones activas de Gemini Live al guardar el teléfono.
  - `HealthService.syncWithConnectedDevices()` registra sensores de pasos (`TYPE_STEP_COUNTER` batched `120s`) únicamente cuando hay dispositivos conectados y no instancia el servicio si está en reposo.
  - `ContextualHudWorker.sync()` solo se agenda cuando `Prefs.proactiveHudEnabled` y la conexión de gafas está en `ConnectionState.READY`, cancelándose en `teardown()`, `ACTION_STOP` y `TotalDisconnectHelper`.
  - `ServiceWatchdogReceiver` opera cada `60 min` con `WorkManager` y verifica `isBluetoothEnabled()` antes de intentar arrancar `MyvuService`.
- Punto único de despacho: recibe eventos de las gafas (toques en el touchpad, comandos de voz) y los canaliza al motor de habilidades o a la interfaz de usuario.
- Notificación persistente con estado de batería, modo de espera pasiva (`"En espera pasiva (bajo consumo)"` cuando `isWaitingPassiveScan()`), errores de conexión (`AppError`) y reconexión manual/automática (`ACTION_RETRY_CONNECTION`).

### 4.2 `MirrorNotificationListener` y Enrutamiento Multi-Dispositivo
- Implementa `NotificationListenerService`.
- Filtra notificaciones según la configuración de aplicaciones habilitadas por el usuario (`NotificationAppsActivity`).
- **Enrutamiento Granular por Dispositivo (`DeviceNotificationMode`)**:
  - Cada dispositivo Bluetooth registrado en Room (`BluetoothDeviceEntity`) define su propio modo de notificación:
    1. **`BOTH`**: Envío visual al HUD/visor de las gafas y lectura simultánea por voz mediante `TextToSpeechHelper`.
    2. **`VISUAL_ONLY`**: Envío exclusivo al visor microLED/HUD de las gafas, suprimiendo la síntesis de voz (ideal para entornos silenciosos o de oficina).
    3. **`AUDIO_ONLY`**: Lectura por síntesis de voz (TTS) hacia los altavoces o auriculares, sin proyectar texto en la pantalla HUD.
    4. **`NONE`**: Silencia completamente las notificaciones para ese dispositivo.
  - **Canal de Audio TTS**: Al recibir una notificación, el servicio consulta los dispositivos activos conectados (`dao.getConnectedDevices()`); si alguno tiene activada la lectura sonora (`isAudioNotificationEnabled()`), reproduce *"De [App]: [Título]. [Texto]"*.
  - **Canal Visual HUD**: Verifica las preferencias de las gafas conectadas (`isVisualNotificationEnabled()`); además, cuando `ConnectionManager` mantiene conexión activa (`ConnectionState.READY`), complementa `activeDevices` con `BluetoothDeviceManager.getActiveGlasses()` para evitar pérdidas silenciosas de notificaciones en el HUD durante la carrera inicial de conexión BLE cuando los audífonos están en `AUDIO_ONLY`, respetando estrictamente si las gafas están en `NONE` o `AUDIO_ONLY`.
- Extrae título, texto, icono de la app remitente y las formatea como tarjetas de HUD para ser proyectadas en las gafas con auto-dismiss configurable (`GlassesConfig.getNotificationDuration`).
- **Compatibilidad Dual de Clave Temporal en Payload HUD**: En `Notifications.kt` se envían tanto `"createTime"` como `"crateTime"` para garantizar compatibilidad con variantes de firmware Flyme XR.
- **Lectura de Notificaciones a Petición desde las Gafas (IPC `com.upuphone.ai.ttsengine`)**:
  - `MirrorNotificationListener` mantiene en memoria la última notificación procesada (`lastSpokenNotification`).
  - Cuando el usuario interactúa con la patilla táctil en el HUD para escuchar la notificación, las gafas emiten una petición StarryNet IPC al paquete `com.upuphone.ai.ttsengine.phone` con `caller: "com.tts.notification"`.
  - `InboundRouter.checkTtsEngineRequest()` intercepta este mensaje y dispara `MirrorNotificationListener.readLastNotificationAloud(context)` utilizando `TextToSpeechHelper`. Si el mensaje IPC especifica `caller: "com.tts.assistant"`, sintetiza directamente el texto adjunto en el payload.

### 4.3 `AutoSendAccessibilityService` y Watchdog de Persistencia
- Permite acciones de accesibilidad para automatizar el envío de mensajes de texto en aplicaciones como WhatsApp, Telegram y SMS sin requerir manipulación manual del dispositivo.
- **Watchdog de Persistencia y Auto-Activación**:
  - Al actualizar el APK (`ACTION_MY_PACKAGE_REPLACED`), Android apaga con frecuencia los servicios de accesibilidad de apps externas.
  - `autoEnableIfPermitted(context)`: Reactiva el servicio de forma programática escribiendo en `Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES` si el usuario otorgó manualmente el permiso vía `adb shell pm grant com.myvu.client android.permission.WRITE_SECURE_SETTINGS` (no se declara en el manifiesto).
  - `notifyAccessibilityDisabled(context)`: Si no tiene permiso ADB, despacha una notificación de alta prioridad (Heads-Up) con canal propio (`myvu_accessibility_alert`) que conduce directamente a la pantalla de Ajustes de Accesibilidad con un solo toque.
  - Se ejecuta proactivamente en `BootReceiver` (`MY_PACKAGE_REPLACED`, `BOOT_COMPLETED`), `MyvuService` (`onCreate`) y en la UI (`ConnectActivity` y `SettingsActivity` en `onResume`), con banner de alerta y utilidad para copiar el comando ADB al portapapeles.

### 4.4 Gestión de Audio Bluetooth Clásico (`AudioProfiles` & `ConnectionManager`)
- **Doble Enlace Sin Contención (BLE primero, Classic BR/EDR diferido)**: Las gafas Myvu utilizan BLE para telemetría/control y Bluetooth clásico (BR/EDR) para audio (HFP y A2DP). `ConnectionManager` difiere la instanciación de `AudioProfiles` (proxies `HEADSET`/`A2DP`) hasta `BleTransport.onReady()`, evitando abrir proxies clásicos ni reintentar cada `15s` cuando BLE falla con `status=147`. En `onReady()`, consulta pasivamente `audioProfiles?.currentBtStatus()` sin disparar paging clásico simultáneo al handshake ECDH + `initBurst`. Solo tras `onSessionReady()` + `AUDIO_CONNECT_DELAY_MS` (`1200ms`) invoca `connectAudioProfiles()` vía `audioConnectRunnable`, evitando colisiones en el controlador HCI durante el arranque.
- **Resolución de MAC Dual y Liberación en Reposo**: `resolveTargetDevice` busca el dispositivo clásico emparejado con nombre `"MYVU"` o MAC coincidente. Al ejecutarse `teardown()`, `audioProfiles?.close()` libera siempre los proxies `HEADSET`/`A2DP` y su `BroadcastReceiver` para mantener RAM/IPC en cero sin dispositivo activo.
- **Aislamiento de ACL Clásico (`BluetoothDeviceManager`)**: Si Android emite `ACTION_ACL_DISCONNECTED` para el perfil clásico mientras `ConnectionManager` mantiene la sesión BLE `READY` con esas gafas (`bleReadyForDevice`), se preserva el estado conectado en Room DB sin falsas desconexiones.
- **Estado del Adaptador Bluetooth (`BluetoothAdapter.ACTION_STATE_CHANGED`)**: `BluetoothDeviceManager` reacciona a `STATE_OFF`/`STATE_TURNING_OFF` deteniendo escaneos, marcando dispositivos desconectados y notificando `ConnectionManager.onBluetoothAdapterOff()` (reposo inmediato sin timers ni errores en UI); ante `STATE_ON` resincroniza dispositivos y llama `onBluetoothAdapterOn()`.

### 4.5 Subsistema de Gestos Táctiles y Botón Físico (`TouchGestureManager`, `InboundRouter`, `GlassGesture`, `MediaSession`)
- **Separación Estricta: Botón Físico de Montura vs. Sensores Táctiles de Patillas ("Patas")**:
  - **Botón Físico de la Montura (`GlassGesture.ACTION_BUTTON`, codes 202, 230, 231)**:
    - **Toque Simple / Pulsación Corta (`code 202, 230` / `ACTION_BUTTON`)**: Muestra y consulta el Dashboard / HUD nativo de las gafas (`executeHudDashboard()`). Restablece inmediatamente el acumulador de toques de software (`accumulatedTapCount = 0`, `lastTapTime = 0L`), evitando por completo que se sintetice un falso doble toque en las patillas o se abra Google Assistant.
    - **Pulsación Larga / Mantener Presionado (`code 231` / `KEYCODE_VOICE_ASSIST` y trigger `code: 3`)**: Invoca al asistente configurado en la entidad de gafas activas (`BluetoothDeviceManager.getActiveGlasses()?.actionButtonAction` con fallback a `Prefs.glassesActionButtonAction(context)` vía `TouchGestureManager.getActionButtonMapping()`), procesándose de forma independiente de `touchpadLongPressAction`.
    - **Ventana de Supresión Temporal de Patilla (`PHYSICAL_BUTTON_SUPPRESSION_MS = 3000L`)**: Cada vez que se detecta una pulsación del botón físico (vía trigger de IA o evento de tecla), `TouchGestureManager` activa una ventana de supresión de 3000ms. Cualquier toque de patilla capacitiva detectado durante esta ventana (generado por la mano al sujetar las gafas para presionar el botón) es ignorado automáticamente, impidiendo la ejecución consecutiva de dos acciones o interrupciones de gestos parásitos (ej. `MEDIA_NEXT`).
    - **Supresión Dinámica Durante Conversación Activa (`AiConversation.isConversationActive`)**: Mientras el usuario mantiene un diálogo activo con la IA (escucha, transcripción o respuesta), tanto `GlassesEventHandler` como `TouchGestureManager` descartan inmediatamente cualquier toque capacitivo en las patillas de las gafas, y `MirrorNotificationListener` suspende el despacho de notificaciones externas al visor HUD para prevenir la sobreescritura o cierre involuntario de la pantalla de IA.
    - **Deduplicación Bidireccional de Disparos Firmware**: Si el paquete de trigger de IA (`code: 3`) y el evento de tecla de telemetría (`key_code: 231/230/202`) llegan casi simultáneamente por canales distintos, el primer canal recibido despacha la acción y el segundo es descartado como duplicado (`lastPhysicalKeyEventTime` dentro de 500ms), garantizando una única acción por pulsación.
  - **Sensores Táctiles de las Patillas (`sync_glass_event` -> `key_event`)**: Captura las interacciones táctiles en las varillas de las gafas a través de todos los emisores de hardware:
    - `sender: 1`: Sensor táctil capacitivo de la patilla principal/derecha.
    - `sender: 2`: Sensor de montura / patilla izquierda (`key_code: 202` para pulsación corta de botón).
    - `sender: 4`: Controlador virtual / phonepad del launcher Flyme XR.
- **Enrutamiento Dual de Toques (Protocolo RFCOMM + Bluetooth AVRCP)**:
  - **Capa de Protocolo StarryNet (`InboundRouter`)**: Analiza eventos entrantes desde `event_tracking`, `sync_glass_event`, `phonepad`, `trackpad`. Extrae `key_code` de `_event_attr_value_` e ignora liberaciones (`down_or_up: 0`) para evitar dobles disparos, procesando todos los emisores táctiles (1, 2, 4). Filtra telemetría no táctil (`suspend_stats`, `iot_screen_status_change`, `iot_voice_wakeup`, `iot_voice_quit`).
    - **Consolidación de Contacto Mecánico (Down/Tap/Up)**: Si en un lote concurre una pulsación confirmada (`210`, `230` o `202`), descarta automáticamente los eventos de transición `200` (down) y `203` (up) del mismo emisor/toque, evitando que un único toque físico sea interpretado como dos toques sucesivos.
    - **Filtrado Antirruido de Micro-Swipes Parásitos**: Al apoyar el dedo sobre la patilla capacitiva, el hardware frecuentemente genera micro-desplazamientos de fricción reportando un swipe (`206` o `207`) junto con un toque (`210`) en el mismo milisegundo (`key_event_time`). `InboundRouter.dispatchGestureBatch` detecta y suprime automáticamente los micro-swipes que ocurran a `<= 50ms` de un toque intencional del mismo sensor.
    - **Deduplicación de Rebotes en Lote**: Elimina rebotes de contacto capacitivo idénticos consecutivos con el mismo timestamp de hardware.
    - **Síntesis Directa de `DOUBLE_TAP` / `TRIPLE_TAP` Calibrada**: Si el buffer de telemetría agrupa 2 o 3 toques `TAP` con diferencia de hardware timestamp dentro de la ventana ampliada (`30L..1100L` ms para `DOUBLE_TAP`, `30L..1350L` ms para `TRIPLE_TAP`), promueve los eventos directamente evitando falsos descartes por jitter BLE.
    - **Ordenamiento por Prioridad en Lotes Simultáneos**: Si un lote contiene múltiples gestos en la misma ventana temporal, se procesan respetando la jerarquía de intención: `ACTION_BUTTON` (prioridad 0) > `DOUBLE_TAP` > `TRIPLE_TAP` > `TAP` > `LONG_PRESS` > `SWIPE`.
  - **Capa Bluetooth AVRCP (`MyvuService.MediaSession`)**: Alberga una `MediaSession` activa que intercepta eventos de hardware transmitidos por el perfil de audio clásico (`BluetoothHeadset` / AVRCP) de las gafas (`KEYCODE_HEADSETHOOK`, `KEYCODE_MEDIA_PLAY_PAUSE`, `KEYCODE_MEDIA_NEXT`, `KEYCODE_MEDIA_PREVIOUS`, `KEYCODE_MEDIA_FAST_FORWARD`, `KEYCODE_MEDIA_REWIND`, `KEYCODE_VOICE_ASSIST`), distinguiendo pulsaciones simples y dobles para enrutarlas a `TouchGestureManager`.
  - **Mapeo Unificado (`GlassGesture.fromCode`)**: Asocia keycodes estándar y nativos Flyme XR:
    - `202, 230, 231` (Flyme Action Button Short / Long Press) -> `ACTION_BUTTON`.
    - `1, 23` (DPAD_CENTER), `66` (ENTER), `79` (HEADSETHOOK), `85` (PLAY_PAUSE), `96` (BUTTON_A), `200, 203, 210` (Flyme Temple Tap) -> `TAP`.
    - `2, 211` (Flyme Temple Double Tap) -> `DOUBLE_TAP`.
    - `3` -> `TRIPLE_TAP` (salvo que `name` contenga explícitamente `action_button`, `action_btn` o `assist`).
    - `4, 212` (Flyme Temple Long Press), `219` y nombres con `long`/`deep_touch`/`hold`/`press` (evaluados antes que `tap`/`click` para proteger `long_tap`/`long_click`) -> `LONG_PRESS`.
    - `5, 19` (DPAD_UP), `22` (DPAD_RIGHT), `87` (NEXT), `90` (FAST_FORWARD), `92` (PAGE_UP), `201, 206` (Flyme Temple Swipe Forward) -> `SWIPE_FORWARD`.
    - `6, 20` (DPAD_DOWN), `21` (DPAD_LEFT), `88` (PREV), `89` (REWIND), `93` (PAGE_DOWN), `207, 237` (Flyme Temple Swipe Backward) -> `SWIPE_BACKWARD`.
- **Despacho Personalizable, Debounce Inteligente y Sintetizador de Gestos (`TouchGestureManager`)**:
  - **Política de entrada (`GlassesEventHandler`)**: Es el único dueño de la política de entrada de las gafas. Se registra en el `InboundRouter` de `ConnectionManager` y maneja el botón de IA (`code:3`), la palabra de activación (`code:7`), la liberación del botón (`control:0`), los gestos del touchpad, las peticiones de clima y la batería. Enruta los toques de patilla a `TouchGestureManager.handleGesture()` con el timestamp de hardware (`eventTime`) extraído de la telemetría Flyme XR (`_event_time_`, `key_event_time`).
  - `ConnectionManager` no contiene lógica de gestos: crea `GlassesEventHandler` con un `Delegate` (`wakeRelay`, `triggerAi`, `pageClosed`, `refreshWeather`, `updateBattery`, `sendAction`). `ConnectionManager.executeGesture()`, usado por las teclas del teléfono en `MyvuService`, delega en `GlassesEventHandler.handleGesture()`. `GlassesEventHandlerPolicyTest` prueba esta política sin Bluetooth.
  - **Sincronización con Reloj de Hardware de las Gafas**: Si los toques sufren retrasos de transmisión por reconexión o buffer Bluetooth tras desuspensión, `TouchGestureManager` calcula el intervalo real usando los timestamps físicos de las gafas (`Math.abs(eventTime - lastTapEventTime)`), eliminando falsos negativos por jitter de red.
  - **Inmunidad de Debounce para Acciones Nulas y HUD (`NONE`, `HUD_DASHBOARD`)**: Los toques orientados a HUD o sin acción configurada no activan debounce parasitario, permitiendo consultas fluidas del estado en la montura.
  - **Debounce Optimizado (200ms)**: Previene ejecuciones múltiples no deseadas.
  - **Protección contra Rebotes Eléctricos (< 180ms)**: Si llega un `TAP` dentro de un intervalo menor a 180ms respecto al anterior, se descarta como rebote eléctrico sin sobreescribir `lastTapTime`, manteniendo intacta la ventana de detección para el segundo toque real.
  - **Sintetizador Software Multi-Toque Diferido Sin Colisiones (`TouchGestureManager.TapScheduler`, ventana `350ms`)**:
    - Si ni `DOUBLE_TAP` ni `TRIPLE_TAP` tienen acción configurada (`!hasDouble && !hasTriple`), `TAP` se ejecuta inmediatamente sin latencia.
    - Si existe `DOUBLE_TAP` o `TRIPLE_TAP`, el primer `TAP` se agenda en `TapScheduler` (`350ms`), evitando que un doble o triple toque dispare antes la acción de toque simple (cero fugas de `TAP` incluso cuando `DOUBLE_TAP == NONE && TRIPLE_TAP != NONE`).
    - Al llegar el 2.º toque: si `TRIPLE_TAP` no está configurado, despacha `DOUBLE_TAP` de inmediato; si `TRIPLE_TAP` está configurado, espera `350ms` antes de confirmar `DOUBLE_TAP` para no abortar ni duplicar contra un 3.º toque; al llegar el 3.º toque cancela los pendientes y ejecuta `TRIPLE_TAP`.
  - **Lectura Priorizada por Dispositivo Activo**: `TouchGestureManager` lee la entidad Room activa vía `BluetoothDeviceManager.getActiveGlasses()` (con caché sincronizada) antes de recurrir a `Prefs`, propagando gestos e IDs normalizados (`GestureAction.fromId` con alias heredados y soporte para `CREATE_AI_NOTE`, `DAILY_BRIEFING`, `READ_UNREAD_NOTIFICATIONS`).
  - `launchAuraVoiceChat` y `launchAiNoteRecorder` también utilizan `SendTrampolineActivity` para despachar sobre pantalla bloqueada.
  - **Lanzamiento Universal de Apps (`app:<package_name>`)**: Permite vincular cualquier gesto con aplicaciones instaladas en el teléfono móvil (ej. Spotify, WhatsApp, Cámara, YouTube). Al detectarse el gesto, `LockScreenHelper.wakeUpScreen()` enciende la pantalla, `SendTrampolineActivity` descarta el keyguard y lanza la app al frente, notificando en el HUD de las gafas (*"Abriendo [App]..."*).
  - **Integración con App Gemini y Enrutamiento Bluetooth Unificado (`GeminiAudioRouter` + `TouchGestureManager`)**: Al ejecutarse `LAUNCH_GEMINI` (`VOICE_TURN`) o `LAUNCH_GEMINI_LIVE` (`LIVE_CONTINUOUS`) desde gafas o auriculares (`HeadphoneGestureManager`, con tono corto *earcon* de 80ms para no contaminar el micrófono con TTS), `TouchGestureManager.launchGeminiAssistant()` despierta la pantalla (`autoReLock = !isLive`), obtiene el dispositivo preferido (`BluetoothDeviceManager.getPreferredAudioTarget()`) e inicia `GeminiAudioRouter.startSession()` antes de abrir la interfaz.
  - **Selección y Negociación de Micrófono Bluetooth (`GeminiAudioRouter`)**: Soporta `AudioDeviceInfo.TYPE_BLUETOOTH_SCO`, LE Audio `TYPE_BLE_HEADSET` (26) y `TYPE_HEARING_AID` (23) priorizando MAC / nombre del dispositivo activo (`selectPreferredBluetoothCandidate`). Espera confirmación real de enlace (`OnCommunicationDeviceChangedListener` en API 31+ con timeout de 450ms o `ACTION_SCO_AUDIO_STATE_UPDATED` con `RECEIVER_NOT_EXPORTED` en API <31 con timeout de 500ms) antes de lanzar Gemini.
  - **Lanzamiento Seguro con Celular Guardado (`SendTrampolineActivity` + Fallback)**: Cuando la pantalla está bloqueada, abre `com.google.android.apps.bard` vía `SendTrampolineActivity.launchWithKeyguardDismiss(..., fallbackIntent)`. Si el keyguard requiere PIN/biometría sin desbloqueo previo (`onDismissCancelled`/`onDismissError` o timeout de 2.5s), despacha automáticamente el fallback (`ACTION_VOICE_COMMAND` / `ACTION_ASSIST` / `ACTION_VOICE_SEARCH_HANDS_FREE`). Requiere `<queries>` declarados en `AndroidManifest.xml` para `bard` y `googlequicksearchbox`.
  - **Ciclo de Vida de Audio Voz vs. Live Multi-Turno**:
    - **`VOICE_TURN`**: Ventana inicial de 12s extendida 9s al activarse el micrófono (`notifyVoiceMicActivated`) y monitoreada vía `AudioRecordingCallback`; al finalizar la captura de voz del usuario libera el canal SCO tras 1.2s para reproducir la respuesta de Gemini en A2DP estéreo.
    - **`LIVE_CONTINUOUS` (`LAUNCH_GEMINI_LIVE`)**: Abre directamente `com.google.android.apps.bard`, `AutoSendAccessibilityService.findAndClickGeminiLiveButton` recorre hasta `420` nodos visibles (`MAX_BFS_GEMINI_NODES`, ignorando nodos con `!isVisibleToUser`) y pulsa el botón *Live* (excluyendo controles de cierre/mute), manteniendo el micrófono Bluetooth activo hasta `Prefs.geminiLiveScoTimeoutMinutes` (15 min por defecto). `shouldPreserveAudioOnScreenOff()` mantiene vivo el enlace Bluetooth cuando el usuario apaga la pantalla o guarda el celular (`MyvuService.screenOffReceiver`, `LockScreenHelper.lockDevice` y `AutoSendAccessibilityService.shouldIgnoreWindowForLiveExit` ignorando `com.android.systemui`), y lo libera al salir de Gemini hacia otra app real tras la ventana de gracia (`6s`, `GEMINI_LIVE_EXIT_GRACE_MS`) o al repetir el gesto / pulsar `KEYCODE_VOICE_ASSIST` (toggle off).
  - **Asistente del Teléfono Separado (`LAUNCH_PHONE_ASSISTANT`)**: Acción independiente que sí emite `KEYCODE_VOICE_ASSIST` y `ACTION_VOICE_COMMAND` para invocar al asistente predeterminado del sistema operativo (Google Assistant / Bixby).
  - **Temporizador Parametrizable de Auto-Bloqueo de Pantalla (`LockScreenHelper.scheduleReLock`)**: Cada vez que una interacción desde las gafas enciende la pantalla (`wakeUpScreen`), se programa un temporizador automático con el valor configurado por el usuario en Ajustes (`Prefs.screenReLockTimeoutSeconds`, 15s a 300s, **60s / 1 min por defecto**). Al expirar, apaga y bloquea el dispositivo de inmediato vía `AutoSendAccessibilityService.performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN)`, protegiendo el terminal y evitando consumos en el bolsillo.
  - Acciones nativas adicionales: `LAUNCH_LOCAL_AI`, `LAUNCH_PHONE_ASSISTANT`, `MEDIA_PLAY_PAUSE`, `MEDIA_NEXT`, `MEDIA_PREV`, `WEATHER_SYNC`, `ZEN_MODE`, `TOGGLE_MIRROR`, `OPEN_TELEPROMPTER` o `NONE`.
- **Control de Reenvío del Launcher**:
  - `GlassesSettingsViewModel` persiste de forma atómica en Room + `Prefs` vía `BluetoothDeviceManager.updateGlassesGestures(...)`, omite el placeholder ficticio `MYVU-GLASSES-01` al resolver la MAC real y respeta `Prefs.musicTouchPanelEnabled(ctx)` al emitir `SystemSettings.setMusicTpControl(...)` en lugar de forzar `true`.
- **Selector de Apps en Ajustes**:
  - `SettingsActivity.showAppPickerDialog()` permite seleccionar interactivamente cualquier app del dispositivo y mapearla al gesto táctil deseado.

### 4.6 Gestión Inteligente de Enlace RFCOMM SPP, Supresión de Bucles y Despacho de Notificaciones
- **Protocolo de Reposo Profundo de Flyme XR**:
  - Las gafas Meizu MYVU cierran activamente su servidor Bluetooth SPP (`CMD_SPP_SERVER_REQUEST_STATE_CLOSE`) para permitir que la radio y el microprocesador entren en modo de reposo profundo (deep sleep / suspend) cuando no hay funciones de alto ancho de banda activas (como navegación HUD o streaming de pantalla).
- **Supresión Definitiva del Bucle Ping-Pong RFCOMM**:
  - **Cooldown de Reapertura (`SPP_COOLDOWN_MS = 15000L`)**: Tras el cierre del servidor SPP por las gafas, `ConnectionManager` registra `lastSppServerClosedAt`. Si el daemon BLE de las gafas emite ráfagas repetidas de `CMD_SPP_SERVER_REQUEST_CONNECT` (71) o `CMD_SPP_SERVER_REQUEST_STATE_OPEN` (72) dentro de la ventana de 15 segundos sin que haya una funcionalidad activa que requiera el relay, las solicitudes son descartadas (`handleSppOpenRequest`), previniendo ciclos de conexión/cierre cada 2 segundos.
  - **RFCOMM Estrictamente Bajo Demanda (`isRelayFeatureActive`)**: El enlace RFCOMM de Bluetooth clásico (BR/EDR) se mantiene suspendido cuando sólo se transmiten notificaciones, telemetría o ajustes (los cuales viajan con consumo mínimo por BLE). Se activa bajo demanda exclusivamente cuando se inicia el uso del trackpad (`trackpadStart`), se graba audio por el micrófono para el asistente de IA o el usuario ejecuta una acción explícita (`wakeRelay(force = true)`).
  - **Modo Pasivo Protegido en `RelaySupervisor.wake(force: Boolean = false)`**: Si `sppServerSuspended` está activo porque las gafas solicitaron entrar en modo pasivo de bajo consumo, cualquier invocación no forzada (`force = false`) es ignorada para no violar el estado de ahorro de energía. Únicamente eventos explícitos con `force = true` reactivan el supervisor.
- **Umbral de Estabilidad en `RelaySupervisor` (`STABLE_RELAY_THRESHOLD_MS = 30000L`)**:
  - Requiere que el relay permanezca conectado y estable durante al menos 30 segundos continuos antes de resetear el contador de reintentos (`attempt = 0`).
  - Desconexiones tempranas no resetean el contador a 0, preservando el backoff exponencial estricto (2s -> 4s -> 8s -> 16s -> 32s -> 60s) en lugar de martillar el socket cada 2 segundos.
- **Despacho Inmediato de Notificaciones (Zero-Latency Delivery)**:
  - Las notificaciones son tramas JSON livianas (<500 bytes) compatibles con el canal de datos BLE.
  - Si el enlace RFCOMM no está activo (`transport == null`), `sendActionNow()` despacha la notificación inmediatamente sobre el canal BLE autenticado (`bleSession`), reduciendo la latencia de entrega de 9 segundos a <50ms.
- **Activación Conservadora en `onSessionReady(null)`**:
  - `ConnectionManager` pasa `force = shouldForceRelayOnSessionReady(isRelayFeatureActive)` a `supervisor?.wake(...)` para no forzar la apertura del socket RFCOMM si las gafas cerraron SPP y no hay función activa que lo requiera.
  - La sesión BLE inicia en `CONNECTION_PRIORITY_BALANCED` durante el burst inicial y desciende a `CONNECTION_PRIORITY_LOW_POWER` tras `BLE_IDLE_SETTLE_MS` (`3000ms`), salvo que `highPerfActive` esté encendido.

---

## 5. Motor Modular de Habilidades (Skills Engine) y Tool Calling

El subsistema en `com.myvu.client.skills` permite añadir funcionalidades al dispositivo y gafas de forma modular:

1. **Definición de Skill**: Cada habilidad se declara en `app/src/main/assets/skills/built-in/<skill-name>/SKILL.md` con parámetros tipados.
2. **`SkillToolConverter`**: Transforma dinámicamente las habilidades registradas en esquemas JSON Schema de herramientas (**OpenAI / Claude / LiteLLM Tool Definitions**) con sus propiedades y tipos requeridos.
3. **`SkillManager` & `SkillRegistry`**: Mapea identificadores normalizados (`call_contact` <-> `call-contact`) y expone los ejecutores nativos (`SkillHandler`).
4. **`BaseSkillHandler`**: Expone métodos para interactuar con el HUD (`renderCard()`, `showToast()`, `streamText()`).

### Categorías de Habilidades
- **Voz y Asistencia**: `ai-voice-recorder`, `gemini-live-assistant`, `smart-translate-hud`.
- **Productividad**: `create-note`, `create-reminder`, `calendar-events`, `smart-agenda-planner`.
- **Comunicación**: `call-contact`, `send-whatsapp`, `send-telegram`, `unread-notifications`.
- **Información Rápida**: `weather-forecast`, `hud-navigation`, `google-search`, `currency-convert`.

### 5.0 Seguridad: Confirmación de Acciones Sensibles (`SensitiveActionGate`, `ActionPolicy`)
- **Riesgo**: El modelo lee contenido de terceros (mensajes sin leer, correos, páginas web). Ese contenido puede traer instrucciones inyectadas, por lo que una petición del modelo de enviar o llamar no equivale a la intención del usuario.
- **Política** (`Prefs.actionPolicy`, clave `ai_action_policy`): `CONFIRM_SENSITIVE` por defecto, `ALLOW_ALL` o `DENY_ALL`.
- **Acciones sensibles**:
  - Skills: `send-whatsapp`, `send-telegram`, `send-email`, `send-sms`, `call-contact`, `voip-call`.
  - Acciones JSON legacy: `send_sms`, `make_call`, `call_*`, `open_whatsapp`, `open_telegram`.
- **Puntos de control**: Todos los caminos donde la salida del LLM se convierte en acción pasan por `SensitiveActionGate.decide()`:
  - `AgenticToolExecutor` corta el bucle ReAct y devuelve el prompt de confirmación.
  - `SkillExecutor` cubre las etiquetas `[SKILL: ...]`.
  - `AiConversation.deliver()` cubre las `GeminiAction` legacy.
- **Confirmación**: La acción queda retenida (una sola a la vez, TTL de 60 s) y solo se ejecuta si la **siguiente frase del usuario** es una confirmación completa ("confirmar", "sí, envíalo", "dale"…). `SensitiveActionGate.resolve()` solo se invoca con texto del usuario, en `AiConversation.askAi()` y `ChatActivity.sendUserQuery()`. Cualquier otra frase descarta la acción.
- **Fuera del gate**: Los comandos directos que resuelve `VoiceActionRouter` no pasan por el LLM.

### 5.1 Control de Medios y Aplicaciones Externas (`com.myvu.client.media.MediaPlaybackHelper`)
- **Doble Capa de Control de Transporte**:
  - **`MediaSessionManager` + `MediaController`**: Aprovecha el permiso de escucha de notificaciones de `MirrorNotificationListener` para interactuar directamente con la sesión activa de reproducción. Soporta comandos directos (`play`, `pause`, `skipToNext`, `skipToPrevious`, `stop`) y lectura de metadatos (`METADATA_KEY_TITLE`, `METADATA_KEY_ARTIST`) para responder en HUD y voz a *"¿Qué canción está sonando?"*.
  - **`AudioManager.dispatchMediaKeyEvent`**: Fallback seguro mediante keycodes multimedia del sistema (`KEYCODE_MEDIA_PLAY`, `KEYCODE_MEDIA_PAUSE`, etc.).
- **Soporte de Aplicaciones Libres y Comerciales**:
  - **NewPipe y forks (Tubular, BraveNewPipe)**: Búsqueda mediante `ACTION_SEARCH` y reproducción por deep link interceptable de YouTube.
  - **OpenTune y clientes YouTube Music (InnerTune, RiMusic, ViMusic)**: Búsqueda y reproducción mediante `INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH` y MediaSession.
  - **Spotify, YouTube Music, YouTube, VLC, Deezer**: Integración nativa con URIs de búsqueda y paquetes declarados en `<queries>`.
- **Ejecución con Pantalla Bloqueada en Bolsillo**:
  - Uso de `SendTrampolineActivity` y `LockScreenHelper` para despachar intents multimedia sin ser bloqueados por las restricciones en segundo plano de Android.
- **Fast-Paths en `VoiceActionRouter` y Skill Agéntica**:
  - Respuestas en <5ms para órdenes de voz frecuentes (*"reproduce [canción] en NewPipe"*, *"busca [video] en OpenTune"*, *"salta la canción"*, *"qué canción suena"*).
  - Habilidad `app-media-control` expuesta a Gemini/LiteLLM/Claude/OpenAI con esquemas JSON de OpenAPI para invocación agéntica autónoma.

---

## 6. Integración de Inteligencia Artificial (OpenAI / Claude / LiteLLM / Gemini & On-Device)

- **Tool Calling Nativo en OpenAI (`OpenAiClient`) y Anthropic Claude (`ClaudeClient`)**:
  - `OpenAiClient` se comunica con endpoints OpenAI / LiteLLM / Groq / Ollama (`/v1/chat/completions`) soportando Function Calling nativo y fallback automático si el modelo rechaza `response_format: json_object`.
  - `ClaudeClient` implementa `supportsToolCalling() = true` y `chat(...)` sobre `/v1/messages` (`anthropic-version: 2023-06-01`), colocando el mensaje `system` en nivel superior, convirtiendo herramientas a `input_schema`, mapeando respuestas `tool_use` y agrupando mensajes `tool` consecutivos en bloques `user` con `tool_result`.
  - **`AgenticToolExecutor`**: Orquesta el bucle autónomo **ReAct** con todos los clientes que soportan tool calling (`GeminiClient`, `LocalAiClient`, `OpenAiClient`, `ClaudeClient`):
    1. Envía el mensaje del usuario junto con las definiciones de herramientas (`tools: [...]`).
    2. Si el modelo solicita invocar una o varias herramientas (`tool_calls`), la aplicación ejecuta los handlers correspondientes en segundo plano.
    3. Retorna las observaciones con el rol `tool` (`tool_call_id`).
    4. El modelo sintetiza la respuesta informada final optimizada para el display HUD de las gafas AR (1-2 oraciones claras).
  - **Fallback Multi-Proveedor (`AiConversation`)**: `buildCandidateClients` arma la lista de proveedores configurados (primario + secundarios con credenciales válidas); si el proveedor primario falla en turno 1 sin texto ni acciones (`AgenticExecutionResult.failed == true`), reintenta automáticamente con el siguiente proveedor disponible.
  - **TLS Fail-Closed (`AiHttpClient`)**: Cuando `ignoreSsl == false`, `AiHttpClient` falla cerrado ante errores `SSLException` sin degradar automáticamente la verificación de certificados.
  - **Structured Outputs**: Salida JSON garantizada (`response_format: {"type": "json_object"}`) en `NoteAiProcessor` y `MeetingAiProcessor` para extracción sin fallos de regex.
- **Motor Local / Privado (`LocalAiClient` / `OpenAiClient`)**:
  - Inferencia mediante servidor local u OpenAI-compatible endpoint (LiteLLM, Ollama, vLLM) en la red local o dispositivo con soporte completo de Function Calling.
- **Motor Nube Conversacional (Gemini Live / `GeminiClient`)**:
  - Streaming conversacional de baja latencia con Gemini Live o API REST de Gemini.

### 6.0 Entrega de Respuestas: HUD y Voz (`AiResponseDelivery`, `HudSummary`)
- `AiResponseMode` (`voice_only`, `visual_only`, `voice_and_visual`) decide los canales de salida.
- **Resumen en el HUD**: cuando la respuesta también se habla y la conversación pertenece a las gafas (`AiConversation.condenseHudWhenSpoken`, que activa `ConnectionManager.ai()`), el HUD recibe `HudSummary.condense()`: oraciones completas hasta 160 caracteres, o un corte en límite de palabra con "…". La voz lee la respuesta completa. Se desactiva con `Prefs.hudCondensedAnswers` (`hud_condensed_answers`). En `visual_only` el HUD siempre muestra el texto completo.
- La instancia de `ChatEngineService` no resume, porque su `sender` guarda la respuesta completa en el historial.
- Con solo audífonos no se usa el HUD: `HeadphoneGestureManager` despacha voz, Gemini / Gemini Live o IA Local y respuesta por TTS.
- **Paginación** (`HudAnswerPager`): cuando el HUD recibió un resumen, durante 90 s el swipe adelante muestra la página siguiente de la respuesta completa (tarjeta `Notifications.buildShow`, "(n/total)") y el swipe atrás la anterior. Al llegar al final muestra "Fin de la respuesta". Mientras el pager está abierto, estos swipes no ejecutan su acción mapeada.
- **Confirmación por gesto** (`SensitiveActionGate`): mientras hay una acción sensible pendiente, el doble toque en la patilla la confirma y el swipe atrás la cancela. Se intercepta con `TouchGestureManager.ActionExecutor.interceptGesture()`, después de la supresión del botón físico y de la síntesis de toques. El prompt de confirmación nunca se resume.
- **Barge-in en audífonos**: el primer toque mientras `TextToSpeechHelper` habla corta la voz y registra `bargeInStoppedAtMs` para que toques siguientes dentro de `650ms` continúen como doble o triple toque sin truncar `LAUNCH_GEMINI_LIVE`.
- **Ajustes**: el interruptor "Resumen en HUD" está en `GlassesSettingsActivity` y "Pedir confirmación antes de que la IA envíe mensajes o llame" en `SettingsActivity`. Para desactivar este último hay que aceptar una advertencia.
- **Enrutamiento de Audio TTS a Gafas A2DP (`STREAM_MUSIC`)**: Para que las respuestas del asistente de IA y las lecturas de notificaciones suenen en los altavoces de las gafas MYVU, `TtsPlayer` y `TextToSpeechHelper` configuran `AudioAttributes` (`USAGE_MEDIA`, `CONTENT_TYPE_SPEECH`) y suministran explícitamente `KEY_PARAM_STREAM = AudioManager.STREAM_MUSIC` en `tts.speak()`. Esto asegura que el subsistema de audio de Android dirija el flujo hacia el enlace Bluetooth A2DP activo hacia las gafas en lugar de reproducir por el altavoz interno del teléfono.
- **Robustez del Servicio STT (`AndroidSpeechRecognizer`, `AudioOptimizer`, `SttProvider`)**:
  - `AndroidSpeechRecognizer` usa `cachedPreferOffline = false` por defecto para evitar fallos instantáneos (códigos 11 y 12) en idiomas que no tengan paquete offline descargado en el teléfono.
  - Temporizadores de silencio adaptados a `1500ms` (`completeSilenceLengthMillis`) y `1200ms` (`possiblyCompleteSilenceLengthMillis`) para evitar cortes durante pausas naturales.
  - `SttProvider.ANDROID`: Soporte nativo para Google Speech y On-Device Speech Recognizer en Android (`isNative = true`). En `ChatActivity`, fallback automático de `sttLauncher` hacia `AndroidSpeechRecognizer` en proceso si no existe actividad externa de reconocimiento.
  - `AudioOptimizer`: `SILENCE_THRESHOLD_SHORT = 180` y margen de seguridad de 3200 muestras (200ms) para proteger fonemas suaves en español sin truncamiento destructivo.
  - `OpenAiTranscriptionClient`: Enriquecimiento del prompt contextual en español para transcripciones Whisper orientadas a clima, consultas y comandos.
  - **Eliminación de Latencia en Transcripción**: `AiConversation.onTranscript()` despacha `askAi(cleanText)` de manera paralela e inmediata sin demoras de subtítulos animados (`CAPTION_WORD_MS = 70L`).
  - **Supresión de Avisos Residuales en Inglés**: `InboundRouter` suprime advertencias del firmware Flyme XR (`"Just a moment, please"` y `domain_hint`) disparadas por timeouts obsoletos.
  - En la UI (`ChatActivity` y `ChatSidebarBottomSheet`), `EXTRA_LANGUAGE` pasa el código BCP-47 como String (`Prefs.userLocale(context).toLanguageTag()`) cumpliendo estrictamente el contrato de `RecognizerIntent`.

### 6.1 Detección de Actividad de Voz (VAD) Adaptativa y Control de Latencia (`AiConversation`)
- **Umbral Dinámico Post-Habla**:
  - Mientras el usuario habla, `AiConversation` monitorea la energía RMS pico (`peakEnergy`).
  - Una vez activada la detección de voz (`speechStarted == true`), el umbral se calcula dinámicamente como `dynamicSpeechThreshold = max(speechThreshold, peakEnergy * 0.22)`.
  - Cuando el usuario finaliza su pregunta o comando, el nivel de audio desciende al piso de ruido ambiente del micrófono (~75-95 RMS), el cual queda estrictamente por debajo del umbral dinámico, clasificándolo de inmediato como silencio.
- **Watchdog Periódico de Silencio**:
  - Un ejecutor en el hilo principal (`silenceWatchdog`) inspecciona el flujo cada 200ms. Si transcurren `SILENCE_HOLD_MS = 1200ms` sin energía que supere el umbral dinámico, detiene la captura y transfiere el audio al motor STT.
  - Previene que las consultas cortas alcancen el límite forzado de 20 segundos (`utteranceCap`), reduciendo la latencia de respuesta de 20s a ~2.5s y ahorrando ciclos de CPU y decodificación Opus.

---

## 7. Persistencia y Almacenamiento

### 7.0 Backup y Restauración v2 (`core/BackupManager`, `core/backup/BackupArchive`, `core/backup/PreferencesCodec`)
- **Archivo**: `myvu-backup-yyyyMMdd-HHmmss.zip`. Se guarda en `getExternalFilesDir("backups")` (se conservan los 5 más recientes) y se copia a `Download/MYVU/`. Google Drive sigue usando `/myvu/backup/data.zip`.
- **Contenido**: `manifest.json` (`format_version: 2`, versión de app y de DB, conteos, SHA-256 por entrada), `database.db`, `myvu_chat.db`, `preferences.json` (con tipos) y `media/<carpeta-origen>/<archivo>`.
- **Seguridad**: `PreferencesCodec` excluye las claves con `token`, `secret`, `api_key`, `password` o `credential` (por ejemplo, los tokens OAuth de Drive). Las claves de IA viven en `SecurePrefs` (Keystore) y no se respaldan. `BackupArchive.extract` bloquea Zip Slip (verifica el separador) y limita a 10 000 entradas y 2 GiB.
- **Creación**: hace `wal_checkpoint(TRUNCATE)` leyendo el cursor (los cursores son lazy) y escribe en streaming a un `.partial` que luego renombra.
- **Restauración**:
  1. Valida el manifiesto, los checksums y `db_version` ≤ la actual antes de tocar los datos.
  2. Reemplaza `myvu_client.db`, fusiona las preferencias y devuelve los medios a su carpeta de origen.
  3. Al final copia las tablas Room en una sola transacción sobre la conexión abierta (Room no se cierra).
  4. Si algo falla, revierte `myvu_client.db` y las preferencias.
  5. Al terminar pide reiniciar la app (`requiresRestart`).
- Los respaldos v1 (sin `format_version`) se siguen restaurando.


- **Room Database (`AppDatabase`)**:
  - `NoteEntity` y `ReminderEntity` con soporte para índices de texto y timestamps de activación.
  - `BluetoothDeviceEntity`: tabla de dispositivos emparejados y conectados con columnas dedicadas para tipo (`BluetoothDeviceType`), gestos de toques (`tap1Action`, `tap2Action`, `tap3Action`, `longPressAction`), gestos táctiles de patillas AR (`swipeForwardAction`, `swipeBackwardAction`), botón físico de montura (`actionButtonAction`), brillo HUD (`hudBrightness`), TTS y autolectura.
  - `NoteRepository` y `ReminderRepository` como fuentes de verdad para la UI y el motor de sincronización.
  - `BluetoothDeviceDao` / `BluetoothDeviceManager` para reactividad con `Flow` en toda la aplicación.
- **AlarmManager**:
  - Alarmas exactas (`SCHEDULE_EXACT_ALARM`) para activar recordatorios que se proyectan directamente en el HUD cuando expira el temporizador.

---

## 7.1 Catálogo Unificado de Acciones y Configuración por Dispositivo

Para garantizar desacoplamiento entre las capacidades físicas de cada periférico y la lógica de ejecución del agente inteligente:
- **`CommonDeviceActions` (`com.myvu.client.data.CommonDeviceActions`)**:
  - Catálogo centralizado con paridad 1:1 respecto a `GestureAction` (17 acciones transversales + `LAUNCH_APP`: `NONE`, `MEDIA_PLAY_PAUSE`, `MEDIA_NEXT`, `MEDIA_PREV`, `LAUNCH_GEMINI`, `LAUNCH_GEMINI_LIVE`, `LAUNCH_PHONE_ASSISTANT`, `LAUNCH_LOCAL_AI`, `CREATE_AI_NOTE`, `READ_UNREAD_NOTIFICATIONS`, `DAILY_BRIEFING`, `WEATHER_SYNC`, `ZEN_MODE`, `TOGGLE_MIRROR`, `OPEN_TELEPROMPTER`, `HUD_DASHBOARD`, `LAUNCH_APP`).
  - Utilidades integradas de normalización y alias (`resolveActionId`, `getLabels()`, `getIndexForAction()`) garantizando compatibilidad bidireccional entre `GlassesSettingsViewModel` y `HeadphoneSettingsViewModel`.
- **Interfaces Propias por Dispositivo**:
  - **Gafas AR (`GlassesSettingsActivity`)**: Control total y granular del hardware de las gafas inteligentes con persistencia dual en Room (`BluetoothDeviceEntity`) y `GlassesConfig`/`Prefs`:
    - Carga bidireccional y robusta: enlace reactivo con la entidad de base de datos (`currentDevice = dev`) y fallback seguro por MAC o tipo `GLASSES`.
    - Normalización de acciones en `CommonDeviceActions`: resolución de sinónimos y alias heredados (`"phone_assistant"`, `"ai_assistant"`, `"gemini_live"`) a enums tipados, garantizando fidelidad de spinners.
    - Sincronización en vivo de brillo HUD (niveles de hardware 1 a 5 con emisión directa de `SystemSettings.setBrightness(level)` y persistencia en `GlassesConfig` y Room DB).
    - Volumen de altavoces (0..15), Posición Standby de la pantalla (Centro, Superior, Inferior, Lateral 0..3), Tiempo de pantalla activa (3..60s), y Duración de notificaciones en el HUD (1..30s).
    - Modo de respuesta de IA propio (Solo voz, Solo pantalla HUD, Voz y HUD).
    - Gestión de escucha continua (`swContinuousDialogue`), palabra de activación / Wake word (`swVoiceWakeup`) y enrutamiento SCO para Gemini (`swForceGeminiSco`).
    - Despacho inmediato en caliente a `MyvuService.activeConnection()` de brillo, volumen, standby, screen timeout, música/toques y configuración del asistente de IA.
    - Personalización de patillas táctiles ("patas": tap, double tap, triple tap, swipe forward, swipe backward, long press), botón de acción de montura y acceso directo a Trackpad virtual.
  - **Auriculares y Periféricos Genéricos (`HeadphoneSettingsActivity` / `HeadphoneSettingsViewModel`)**: Personalización de 1, 2 y 3 toques y pulsación larga con paridad total del catálogo. `DeviceRules.configureTarget(GENERIC)` enruta también dispositivos `GENERIC` a esta pantalla; `load(null)` replica la prioridad de `HeadphoneGestureManager` (conectado `isPrimary` no-gafas -> `HEADPHONES` -> `GENERIC`), `save()` normaliza los IDs de gesto y preserva el `deviceType` original sin reclasificar `GENERIC` ni sobrescribir `SMART_GLASSES`, y la barra superior muestra dinámicamente `state.name`. A su vez, `BluetoothDeviceDao` ordena consultas por `isPrimary DESC, lastConnectedTime DESC`, `BluetoothDeviceManager` migra/limpia el placeholder `MYVU-GLASSES-01` al aparecer una MAC real y `DevicesViewModel`/`GlassPanelViewModel` priorizan `isConnected && isPrimary` sin prellenar MACs ficticias.
  - **Ajustes Generales Centralizados (`SettingsActivity`)**: Los modelos de IA, STT, TTS, clima, perfiles de usuario, registros de log y copias de seguridad en la nube se conservan centralizados en `SettingsActivity`, habiéndose eliminado de ella todos los parámetros que pertenecen al hardware exclusivo de las gafas.

## 7.2 Manejo de Insets, Ciclo de Vida de Temas y Robustez de UI

- **Ciclo de Vida Dinámico DayNight (`values` / `values-night`)**:
  - Las actividades no declaran `uiMode` en `android:configChanges`. Esto permite que el sistema Android gestione nativamente la recreación de contextos y la reinflación limpia de recursos semánticos ante llamadas a `AppCompatDelegate.setDefaultNightMode()`.
  - Transición inmediata forzada con `recreate()` en selectores de usuario para feedback sin latencia.
- **Controlador Adaptativo Edge-to-Edge (`EdgeToEdgeHelper`)**:
  - Aplica insets del sistema (`WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()`) de forma diferenciada:
    - Inset superior (`insets.top`) como padding en cabeceras para librar la barra de estado y cámaras perforadas/notches sin aplastar títulos ni controles (`minHeight="56dp"` con `layout_height="wrap_content"`).
    - Inset inferior (`insets.bottom`) aplicado dinámicamente como margen a elementos flotantes (`bottomBar`, como el cluster FAB en `NotesActivity`), garantizando separación segura sobre la píldora o barra de navegación de Android.
    - Padding inferior seguro para listas de desplazamiento (`scrollContent` o colecciones `scrollContents`), permitiendo que `rvActivityLogs`, `rvNotes` y `rvReminders` hagan scroll completo sin que los últimos elementos queden ocultos tras los controles del sistema.
    - Inset inferior (`insets.bottom`) como padding a la barra de navegación activa más inferior (`navTabBar` / `cupertinoTabBar`), elevando los elementos interactivos por encima de la barra de gestos de Android.
    - Sincronización del contraste de iconos del sistema (`isAppearanceLightStatusBars` e `isAppearanceLightNavigationBars`) según `Prefs.themeMode()`.
- **Blindaje contra Recortes en MaterialButton y Componentes M3**:
  - Erradicación del desplazamiento por padding interno default de Material 3 mediante `android:insetTop="0dp"`, `android:insetBottom="0dp"`, `android:minHeight="0dp"` y `android:gravity="center"` en botones tipo píldora, asegurando textos e iconos nítidos e intactos.

---

## 8. Gestión del Ciclo de Vida, Desconexión y Ahorro de Batería

- **Desconexión Total Unificada (`TotalDisconnectHelper`)**:
  - Al presionar **Desconexión Total** en el Dashboard, Drawer o BottomSheet de Dispositivos, se activa `TotalDisconnectHelper.performTotalDisconnect()`:
    - Se fija `Prefs.setAutoReconnectEnabled(context, false)`, evitando cualquier reintento automático.
    - Se invoca `ServiceWatchdogReceiver.cancelWatchdog(context)` para cancelar el trabajo periódico en `WorkManager` y alarmas previas.
    - Se detiene cualquier escaneo pasivo BLE pendiente (`PassiveBleScanReceiver.stop`).
    - Se libera de inmediato cualquier canal de audio Bluetooth SCO (`TouchGestureManager.releaseBluetoothSco(context)`).
    - Se inactivan los sensores de hardware (`HealthService.getInstance(context).unregisterHardwareSensor()`).
    - Se marcan todos los periféricos en Room DB como desconectados (`BluetoothDeviceDao.markAllDisconnected()`, `BluetoothDeviceManager.markAllDevicesDisconnected()`).
    - Se envía `ACTION_STOP` a `MyvuService`, liberando `MediaSession`, retirando la notificación persistente de primer plano y finalizando el servicio (`stopSelf()`).
    - `ConnectionManager.stop()` desactiva todos los temporizadores de reintento (`cancelReconnect()`), libera GATT (`ble.close()`), RFCOMM, sincronización de clima y navegación, fijando el estado en `IDLE`.
- **Prevención de Bucle de Conexión/Desconexión en Gafas**:
  - `ConnectionManager` suprime el reenvío de los 27 paquetes de `InitBurst` en el relay RFCOMM si la sesión BLE ya los ejecutó (`bleSession.ready`), evitando que el launcher de Flyme XR se reinicie, encienda la pantalla innecesariamente y cause desconexiones cíclicas en reposo.
  - Sincronización única de perfiles de audio clásico (`HFP + A2DP`), impidiendo renegociaciones cíclicas de Bluetooth.
- **Protección contra Reactivaciones Fantasma**:
  - `ServiceKeepAliveHelper.ensureServiceRunning`: aborta de inmediato si `autoReconnectEnabled` es false.
  - `ServiceWatchdogReceiver`: cancela la tarea periódica en `WorkManager` y omite cualquier acción si `autoReconnectEnabled` es false.
  - `BootReceiver`: no exportado, limitado a `BOOT_COMPLETED` / `MY_PACKAGE_REPLACED` y solo arranca si `autoReconnectEnabled` está activo.
  - `ConnectionManager`: en `onDisconnected()` y `fail()`, comprueba `userStopped` para no cambiar a `FAILED` ni programar reintentos en bucle cuando el usuario detuvo la conexión.
- **Optimización Integral de Batería y Recursos (Gafas y Teléfono)**:
  - **Diálogo Continuo / Escucha Activa Per-Dispositivo (`activeListeningEnabled` / `isContinuousDialogueEnable`)**: Deshabilitado por defecto (`activeListeningEnabled = false`) para todos los dispositivos en `BluetoothDeviceEntity`. En el firmware FlymeAR de las gafas y en auriculares Bluetooth, este flag mantenía el DSP de audio y el circuito de micrófono en escucha continua, causando drenajes acelerados de ~16.5% por hora. Ahora cada dispositivo (gafas en `GlassesSettingsActivity` y auriculares en `HeadphoneSettingsActivity`) cuenta con un interruptor individual e independiente, evaluado dinámicamente por `BluetoothDeviceManager.isActiveListeningEnabled()` antes de enviarse al hardware o activarse en el motor de conversación.
  - **Activación por Voz / Wake Word (`isLowPowerWakeupEnable`)**: Deshabilitado por defecto (`voice_wakeup_enabled = false`).
  - **Filtro Estricto en `InitBurst`**: `InitBurst.load()` descarta tramas con `com.upuphone.ai.assistant` e `isContinuousDialogueEnable` de `captured_init.txt`, impidiendo que reconexiones del relay RFCOMM sobreescriban los ajustes de bajo consumo.
  - **Caché Inteligente de Batería**: Las gafas reportan telemetría espontánea vía `sync_glass_battery_info`. `ConnectionManager.queryBatteryInfo()` evita emitir `get_device_info` si la batería ya es conocida y tiene menos de 15 minutos, suprimiendo despertares del procesador de las gafas.
  - **Heartbeat BLE Adaptativo con Coalescencia**: `BleHeartbeat` opera a 20s en reposo (en lugar de 10s ciegos) y pospone el pulso ante tráfico real en los canales internos/externos de `BleTransport`.
  - **Sensores de Salud de Bajo Consumo (`HealthService`)**: Uso de `SENSOR_DELAY_NORMAL` con batching de hardware de 120 segundos (`maxReportLatencyUs = 120_000_000`) y supresión de `STEP_DETECTOR` redundante cuando `STEP_COUNTER` está disponible, permitiendo al SoC del celular entrar en reposo profundo (*deep sleep*).
  - **Watchdog Compatible con Doze vía WorkManager**: `ServiceWatchdogReceiver` usa `PeriodicWorkRequest` (15 min) respaldado por `WorkManager` en vez de `AlarmManager.set()`, manteniendo el servicio vivo solo si `autoReconnectEnabled` es true y la conexión sigue caída.
  - **Backoff Exponencial en Reconexión RFCOMM (`RelaySupervisor`)**: Evita tormentas de reintentos consecutivos tras desconexiones de socket SPP, permitiendo a la pila Bluetooth de las gafas reciclarse limpiamente.
  - **Sincronización Dinámica en Caliente**: Modificaciones en `GlassesSettingsActivity` despachan en tiempo real `AiProtocol.assistantConfig()` a las gafas sin reiniciar el enlace Bluetooth.
  - **Temporizador de Seguridad de Audio Bluetooth SCO (Gemini Live)**: `TouchGestureManager` impone un watchdog estricto de 5 minutos a los canales continuos de audio SCO, previniendo drenaje permanente de batería en auriculares, gafas y SoC si el usuario olvida la sesión activa.
  - **Liberación Inmediata de SCO en Eventos del Sistema**: Audio SCO se desconecta limpiamente en `ConnectionManager.teardown()`, `ConnectionManager.stop()` y `LockScreenHelper.lockDevice()`.
  - **Receptor de Pantalla Apagada (`Intent.ACTION_SCREEN_OFF`)**: `MyvuService` escucha el bloqueo o apagado de la pantalla del celular para abortar escaneos de búsqueda Bluetooth y forzar la liberación de audio SCO, permitiendo a los procesadores Bluetooth entrar en reposo profundo.
  - **Auto-Cancelación de Búsqueda Bluetooth (`BluetoothDeviceManager`)**: `startScanning()` cuenta con un temporizador automático de seguridad de 10 segundos (`SCAN_TIMEOUT_MS = 10000L`), evita registros duplicados de proxies HFP/A2DP (`a2dpBindingInFlight`/`headsetBindingInFlight`) y detiene el discovery clásico/BLE al iniciar un `Clean Switch` o al salir de UI.
  - **Apagado Limpio de Hilos en Segundo Plano**: `WeatherSync.stop()` invoca `net.shutdownNow()`, asegurando que no queden ejecutores huérfanos consumiendo memoria o ciclos de CPU.

---

## 9. Entorno de Compilación y Toolchain

- **JDK**: 21+ (el script `build.sh` busca `MYVU_JDK`, `JAVA_HOME`, `/opt/jdk-25`, `~/.jdks/*`, `/usr/lib/jvm/default`). `gradle.properties` ya no fija `org.gradle.java.home`; `build.sh` pasa `-Dorg.gradle.java.home`.
- **Gradle** 9.9.2, **AGP** 9.5.2 (Kotlin integrado: no se aplica `kotlin-android`), **Kotlin** 2.4.21, **KSP** 2.3.14, plugin `kotlin-compose`.
- **SDK**: `compileSdk 37`, `targetSdk 36` (Android 16), `minSdk 26`. Las dependencias AndroidX/Compose actuales exigen compilar contra 37.0; Compose BOM 2026.08.00.
- **buildTypes**: `debug` (`applicationIdSuffix .debug`, `BuildConfig.DEBUG`, trazas `LogBus.trace`, CA de usuario permitidas) y `release` (R8 + `shrinkResources`, firma con `keystore.properties`).
- **Lint**: `lint-baseline.xml` congela la deuda previa; solo fallan los problemas nuevos.
- **Compatibilidad Android (D8 / Desugar)**: `JavaVersion.VERSION_21`.

### Script de build
`./build.sh [debug|release|both] [--clean] [--test]` (delega en `scripts/build-apk.sh`). Verifica alineación de páginas 16 KB mediante `zipalign -c -P 16 4` y deja los APK en `dist/` con `SHA256SUMS`. Sin `keystore.properties` el release sale sin firmar (`*-unsigned.apk`).

---

## 10. Asistente Cotidiano, Automatizaciones y Segundo Cerebro (`com.myvu.client.ai`)

Para delegación y automatización cotidiana con mínima fricción cognitiva:

### 10.1 Daily Briefing Ejecutivo (`DailyBriefingService`)
- Síntesis verbal (TTS) y proyección visual HUD en <5ms sin invocar modelos LLM:
  - Saludo adaptado según la hora del día.
  - Clima meteorológico local inmediato (`WeatherSync.lastSummary`).
  - Próximos compromisos y reuniones del día (`CalendarService.getEvents`).
  - Conteo y detalles prioritarios de tareas pendientes (`TodoRepository`).
  - Avisos y mensajes VIP no leídos (`MirrorNotificationListener`).
  - Nivel de batería actual de las gafas AR.

### 10.2 Modos Contextuales y Macros de Rutina (`RoutineManager`)
- Conmutación orquestada del estado del sistema con una sola orden vocal:
  - **Modo Reunión**: `SystemSettings.setZenMode(true)` en gafas, celular en `RINGER_MODE_VIBRATE`. Desactivación restaura `ZenMode(false)` y `RINGER_MODE_NORMAL`.
  - **Modo Conducción**: Brillo de display al máximo (`setBrightness(3)`), audio manos libres preparado.
  - **Modo Gimnasio**: Conteo de pasos y métricas de salud (`HealthService`), feedback en audio/HUD.
  - **Modo Noche**: Brillo mínimo de pantalla (`setBrightness(1)`), celular en silencio absoluto (`RINGER_MODE_SILENT`), reporte preventivo de carga de batería.

### 10.3 Memoria Espacial y Parking (`SpatialMemoryManager`)
- Registro de coordenadas de estacionamiento con timestamp y nota en `Prefs`.
- Consulta con cálculo síncrono de distancia (metros/kilómetros) y rumbo cardinal de navegación (`bearingToCardinal`: Norte, Noreste, etc.) utilizando `LocationManager` y `FusedLocationProviderClient`.

### 10.4 Listas de Compras y Checklists Manos Libres
- Fast-paths en `VoiceActionRouter` para agregar productos (`createTodo(title, listName = "Compras")`), consultar pendientes y tachar ítems comprados (`markCompletedByTitle`) en Room SQLite sin interacción visual.

### 10.5 Despacho Rápido de Ubicación GPS
- Obtención inmediata de coordenadas del usuario y generación de URL de Google Maps despachada por WhatsApp o Telegram mediante `PhoneActionExecutor.sendLocationToContact(contact, app)` con encendido de pantalla asistido (`LockScreenHelper.wakeUpScreen`).

### 10.6 Resolución Priorizada de Contactos y Fallback Semántico (`ContactHelper`)
- **Regla Crítica de Seguridad para Consultas Compuestas (Protección Nombre de Pila)**:
  - En consultas de voz de múltiples palabras (ej: `"Matias Castro"`), el primer token ($Q_0$) representa el nombre de pila.
  - Si ningún token del contacto coincide con el primer token solicitado (mediante coincidencia exacta, prefijo, alias semántico o distancia Levenshtein $\le 1$), el candidato recibe un puntaje estricto de **0** y queda descartado de inmediato.
  - Esto evita de raíz que contactos no solicitados que únicamente comparten el apellido (ej: `"Denis Castro"`) sean seleccionados indebidamente para enviar mensajes o realizar llamadas.
- **Jerarquía de Búsqueda Secuencial (Fase 1 - Prioridad Máxima)**:
  - **Tier 1 (Exacto - 3000 pts)**: Coincidencia textual idéntica tras normalización diacrítica y remoción de signos de puntuación.
  - **Tier 2 (Prefijo Continuo - 2000+ pts)**: Contactos que inician exactamente con la frase buscada (ej: `"Matias Castro Hijo"`).
  - **Tier 3 (Alineación Secuencial Estricta - 1200 a 1600 pts)**: Todos los tokens pedidos coinciden en orden secuencial estrictamente ascendente ($Q_0 \rightarrow Q_1 \rightarrow \dots$) dentro de los tokens del contacto.
- **Fallback Semántico y Desordenado (Fase 2 - Solo si Fase 1 no halla coincidencia)**:
  - **Alias y Diminutivos en Español (`SPANISH_NICKNAMES`)**: Mapeo semántico bidireccional (`"mati"` $\leftrightarrow$ `"matias"`, `"dani"` $\leftrightarrow$ `"daniel"`/`"daniela"`, `"sebas"` $\leftrightarrow$ `"sebastian"`, `"santi"` $\leftrightarrow$ `"santiago"`, `"juanca"` $\leftrightarrow$ `"juan carlos"`, `"pipe"` $\leftrightarrow$ `"felipe"`, `"pacho"` $\leftrightarrow$ `"francisco"`, etc.).
  - **Parentescos y Relaciones Familiares (`KINSHIP_ALIASES`)**: Mapeo semántico (`"papa"` $\leftrightarrow$ `"padre"`, `"mama"` $\leftrightarrow$ `"madre"`, `"hijo"`, `"esposa"`, etc.).
  - **Tokens Desordenados con Cobertura Total (850+ pts)**: Consultas con orden invertido (ej: `"Castro Matias"` para `"Matias Castro"`).
  - **Consultas Monotoken**: Permite la búsqueda legítima por apellido exclusivo (ej: `"Castro"`) con puntajes $\ge 400$.
- **Umbral de Calificación Seguro**:
  - Calificación mínima fijada en $\ge 150$ puntos para evitar emparejamientos por ruido fonético en `findBestContactMatch`, `extractRecipientAndMessage`, `resolveWhatsAppChatDataId` y `resolveWhatsAppVoipDataId`.

---

## 11. Plataforma Universal de Agente IA para Dispositivos Bluetooth (`com.myvu.client.service` / `data` / `ui`)

La plataforma desacopla la inteligencia agéntica del hardware específico de las gafas AR, convirtiendo la aplicación en un Agente IA Universal para cualquier dispositivo Bluetooth:

### 11.1 Clasificación, Pairing y Gestión de Dispositivos (`BluetoothDeviceManager`)
- **Heurística de Clasificación Dinámica**:
  - `SMART_GLASSES`: Reconoce gafas por nombre de dispositivo (`myvu`, `starry`, `smart glasses`, `ray-ban meta`, `inmo`, `rokid`, `xreal`) o coincidencia con la MAC configurada en `Prefs.targetMac`.
  - `HEADPHONES`: Reconoce audífonos TWS, de diadema o in-ear por nombre (`airpods`, `buds`, `freebuds`, `earbuds`, `headphone`, `headset`, `wh-1000xm`, `wf-1000xm`, `bose`, `jbl`, `sony`, etc.) o por la clase Bluetooth del dispositivo (`AudioVideoWearableHeadset`, `AudioVideoHeadphones`, `AudioVideoHandsfree`).
  - `GENERIC`: Dispositivos periféricos o wearables genéricos.
- **Sincronización, Escaneo y Emparejamiento en Vivo (Pairing)**:
  - Sincroniza automáticamente los dispositivos emparejados en el sistema Android y escucha eventos de conexión (`ACTION_ACL_CONNECTED` / `ACTION_ACL_DISCONNECTED`), descubrimiento (`ACTION_FOUND`) y estado de vínculo (`ACTION_BOND_STATE_CHANGED`).
  - Separa en tiempo real los dispositivos vinculados (`getAllDevicesFlow()`) de los dispositivos cercanos no vinculados (`unbondedDiscoveredDevices`).
  - Soporte directo de emparejamiento desde la UI mediante `pairDevice(mac)` (`createBond()`) y olvido con `unpairDevice(mac)`.
- **Dispositivo Principal (Primary Device)**:
  - Soporte de designación de un Dispositivo Principal (`isPrimary: Boolean`) persistido en Room DB (v6) y `Prefs.primaryDeviceMac`.
  - El dispositivo principal tiene prioridad automática de reconexión y es el target predeterminado del sistema cuando se conecta sin especificar MAC.
- **Protocolo Clean Switch (Desconexión Limpia y Deshabilitación de Servicios)**:
  - Implementado en `connectDeviceWithCleanSwitch(targetDevice)`:
    1. Si hay un dispositivo conectado y es diferente al seleccionado, se procede a su desconexión proactiva antes de enlazar el nuevo.
    2. Se liberan y cancelan los servicios en ejecución del dispositivo anterior:
       - Si eran gafas: `ConnectionManager.disconnectForSwitch()` (cierre de socket RFCOMM, sesión BLE, teleprompter, HUD, navegación, sincronización de clima y turnos de IA en vuelo).
       - Si eran auriculares: `AudioProfiles.disconnect()` (desconexión de proxies HFP/A2DP vía reflexión) y liberación de canales Bluetooth SCO (`TouchGestureManager.releaseBluetoothSco()`).
    3. Se actualiza el estado en Room DB marcando el anterior como desconectado.
    4. Se aguarda una ventana de estabilización (250ms) para que el controlador Bluetooth de Android libere el radio HCI.
    5. Se conecta el nuevo dispositivo según su canal principal (gafas con Starry BLE/RFCOMM o auriculares con A2DP/HFP y lectura TTS de notificaciones).

### 11.2 Gestos de Auriculares y Retroalimentación por Voz (`HeadphoneGestureManager` & `TextToSpeechHelper`)
- **Evaluador de Gestos en Botones Multimedia (`MyvuService` + `HeadphoneGestureManager`)**:
  - `MyvuService.onMediaButtonEvent()` enruta todas las teclas multimedia y de asistente (`KEYCODE_HEADSETHOOK`, `KEYCODE_MEDIA_PLAY_PAUSE`, `KEYCODE_MEDIA_NEXT`, `KEYCODE_MEDIA_PREVIOUS`, `KEYCODE_MEDIA_FAST_FORWARD`, `KEYCODE_MEDIA_REWIND`, `KEYCODE_VOICE_ASSIST`) hacia `HeadphoneGestureManager` cuando las gafas no están `READY` o cuando `BluetoothDeviceManager.isPrimaryDeviceHeadphones()` es verdadero (`deviceType != SMART_GLASSES`), además de ignorar el placeholder `MYVU-GLASSES-01` en `onStartCommand`.
  - `HeadphoneGestureManager.getActiveHeadphone()` resuelve en orden estricto: conectado `isPrimary` (no gafas) -> conectado `HEADPHONES` -> conectado `GENERIC` -> desconectado `isPrimary`/`HEADPHONES`/`GENERIC`.
  - Diferencia con precisión **1 Toque**, **2 Toques**, **3 Toques** y **Pulsación Larga** (además de `FAST_FORWARD`/`REWIND` y `STEP_FORWARD`/`STEP_BACKWARD`) sobre el catálogo completo de 17 acciones (`LAUNCH_GEMINI`, `LAUNCH_GEMINI_LIVE`, `LAUNCH_PHONE_ASSISTANT`, `LAUNCH_LOCAL_AI`, `CREATE_AI_NOTE`, `READ_UNREAD_NOTIFICATIONS`, `DAILY_BRIEFING`, `WEATHER_SYNC`, `ZEN_MODE`, `TOGGLE_MIRROR`, `OPEN_TELEPROMPTER`, `HUD_DASHBOARD`, `LAUNCH_APP` y controles multimedia), validando aislamiento de `Application` en `getInstance(context)`.
- **Retroalimentación Auditiva (TTS) y Auto-Inicialización Resiliente**:
  - `TextToSpeechHelper`: Motor nativo TTS con localización configurable (`Prefs.userLocale`) que sintetiza confirmaciones, lecturas y respuestas habladas hacia el canal de audio del auricular o altavoz activo.
  - Cuenta con sobrecarga `speak(text, queueMode, context)` con soporte de auto-inicialización en caliente si el motor aún no había sido instanciado, encolado de elocuciones pendientes (`pendingUtterances`) y método `isReady(): Boolean`.
- **Manejo Universal de Notificaciones por Dispositivo (`DeviceNotificationMode`)**:
  - Cada dispositivo Bluetooth (gafas, auriculares, wearables) puede configurarse en cualquiera de los 4 modos de entrega:
    - **Visual y Sonora (`BOTH`)**: Proyecta en el visor HUD de las gafas (si están disponibles/conectadas) y sintetiza por voz en auriculares.
    - **Solo Visual (`VISUAL_ONLY`)**: Proyecta en el HUD de las gafas de forma silenciosa sin lectura de voz.
    - **Solo Sonora (`AUDIO_ONLY`)**: Lee por voz en el auricular o altavoz sin proyectar en el HUD.
    - **Desactivadas (`NONE`)**: Silencia las alertas para el dispositivo.
  - Enrutamiento inteligente desacoplado en `MirrorNotificationListener`: si cualquier dispositivo activo tiene solicitado modo visual y las gafas están conectadas, envía la trama al HUD; si cualquier dispositivo activo tiene solicitado modo sonoro, sintetiza la notificación por TTS.
  - Botones de prueba integrados en `GlassesSettingsActivity` (`btnTestGlassesNotification`), `HeadphoneSettingsActivity` (`btnTestNotification` y `btnTestVoice`) y `ConnectActivity` (`btnNotify`) para validar en caliente la recepción en el HUD y/o el auricular.

### 11.3 UI Centralizada en Chat y Panel de Dispositivos (`ChatActivity`, `ConnectActivity` & `DeviceManagementBottomSheet`)
- **Chat como Pantalla Principal (`MAIN`/`LAUNCHER`)**:
  - La actividad principal de la aplicación es `HomeActivity` en Compose, con acceso directo a `ChatActivity` desde la pestaña Agente y widgets de acceso rápido.
- **Gestión Multi-Dispositivo y Selector en Hero Dashboard**:
  - `cardSelectedDevice` en `ConnectActivity` (`GlassPanelContent`): Muestra el nombre, tipo, badge de principal y estado de conexión en tiempo real, más tarjetas de error con acción **Reintentar**.
  - `DeviceManagementBottomSheet`:
    - Lista de dispositivos vinculados con distintivo visual `★ PRINCIPAL`, botones de conexión con protocolo Clean Switch y menú emergente para fijar como principal, configurar o desvincular.
    - Sección reactiva de dispositivos descubiertos cercanos para emparejamiento directo en un toque.
    - Acceso directo a configuraciones según categoría (gafas vs auriculares).
    - Muestra en tiempo real el porcentaje de batería y el modo de notificación configurado (`HUD + TTS`, `HUD`, `TTS`, `Mudo`).

### 11.4 Telemetría y Monitoreo de Batería en Tiempo Real (`BluetoothDeviceManager`, `InboundRouter`, Room DB)
- **Captura Multi-Canal de Nivel de Batería**:
  1. **Telemetría de Gafas Inteligentes (`InboundRouter` + `ConnectionManager`)**:
     - `InboundRouter.checkBatteryUpdate`: Captura telemetría de batería en tramas JSON de las gafas (`get_device_info`, `device_info`, `sync_glass_battery_info`, `get_air_glass_info`) extrayendo campos de nivel (`battery`, `capacity`) en rango `0..100%`.
     - `ConnectionManager.updateGlassesBattery`: Propaga el nivel en vivo a `BluetoothDeviceManager.updateGlassesBatteryLevel(target, battery)`, persistiendo el dato en la entidad Room de las gafas y actualizando el `activeDevice` Flow.
  2. **Subsistema Bluetooth del Sistema Operativo Android (`BluetoothDeviceManager`)**:
     - **Receptor de Broadcasts OS**: Escucha `android.bluetooth.device.action.BATTERY_LEVEL_CHANGED` y extrae el entero `EXTRA_BATTERY_LEVEL`.
     - **Comandos AT Manos Libres HFP (`+IPHONEACCEV`)**: Escucha `android.bluetooth.headset.action.VENDOR_SPECIFIC_HEADSET_EVENT` y procesa los argumentos de batería estándar de Apple HFP (`parseAppleBatteryArgs`) en escala 0-9 para auriculares Bluetooth convencionales y TWS.
     - **Reflexión de API Oculta Android**: Invoca `device.getBatteryLevel()` al emparejar, conectar o refrescar (`refreshAllDeviceBatteries()`), sincronizando inmediatamente con la base de datos Room.
  3. **Visualización Reactiva en la UI**:
     - Los widgets de `ChatActivity`, `GlassesSettingsActivity`, `HeadphoneSettingsActivity` y `DeviceManagementBottomSheet` observan directamente los datos de Room / StateFlow, eliminando por completo porcentajes simulados o valores ficticios hardcodeados.

### 11.5 Interfaz Compose del Chat y Navegación Unificada (`ChatActivity` & `HomeActivity`)
- **TopBar Vectorial Unificada (`ChatActivity`)**:
  - Se eliminó el `DrawerLayout` y menú lateral redundante; la cabecera Compose (`MyvuTopBar`) muestra título, estado del proveedor IA activo, píldora de dispositivo conectado (`StatusPill` -> `DevicesActivity`) y acceso directo a Ajustes / Skills.
- **Barra Horizontal de Skills Rápidas (`FilterChip`)**:
  - Acceso de 1 toque para insertar o disparar habilidades frecuentes y catálogo completo mediante diálogo filtrable, acompañado de entrada de texto con envío por Enter, dictado STT e imagen adjunta.

### 11.6 Desconexión Total, Control Maestro de Servicios y Garantía de IA Standalone
- **Interruptor Maestro de Servicios (`swMasterService` / `swSettingsMasterService`)**:
  - Controla globalmente la activación de servicios en segundo plano (`MyvuService`, escaneos continuos, watchdog WorkManager y reconexión automática).
  - Al desactivarse, ejecuta `TotalDisconnectHelper.performTotalDisconnect()` garantizando que la aplicación libere el 100% de la radio Bluetooth, canales SCO de audio y sensores de hardware para evitar cualquier drenaje innecesario de batería del móvil o los dispositivos.
  - Al activarse, reanuda la conectividad (`Prefs.setAutoReconnectEnabled(context, true)`) y reconecta los dispositivos activos.
- **Desconexión Total (`TotalDisconnectHelper`)**:
  - Desactiva de inmediato la reconexión automática (`Prefs.setAutoReconnectEnabled(context, false)`).
  - Cancela el trabajo periódico de guardia (`ServiceWatchdogReceiver.cancelWatchdog()`) y el escaneo pasivo BLE (`PassiveBleScanReceiver.stop()`).
  - Libera canales de audio Bluetooth SCO (`TouchGestureManager.releaseBluetoothSco()`).
  - Desregistra sensores de podómetro y salud del hardware (`HealthService.unregisterHardwareSensor()`).
  - Marca todos los dispositivos como desconectados en Room DB y detiene escaneos en curso (`BluetoothDeviceManager.markAllDevicesDisconnected()`).
  - Detiene el servicio en primer plano (`MyvuService` `ACTION_STOP` solo cuando `MyvuService.activeConnection() != null`; en frío invoca `context.stopService(...)` para no instanciar el FGS solo para detenerlo).
  - Accesible desde el Dashboard de Gafas (`ConnectActivity`), Ajustes Generales (`SettingsActivity`), el menú lateral de navegación (`ChatActivity`) y la hoja de gestión de dispositivos (`DeviceManagementBottomSheet`).
- **Garantía de IA 100% Standalone (Sin Dependencia de Hardware Bluetooth)**:
  - Todas las funcionalidades centrales de IA operan de forma autónoma directamente en el teléfono sin requerir gafas o audífonos conectados:
    - **Chat IA Aura (`ChatActivity`)**: Comunicación directa vía endpoints HTTP (OpenAI, Claude, Groq, NVIDIA NIM, Local/Ollama, Gemini). Accesible con botón directo en el Dashboard (`btnOpenAiChat`) y desde el menú lateral.
    - **Notas y Recordatorios IA (`NotesActivity`)**: Persistencia local en base de datos Room, procesamiento de texto y resúmenes sin hardware externo.
    - **Grabadora de Reuniones y Notas de Voz (`VoiceRecorderActivity`)**: Captura audio mediante el micrófono integrado del móvil y transcribe vía STT (Groq / Whisper / Local).
    - **Resumen del Día / Mi Día (`DailyBriefingService`)**: Recopila clima, agenda del calendario, tareas y notificaciones del sistema con omisión elegante de telemetría de gafas si no están presentes, y síntesis vocal mediante el TTS del teléfono (`TextToSpeechHelper`).

---

## 12. Sistema de Diseño Unificado Jetpack Compose (`MyvuTheme` & `MyvuComponents`)

### 12.1 Tokens Semánticos (`ui/theme/MyvuTheme.kt`)
- Esquema Material 3 Cupertino-aligned Light/Dark controlado por `Prefs.themeMode(context)` + `CompositionLocalProvider(LocalMyvuColors)` (`MyvuTheme.colors`):
  - `success` (`#34C759` / `#30D158`), `warning` (`#FF9500` / `#FF9F0A`), `info` (`#007AFF` / `#0A84FF`), `surfaceSubtle`, `cardBorder`, y contenedores semánticos (`successContainer`, `warningContainer`, `infoContainer`).
- Edge-to-Edge nativo en todas las Activities mediante `enableEdgeToEdge()` y `Scaffold` padding (se eliminó `EdgeToEdgeHelper.kt` tras completar la migración 100% Compose).

### 12.2 Librería Compartida (`ui/components/MyvuComponents.kt` & `SettingsComponents.kt`)
- **`MyvuTopBar`**: Barra superior uniforme con icono vectorial de retorno (`Icons.AutoMirrored.Filled.ArrowBack`), subtítulo opcional y acciones.
- **`MyvuSearchField`**: Campo de búsqueda unificado (`RoundedCornerShape(14.dp)`) con icono de lupa y botón rápido de limpieza.
- **`StatusPill`** y **`SeverityBadge`**: Píldoras compactas de estado/batería y badges cromáticos `ERROR` / `AVISO` / `INFO` / `DEBUG`.
- **`ActionBanner`**, **`ProgressBanner`**, **`EmptyStateCard`** y **`ConfirmDialog`**: Banners accionables para errores/crashes, progreso de micro-tareas IA, estados vacíos consistentes y diálogos destructivos (`destructive = true`).

---

## 13. Sistema de Registro de Actividad Unificado y Multidispositivo (`ActivityLogActivity` & `LogBus`)

### 13.1 Visión General y Topología de Observabilidad
El sistema de **Activity Log** provee observabilidad unificada y en tiempo real para todos los subsistemas del ecosistema de la aplicación: el hardware de las gafas inteligentes Meizu MYVU AR, los dispositivos Bluetooth periféricos (auriculares A2DP/HFP y dispositivos BLE), la capa de inteligencia artificial (agente Aura, Gemini, OpenAI, Claude, proveedores STT/TTS) y el entorno operativo móvil Android (servicios en segundo plano, persistencia Room y conectividad).

```mermaid
flowchart TD
    subgraph Sources ["Productores de Eventos (Event Sources)"]
        G["👓 Meizu MYVU AR<br/>(SPP/BLE, Touchpad, Key Events, HUD)"]
        B["🎧 Periféricos Bluetooth<br/>(A2DP, HFP, AT Commands, Battery)"]
        A["🤖 Agentes de IA & Voz<br/>(Aura, Gemini, OpenAI, Claude, Whisper, TTS)"]
        P["📱 Sistema Android & Core<br/>(Foreground Service, Room DB, Broadcasts)"]
    end

    subgraph Core ["Motor Central de Telemetría (LogBus.kt)"]
        Heuristics["Inferencia Semántica de Origen<br/>inferDeviceSource(msg, tag)"]
        Sequencer["Secuenciador & Generador de ID<br/>id: Long, timestamp: Long"]
        RingBuffer["Buffer Circular en Memoria<br/>(Capacidad: 2000 LogEntry)"]
        FlowEngine["Motor Reactivo de Emisión<br/>SharedFlow&lt;LogEntry&gt; + EntryListener"]
    end

    subgraph StorageExport ["Almacenamiento y Compartición"]
        CacheFile["Archivo Temporal en Caché<br/>cacheDir/myvu_activity_log.txt"]
        FileProv["FileProvider Seguro<br/>com.myvu.client.fileprovider"]
        ShareSheet["Android Intent.ACTION_SEND<br/>(Chooser con Permisos de Lectura)"]
    end

    subgraph UI ["Interfaz de Usuario Independiente"]
        Activity["ActivityLogActivity<br/>(Compose + ActivityLogViewModel)"]
        FilterEngine["Motor de Filtrado en Vivo<br/>(Source Chips, Error Toggle, Query Search)"]
        List["LazyColumn Compose<br/>(Badges de Dispositivo, Sintaxis Monospace)"]
    end

    G -->|log/glasses| Heuristics
    B -->|bluetooth| Heuristics
    A -->|ai| Heuristics
    P -->|phone| Heuristics

    Heuristics --> Sequencer
    Sequencer --> RingBuffer
    Sequencer --> FlowEngine

    FlowEngine -->|entryFlow.collect| Activity
    RingBuffer -->|LogBus.entries| Activity
    Activity --> FilterEngine
    FilterEngine --> List

    Activity -->|Exportar Logs| CacheFile
    CacheFile --> FileProv
    FileProv --> ShareSheet
```

---

### 13.2 Modelo de Datos y Contratos de Registro

#### 13.2.1 Clasificación de Dispositivos (`DeviceSource`)
```kotlin
enum class DeviceSource(val displayName: String, val tagKey: String) {
    ALL("Todos", "all"),
    GLASSES("Gafas MYVU", "glasses"),
    BLUETOOTH("Dispositivos BT", "bluetooth"),
    PHONE("Teléfono / Sistema", "phone"),
    AI("Asistente IA", "ai")
}
```

#### 13.2.2 Registro Estructurado (`LogEntry`)
Cada entrada contiene metadatos completos para permitir filtrado compuesto y renderizado de alta densidad:
```kotlin
data class LogEntry(
    val id: Long,                          // Secuencia monotónica única
    val timestamp: Long,                   // Época Unix en milisegundos
    val source: DeviceSource,              // Origen categorizado
    val level: Int,                        // Nivel Android Log (INFO, WARN, ERROR, DEBUG)
    val tag: String,                       // Tag del componente emisor
    val message: String,                   // Texto descriptivo del evento
    val throwable: Throwable? = null,      // Excepción capturada opcional
    val deviceName: String? = null,        // Nombre del dispositivo asociado (ej: 'Sony WH-1000XM4')
    val formattedLine: String = ""         // Línea formateada 'HH:mm:ss.SSS  [msg]' para retrocompatibilidad
)
```

---

### 13.3 Ciclo de Vida del Evento y Pipeline de Procesamiento

```mermaid
sequenceDiagram
    autonumber
    participant Prod as Productor (ej. ConnectionManager)
    participant Bus as LogBus
    participant Buffer as Deque<LogEntry> (Capacidad 2000)
    participant Flow as SharedFlow<LogEntry>
    participant UI as ActivityLogActivity

    Prod->>Bus: log("Conexión BLE establecida", source=GLASSES)
    alt isEnabled == false
        Bus-->>Prod: Retorno inmediato (sin asignaciones de memoria)
    else isEnabled == true
        Bus->>Bus: Generar ID incremental y marca de tiempo
        Bus->>Bus: Formatear timestamp HH:mm:ss.SSS
        critical Bloque sincronizado
            opt Buffer al tope (size >= 2000)
                Bus->>Buffer: removeFirst()
            end
            Bus->>Buffer: addLast(logEntry)
        end
        Bus->>Flow: tryEmit(logEntry)
        Bus->>Bus: Despachar a listeners en hilo principal si hay UI suscrita
        Flow-->>UI: Colecta reactiva (StateFlow / LazyColumn)
    end
```

---

### 13.4 Inferencia Semántica Inteligente de Fuentes
Cuando componentes legados o servicios secundarios invocan sobrecargas tradicionales (`LogBus.log(msg)`, `LogBus.warn(msg)`, `LogBus.error(msg, t)`), la función `inferDeviceSource(msg, tag)` evalúa las cadenas para clasificar de manera determinista:

| Origen Asignado | Criterios de Detección (Keywords en Mensaje / Tag) |
|---|---|
| `DeviceSource.GLASSES` | `glasses`, `lens`, `myvu`, `temple`, `touchpad`, `hud`, `flyme`, `gesture`, `rfcomm`, `action_btn`, `action_button`, `glass_event`, `turn icon`, `send to lens` |
| `DeviceSource.BLUETOOTH` | `bluetooth`, `headphone`, `headset`, `a2dp`, `audio device`, `bt device`, `ble`, `sco`, `bond`, `airpods`, `galaxy buds`, `disconnect` + `device` |
| `DeviceSource.AI` | `gemini`, `aura`, `assistant`, `chat`, `llm`, `stt`, `tts`, `transcrib`, `whisper`, `groq`, `openai`, `claude`, `ai prompt`, `speech` |
| `DeviceSource.PHONE` | Todo evento que no coincida con los patrones anteriores (servicios Android, Room, red local, batería móvil) |

---

### 13.5 Resiliencia, Seguridad en Pruebas Unitarias y Concurrencia
1. **Aislamiento de Entornos JVM (Unit Tests)**:
   - `android.os.Looper` y `android.os.Handler` son stubs inertes bajo pruebas JUnit off-device. `LogBus` inicializa su `MAIN: Handler?` de forma perezosa (`by lazy`) protegiendo con un bloque `try/catch`. Si el runtime de Android no existe, el despachador entrega los callbacks directamente en línea evitando excepciones fatales de inicialización (`ExceptionInInitializerError`).
2. **Buffer Circular Acotado**:
   - Tanto `BUFFER: Deque<String>` como `ENTRIES: Deque<LogEntry>` están acotados rígidamente a `CAPACITY = 2000`. Al alcanzar el límite, se descarta el registro más antiguo (`removeFirst()`) garantizando una huella de memoria predecible de aproximadamente ~250 KB aún durante sesiones prolongadas.
3. **Sincronización Multihilo**:
   - Las escrituras y lecturas de los buffers están sincronizadas bajo un único lock (`LOCK`), evitando condiciones de carrera entre `ENTRIES` y `BUFFER`.
   - La lista de suscriptores utiliza `CopyOnWriteArrayList` para permitir iteración concurrente segura mientras las actividades se registran o desregistran (`addListener`, `addEntryListener`).

---

### 13.6 Interfaz de Usuario Independiente (`ActivityLogActivity` Compose)

- **Diagnóstico Visual Inmediato de Errores**:
  - Tarjetas diferenciadas para `Log.ERROR` y `Log.WARN` con trazas de excepción expandibles bajo demanda.
- **Píldoras de Métricas de Salud en Cabecera (Segmented Diagnostics Bar)**:
  - Conteo en tiempo real por origen y errores con filtro instantáneo al pulsar.
- **Switch Maestro en Caliente y Exportación Segura vía `FileProvider`**:
  - Comparte el informe estructurado `myvu_activity_log.txt` junto con `CrashReporter` (`filesDir/logs/crash_log*.txt`) mediante `FileProvider`.

---

### 13.7 Desacoplamiento y Remoción de Interfaz Legada
El log y el panel de control fueron migrados completamente a pantallas Compose desacopladas (`ui/log/ActivityLogActivity`, `ui/panel/GlassPanelContent`, `ui/devices/DevicesContent`).

---

## 14. Audio de Notificaciones (Ducking y Volumen) y Pantalla Universal de Dispositivos

### 14.1 Ducking y Volumen de la Voz (`SpeechAudioSession` + `TextToSpeechHelper`)
- `TextToSpeechHelper.speak(text, queueMode, context, duck)`: cada locución recibe un id (`tts_N`) al encolarse. Si `duck = true`, el id entra en `duckedIds` y `SpeechAudioSession.acquire(ctx, holdMs)` aumenta el contador de referencias.
- El `UtteranceProgressListener` del motor (`onDone`, `onError`, `onStop`) llama a `finish(id)`. Como `duckedIds.remove(id)` solo devuelve `true` una vez, cada locución libera una sola referencia aunque el motor repita callbacks.
- `SpeechAudioSession` (objeto, sincronizado): primera referencia → audio focus `TRANSIENT_MAY_DUCK` y subida de `STREAM_MUSIC`; última → restauración del volumen (solo si no lo cambió el usuario), `abandonAudioFocusRequest`, y borrado del registro de recuperación.
- Condiciones de salida: `AudioManager.mode != MODE_NORMAL` (SCO/Gemini/llamada) o foco denegado → no se sube volumen. Watchdog = `palabras × 450 ms + 2000 ms` como respaldo ante motor sin callbacks.
- Recuperación: `Prefs.setSpeechVolumeRecovery` con `commit()` antes del cambio; `MyApp.onCreate` → `SpeechAudioSession.restoreAfterCrash`.
- Solo las notificaciones usan `duck = true`. Gestos, briefings y lectura bajo demanda hablan sin ducking.

### 14.2 Pantalla de Dispositivos (`DevicesActivity`)
- Entradas: tarjeta "Dispositivos" en Hoy (`TodayScreen`) y "Dispositivos y conexión" en Ajustes (`MoreScreen`). `ConnectActivity` queda como panel de gafas, alcanzable desde el menú ⋮ de la fila de gafas.
- Datos: `BluetoothDeviceManager.getAllDevicesFlow()` (emparejados, Room), `unbondedDiscoveredDevices` e `isScanning` (cercanos). `DevicesContent` en Compose muestra encabezados, emparejados y cercanos.
- Acciones por tipo (`BluetoothDeviceType`):
  - `SMART_GLASSES`: conectar → `MyvuService` (`ACTION_START` + `EXTRA_MAC` + `EXTRA_USER_INITIATED`); desconectar → `ACTION_STOP` con confirmación.
  - `HEADPHONES` / `GENERIC`: conectar → `connectDeviceWithCleanSwitch`; desconectar → `disconnectAudioDevice(mac)` (solo ese perfil).
  - Cercanos: `pairDevice(mac)`; el resultado llega por `ACTION_BOND_STATE_CHANGED`.
- Escaneo: `startScanning()` combina discovery clásico y LE, deteniendo el discovery clásico al hallar el target, con timeout de 12 s. `DevicesActivity.onStop()` detiene la búsqueda.
- Permisos: `BLUETOOTH_SCAN` (`neverForLocation`) + `BLUETOOTH_CONNECT` (Android 12+) o `BLUETOOTH`/`BLUETOOTH_ADMIN` (`maxSdkVersion="30"`). Bluetooth apagado → `ACTION_REQUEST_ENABLE`.

### 14.3 Escaneo Filtrado y Pasivo BLE (`GlassesScanner` + `PassiveBleScanReceiver`)
- `GlassesScanner.buildScanFilters(targetMac)` construye filtros hardware de Android por dirección MAC objetivo y por UUIDs de servicio Starry/MYVU (`0x0bd3`, `0x0bd1`).
- `GlassesScanner.selectScanMode(pairing)` usa `SCAN_MODE_LOW_POWER` en reconexión y búsqueda rutinaria, reservando `SCAN_MODE_LOW_LATENCY` únicamente para el flujo de emparejamiento inicial.
- Si el escaneo filtrado expira sin resultados en un dispositivo que solo anuncia nombre `"MYVU"`, `GlassesScanner` realiza un fallback acotado sin filtro.
- **`PassiveBleScanReceiver`**: Registra un escaneo BLE pasivo oportunista mediante `PendingIntent` en `BluetoothLeScanner` tras superar `MAX_FAST_RECONNECT_ATTEMPTS` (cuando no hay conexión activa, BT está encendido y `autoReconnectEnabled` está activo). Cuando `passiveScanRegistered == true` (`!shouldScheduleSlowPoll(passiveScanRegistered)`), `ConnectionManager.scheduleReconnect()` suspende por completo el temporizador de sondeo activo `connectGatt`, dejando un fallback de `SLOW_RECONNECT_MS` (`30 min`) únicamente si el escaneo pasivo no está disponible.

---

## 15. Modernización Android 15/16, UI Compose, BLE, Errores e IA (2026-11)

- **UI Compose completa en navegación, ajustes y dispositivos**: `ui/theme/MyvuTheme`, `ui/components/SettingsComponents` (`SettingsSection`, `NavRow`, `SwitchRow`, `ChoiceRow`, sliders y selectores segmentados, `ConfirmDialog`). Se eliminaron los Fragments y ViewBinding en las pantallas principales:
  - **Home (`ui/home/`)**: `HomeActivity`, `HomeScreens`, `MoreScreen`, `HomeRules` y ViewModels (`TodayViewModel`, `LibraryViewModel`, `AgentViewModel`). `TodayScreen` observa `lastErrorFlow` de `ConnectionManager` y muestra tarjetas de error con botón **Reintentar**; los formatos de fecha y hora respetan `Prefs.userLocale`.
  - **Hub de Ajustes (`ui/settings/`)**: `SettingsActivity` Compose con `SettingsRoute` (`VOICE`, `SERVICES`, `NOTIFICATIONS`, `ASSISTANT`, `BACKUP`, `APPEARANCE`), `SettingsPages`, `BackupPage`, `BackupViewModel` y `ProfileViewModel` (eliminados los XML legados de ajustes y el estilo huérfano `Switch.Myvu` de `themes.xml`).
  - **Dispositivos y Panel de Gafas (`ui/devices/`, `ui/panel/`, `ui/device/`)**: `DevicesActivity` y `DeviceManagementBottomSheet` comparten `DevicesContent` + `DevicesViewModel` + `DeviceRules`; `ConnectActivity` usa `GlassPanelContent` + `GlassPanelViewModel` + `PairingOverlay` + `PanelRules` con `SnackbarHost` y tarjeta de error accionable (`lastError` + **Reintentar**); `GlassesSettingsActivity` y `HeadphoneSettingsActivity` usan `GlassesSettingsScreen/ViewModel` y `HeadphoneSettingsScreen/ViewModel` con `DeviceSettingsComponents` y `DeviceNotificationTester`.
  - **Diagnóstico, Catálogos y Config IA (`ui/log/`, `ui/notifapps/`, `ui/permissions/`, `ui/AiSettingsActivity`)**: `ActivityLogActivity`, `NotificationAppsActivity`, `PermissionsActivity` y `AiSettingsActivity` (con chips de modelos sugeridos por proveedor y selector de región/moneda `es-CO/COP`, `es-MX/MXN`, `es-ES/EUR`, `es-AR/ARS`, `en-US/USD`).
- **IA, Tool Calling y Seguridad TLS**:
  - `AiProvider.CLAUDE.defaultModel` actualizado a `claude-haiku-4-5-20251001` y lista `suggestedModels` por proveedor.
  - `ClaudeClient` y `OpenAiClient` implementan `supportsToolCalling() = true` y `chat(...)` para participar en `AgenticToolExecutor`.
  - `AiConversation` incorpora `buildCandidateClients` con fallback automático entre proveedores configurados cuando el primario falla en turno 1 (`AgenticExecutionResult.failed`), e inyecta `Prefs.userLocale`/`Prefs.userCurrency`.
  - `AiHttpClient` impone TLS estricto fail-closed cuando `ignoreSsl == false` (eliminado el downgrade automático ante `SSLException`).
  - `TranslationSession.translateAndPush` integrado en `SmartTranslateHudHandler` para traducir mediante el `AiClient` activo (con fallback a Google Translate HTTP) y fragmentar el texto vía `HudMessageQueue`.
- **HUD proactivo**: `hud/ContextualHudEngine` (reglas puras + límites de frecuencia) y `hud/ContextualHudWorker` (WorkManager horario, solo con gafas READY, opt-in en `Prefs.proactiveHudEnabled`).
- **Android 15/16**: `MyvuService` declara `foregroundServiceType="connectedDevice|microphone"` + `FOREGROUND_SERVICE_MICROPHONE`, maneja `onTimeout` y `ForegroundServiceStartNotAllowedException`, y distingue inicios manuales (`EXTRA_USER_INITIATED`) de automáticos sin forzar `autoReconnectEnabled`; `BootReceiver` no exportado y sin acciones muertas; `ServiceWatchdogReceiver` migrado a `WorkManager`; `WRITE_SECURE_SETTINGS` y `USE_EXACT_ALARM` eliminados del manifiesto, `BLUETOOTH`/`BLUETOOTH_ADMIN` acotados a `maxSdkVersion="30"` y `BLUETOOTH_SCAN` con `neverForLocation` (manteniendo `ACCESS_FINE_LOCATION` para clima/navegación HUD/memoria espacial), `GoogleOAuthActivity` con edge-to-edge y `enableOnBackInvokedCallback=true`; `network_security_config` con CA de usuario solo en debug.
- **BLE, Estabilidad HUD y Consumo Cero en Reposo**: `GattQueue` propaga fallos (`onOpFailed`, 8 reintentos/60ms) hacia `BleTransport` (reintento `133`/`147`, límite de 4 escrituras fallidas consecutivas, cierre limpio sin `onDisconnected` espurio y caché de prioridad BLE) y `BleHeartbeat` (guardia `isLinkActive`); `ConnectionManager` difiere HFP/A2DP (`1200ms`) tras `onSessionReady`, arranca en `BALANCED` antes de pasar a `LOW_POWER` (`6000ms`), no fuerza relay inactivo al iniciar sesión y suspende el polling periódico cuando `PassiveBleScanReceiver` está activo (fallback `30m`); `BluetoothDeviceManager` maneja `BluetoothAdapter.ACTION_STATE_CHANGED` y aísla `ACTION_ACL_DISCONNECTED` clásico mientras BLE sigue `READY`; sin dispositivos conectados se desactivan `HealthService`, `ContextualHudWorker`, `MediaSession`, `TextToSpeechHelper`, `AudioProfiles` y el watchdog pasa a `60 min` con guardia de adaptador Bluetooth.
- **Logs, Errores y CrashReporter**: `LogBus` redacta secretos/emails siempre y la MAC en release, `trace()` solo en debug, un único lock (corrige la carrera `ENTRIES`/`BUFFER`), formateo `DateTimeFormatter` sin lock, y llamadas unificadas sin `android.util.Log.*` en código de producción. `CrashReporter` almacena sus logs en `filesDir/logs` y delega siempre al `defaultHandler` en release sin tragar excepciones.
- **Build & 16 KB**: `scripts/build-apk.sh` (invocado por `build.sh`) verifica la alineación a páginas de 16 KB mediante `zipalign -c -P 16 4` al recolectar los APKs debug y release en `dist/`.


---

## 16. Unificación Total Compose y Arquitectura IA por Micro-Tareas (2026-11)

- **UI 100% Jetpack Compose y Limpieza de Duplicados**:
  - **Migración completa de las 8 pantallas heredadas**: `ChatActivity`, `NotesActivity`, `NoteDetailActivity`, `VoiceRecorderActivity` (+ `LiveRecorderModalSheet` con forma de onda en `Canvas`), `RecordingDetailActivity` (reproductor con velocidad y SeekBar `Slider`), `TrackpadActivity` (`Canvas` + `pointerInput` para tap/doble-tap/long-press/swipe), `GoogleOAuthActivity` (`AndroidView(WebView)`) y paneles compartidos en `ui/common/DetailComposePanels.kt` (`AttachmentsSection`, `TaskChecklistSection`, `MindMapSection`, `AiQaChatSection`).
  - **Eliminación de código muerto XML**: removidos 21 archivos `res/layout/*.xml` y `res/menu/menu_navigation_drawer.xml`, `EdgeToEdgeHelper`, `LiveRecordingBottomSheet`, `TrackpadView`, `VoiceRecordingAdapter`, `WaveformVisualizerView`, `ChatSidebarBottomSheet` y controladores de vistas (`AiChatController`, `AttachmentUiController`, `MindMapController`, `TaskChecklistController`).
  - **Navegación y Limpieza de Opciones**: `HomeActivity` usa iconos vectoriales (`Icons.Filled.*`) en lugar de emojis crudos; `SettingsActivity.leave()` vuelve a `HomeActivity` cuando `isTaskRoot`; `GlassPanelContent` y `MoreScreen` consolidan accesos duplicados sin ruido de pruebas sueltas.
  - **Dispositivos Pro & Logs Pro**: `DevicesContent` introduce tarjeta **Hero** del dispositivo activo (batería, estado, acciones rápidas y menú contextual limpio); `ActivityLogActivity` + `LogFilter` separan filtros ortogonales **Fuente × Nivel**, pausa/reanudación en vivo, copia de trazas/filtrados y banner visor integrado para crashes de `CrashReporter`.
- **Pipeline IA Basado en Micro-Tareas (`com.myvu.client.ai.pipeline`)**:
  - **`TextChunker`**: particionado consciente de párrafos y oraciones con solapamiento configurable (`chunkText`), usado en análisis LLM, STT/traducción y TTS.
  - **`SmallModelTaskPipeline`**: sustituye prompts monolíticos 5-en-1 en `NoteAiProcessor` y `MeetingAiProcessor` por pasos secuenciales cortos: extracción visual -> diarización por chunk -> Map por fragmento (`PUNTOS` + `TAREAS`) -> Tree-Reduce jerárquico -> resumen ejecutivo unificado -> mapa mental Mermaid -> etiquetas, con deduplicación determinista y progreso en UI.
  - **`AudioChunker` & `TranscriptMerger`**: segmentación de audio largo con detección de mínimo de energía/silencio y solapamiento, más fusión por coincidencia sufijo/prefijo de palabras en `OpenAiTranscriptionClient` / `WhisperLocalClient` respetando `Prefs.userLocale` y `Prefs.ignoreSsl`.
  - **TTS y Traducción Fragmentados**: `HttpTtsClient` + `TtsPlayer` (chunks `<= 360` chars con prefetch y cancelación por `requestGeneration`), `TextToSpeechHelper` (chunks `<= 240` chars bajo un único `SpeechAudioSession`) y `TranslationSession.translateAndPush` (micro-lotes `<= 450` chars paginados en `HudMessageQueue`).
  - **Agente Proactivo, Fechas y Agenda Real**: `AgenticToolExecutor` poda herramientas relevantes (`pruneToolsForQuery`) y limpia respuestas JSON envueltas; `ReminderTimeParser` resuelve fechas relativas, 12h/24h y `hoy`/`mañana`/`pasado mañana` con indicador `usedFallback`; `SmartAgendaPlannerHandler` calcula huecos libres y traslapes reales desde `CalendarContract`; `ScheduleRoutineHandler` soporta formatos 12h/24h localizados; `ContextualHudEngine` + `TodayViewModel`/`TodayScreen` añaden sugerencias proactivas accionables para reuniones próximas y recordatorios vencidos manteniendo consumo cero cuando no hay dispositivos conectados.

---

## 17. Enrutamiento AVRCP de Auriculares, Blindaje FGS y Resiliencia de Accesibilidad (2026-11)

- **Detección Real de Audio Bluetooth Clásico y Migración (`BluetoothDeviceManager`)**:
  - Enlace directo a los proxies nativos `BluetoothProfile.A2DP` (`a2dpProxy`) y `BluetoothProfile.HEADSET` (`headsetProxy`) junto con escucha de `BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED` y `BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED` (protegidos con `safeDeviceName()` / verificación `hasBluetoothPermission()`).
  - `syncPairedDevices()` combina `AudioDeviceInfo` (MAC, `name`, `alias` API 30+), `profileConnectedMacs`, protege `existing.isConnected` antes de enlazar proxies, migra la fila sintética `HEADPHONES-DEFAULT` hacia la MAC real (`seedNonGlassesFromDefault`), asigna por defecto `DeviceNotificationMode.AUDIO_ONLY` + `autoReadNotifications = true` a auriculares/genéricos nuevos y omite `HEADPHONES-DEFAULT` en `HeadphoneSettingsViewModel.load(null)` y `HeadphoneGestureManager.getActiveHeadphone()` cuando existen periféricos reales.
  - En `HeadphoneSettingsScreen`, el switch de *Escucha activa* aclara que aplica a hardware con wakeword DSP (gafas) mientras los audífonos BT operan por gestos.
- **Captura Prioritaria de Botones Media / TWS (`MyvuService` + `MediaButtonReceiver` + `HeadphoneGestureManager` + `MediaPlaybackHelper`)**:
  - `MediaButtonReceiver` registrado en `AndroidManifest.xml` (`ACTION_MEDIA_BUTTON`, prioridad `2147483647`) y asignado como `setMediaButtonReceiver` vía `PendingIntent.FLAG_IMMUTABLE` (o `setMediaButtonBroadcastReceiver` en API 31+). `MyvuService` pasa a `android:exported="false"`.
  - `MyvuService.setupMediaSession()` implementa además `onPlay()`, `onPause()`, `onSkipToNext()`, `onSkipToPrevious()`, `onFastForward()`, `onRewind()` y `onStop()`, unificados en `handleMediaKeyEvent()`, y reclama prioridad de sesión en reposo (`claimMediaButtonPriorityIfIdle()`).
  - `HeadphoneGestureManager` incorpora `KEYCODE_MEDIA_PLAY` y `KEYCODE_MEDIA_PAUSE`, enruta `KEYCODE_MEDIA_NEXT` -> `tap2Action` y `KEYCODE_MEDIA_PREVIOUS` -> `tap3Action` (TWS), despacha `tap1Action` al instante si `tap2 == NONE && tap3 == NONE`, y normaliza acciones antes de ejecutar. `MediaPlaybackHelper.getActiveController()` excluye el propio paquete MYVU y `sendMediaKeyEvent()` activa la ventana `MyvuService.suppressExternalMediaButtonLoop()` para impedir bucles infinitos.
- **Estabilidad de Foreground Service (`DevicesViewModel` + `MyvuService`)**:
  - `DevicesViewModel.disconnect()` detiene el enlace de gafas con `Prefs.setAutoReconnectEnabled(false)`, `ServiceWatchdogReceiver.cancelWatchdog`, `activeConnection()?.stop()` y `stopService()` (solo cuando no quedan auriculares conectados), eliminando la llamada ilegal `startForegroundService(..., ACTION_STOP)` que causaba `ForegroundServiceDidNotStartInTimeException`.
  - Como defensa en profundidad, `MyvuService.onStartCommand(ACTION_STOP)` ejecuta `startInForeground("Desconectando...")` en API 26+ antes de `stopForeground()` + `stopSelf()`.
- **Blindaje de `AutoSendAccessibilityService` (`accessibility_service_config.xml`)**:
  - Todos los puntos de entrada del framework (`onAccessibilityEvent`, `onServiceConnected`, `onInterrupt`, `onUnbind`, `onDestroy`, `unlockReceiver`) están envueltos en `try/catch (Throwable)` para impedir que una vista reciclada o binder cerrado marque el servicio como defectuoso en Android.
  - `performSafeCoordinateTap()` verifica `PowerManager.isInteractive` y valida coordenadas dentro de pantalla visible (`isTapPointWithinScreen`: `rect.width() > 0 && rect.height() > 0` y `centerX/centerY` dentro de `[0, widthPx) x [0, heightPx)`), erradicando `IllegalArgumentException: Path bounds must not be negative`.
  - Búsqueda BFS acotada (`MAX_BFS_NODES = 160` en mensajería / `420` en Gemini), debounce de `120ms` (`CONTENT_EVENT_DEBOUNCE_MS`) en `TYPE_WINDOW_CONTENT_CHANGED`, `android:notificationTimeout="100"` en XML y unificación en `burstHandler` cancelado en éxito/expiración/`onUnbind`/`onDestroy`.

---

## 18. Triple Toque en Auriculares (Gemini Live), Estabilidad de Log y Optimización Energética Global (2026-11)

- **Cadencia Adaptativa Multi-Toque y Barge-In en Auriculares (`HeadphoneGestureManager`, `MyvuService`, `BluetoothDeviceManager`)**:
  - `TAP_WINDOW_MS` ampliado a `650ms` con retardo de confirmación adaptativo (`resolveTapCommitDelayMs()`: `520ms` si `tap3Action != NONE`, `350ms` si solo `tap2Action != NONE`, `0ms` si ambos `NONE`), evitando que el segundo toque dispare `LAUNCH_GEMINI` antes de recibir el tercero (`LAUNCH_GEMINI_LIVE`).
  - Se protege `bargeInStoppedAtMs` cuando el primer toque silencia TTS y `lastTapTime > 0L` al evaluar ventanas iniciales, preservando el conteo de triple toque incluso sobre lecturas de voz activas o con `uptimeMillis()` bajo.
  - Se añaden `KEYCODE_MEDIA_STEP_FORWARD` (`tap2`) y `KEYCODE_MEDIA_STEP_BACKWARD` (`tap3`), atributos de audio `USAGE_MEDIA`/`CONTENT_TYPE_SPEECH` en `MediaSession`, `reclaimMediaButtonPriorityIfIdle(force = true)` al iniciar sesión/relevo y actualización atómica de `isPrimary` + `Prefs.primaryDeviceMac` en `connectDeviceWithCleanSwitch()`.
- **Resolución de Gemini Live en Compose (`AutoSendAccessibilityService`)**:
  - `findAndClickGeminiLiveButton` / `findAndClickGeminiMicButton` amplían el límite de recorrido a `MAX_BFS_GEMINI_NODES = 420` filtrando nodos ocultos (`node.isVisibleToUser`), incorporan etiquetas Live adicionales (*"usar live"*, *"go live"*, *"turn on live"*, *"iniciar conversación"*) y amplían `GEMINI_LIVE_EXIT_GRACE_MS` a `6000ms`.
  - `onAccessibilityEvent` aplica retorno temprano de costo `0` IPC antes de inspeccionar `event.packageName` cuando no hay automatizaciones ni sesión Live activas.
- **Notificaciones Limpias y Control de Audio TTS (`NotificationFilter`, `MirrorNotificationListener`, `SpeechAudioSession`, `TextToSpeechHelper`)**:
  - `NotificationFilter.isTransientProgressNotification` descarta avisos efímeros de progreso/subida (`EXTRA_PROGRESS_INDETERMINATE`, `EXTRA_PROGRESS_MAX > 0`, *"sending…"*, *"sending file…"*, *"enviando…"*).
  - `MirrorNotificationListener` exige `connection.state == ConnectionState.READY` antes de serializar tarjetas HUD o agendar `dismissHandler` (erradicando *"no ready session -- action dropped"*) y limita `HealthService.parseNotificationForHealthMetrics` a paquetes de salud/wearables (`isLikelyHealthPackage`).
  - `SpeechAudioSession.beginLocked()` devuelve `Boolean` evitando armar el watchdog sin foco o en `MODE_IN_COMMUNICATION`; `TextToSpeechHelper` extiende el hold real en `onStart()` (`extendHold`, margen `3500ms`) y ejecuta `shutdown()` automático tras `120s` de inactividad.
- **Ahorro de Batería Multi-Dispositivo (`BleHeartbeat`, `ConnectionManager`, `BluetoothDeviceManager`, `BootReceiver`, `HealthService`)**:
  - Gafas: `BleHeartbeat` transiciona a `DEEP_IDLE_INTERVAL_MS = 30000L` tras `60s` sin datos y `ConnectionManager` reduce `BLE_IDLE_SETTLE_MS` a `3000L`.
  - Teléfono/BT: guardas `a2dpBindingInFlight`/`headsetBindingInFlight` contra registros duplicados de proxies, `SCAN_TIMEOUT_MS = 10000L`, parada previa de escaneo en `Clean Switch`, arranque de solo auriculares en `BootReceiver` cuando el dispositivo principal es de audio, y `HealthService` batched a `120_000_000us` (`120s`).

---

## 19. Remediación de Desconexión BLE `147`, Reposo en Pantalla/Desbloqueo y Concurrencia `HealthService` (2026-11)

- **Acotación de Reintentos GATT `147` y Proxies Diferidos (`BleTransport` + `ConnectionManager`)**:
  - `BleTransport.maxAttemptsForDisconnectStatus(status)` limita `GATT_TIMEOUT_147` (`~30s` por timeout de radio) a `MAX_TIMEOUT_147_ATTEMPTS = 1` reintento (~`60s` máx. por ciclo en lugar de `93s+`) mientras conserva `MAX_CONNECT_ATTEMPTS = 3` para `GATT_ERROR_133`.
  - `ConnectionManager.beginConnect()` deja de instanciar `AudioProfiles` de forma ansiosa y lo crea perezosamente en `onReady(transport)` antes de consultar `currentBtStatus()`, eliminando aperturas y reintentos HFP/A2DP cada `15s` cuando las gafas están apagadas o fuera de rango.
  - `ConnectionManager.MAX_FAST_RECONNECT_ATTEMPTS` baja de `8` a `2`, entrando al escaneo BLE pasivo por `PendingIntent` en `~2–3 min` (`0` polling activo) en lugar de `~12.5 min`.
- **Estado `leScanActive` en `BluetoothDeviceManager.stopScanning()`**:
  - `stopScanning()` evalúa `leScanActive` (junto con `_isScanning.value` / `adapter.isDiscovering`) antes de llamar a `adapter.cancelDiscovery()` o `bluetoothLeScanner?.stopScan(leScanCallback)`, eliminando broadcasts espurios de `Discovery finished` en cada evento `ACTION_SCREEN_OFF` cuando no había búsqueda activa.
- **Guardia Silenciosa en `AutoSendAccessibilityService.unlockReceiver`**:
  - `hasPendingUnlockAutomation()` verifica `isAutoSendActive || isAutoCallActive || isGeminiLiveActive || isGeminiVoiceActive`. Ante `ACTION_USER_PRESENT` en reposo sin automatización pendiente, `unlockReceiver` retorna sin cancelar callbacks ni escribir en `LogBus`; además añade la cobertura faltante de `if (isAutoCallActive) scheduleBurstCallRetries(shortBurst = true)`.
- **Seguridad de Hilos y Arranque Bajo Demanda (`HealthService` + `ConnectActivity` + `TotalDisconnectHelper`)**:
  - `HealthService.registerHardwareSensor()` y `unregisterHardwareSensor()` pasan a `@Synchronized` para evitar carreras multi-hilo que producían doble registro de sensores/logs al reanudar UI y servicio en paralelo.
  - `ConnectActivity` (`ON_RESUME` y callback de permisos) invoca `HealthService.syncWithConnectedDevices(ctx, BluetoothDeviceManager.getInstance(ctx).hasAnyConnectedDevice())`, impidiendo activar sensores de pasos al abrir la app sin dispositivos conectados.
  - `TotalDisconnectHelper` usa `stopService(...)` cuando `MyvuService.activeConnection() == null`, evitando crear una instancia FGS en frío únicamente para detenerla.
