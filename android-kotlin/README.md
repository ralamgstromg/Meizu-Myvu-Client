# Meizu Myvu Client — Android Kotlin

[![Kotlin Version](https://img.shields.io/badge/Kotlin-2.4.21-blue.svg)](https://kotlinlang.org/)
[![Android API](https://img.shields.io/badge/API-26%2B%20%28Target%2036%20%7C%20Compile%2037%29-green.svg)](https://developer.android.com/)
[![Material Design](https://img.shields.io/badge/Material-3-purple.svg)](https://m3.material.io/)
[![License](https://img.shields.io/badge/License-Apache%202.0-blue.svg)](LICENSE)

Cliente complementario nativo en Android (Kotlin) para gafas de realidad aumentada (AR) **Meizu Myvu Smart Glasses**. Permite sincronización bidireccional mediante Bluetooth SPP y BLE, visualización de notificaciones en el HUD, traducción en vivo al HUD, teleprompter de navegación, reporte del clima, grabación de voz, gestión de notas/recordatorios y asistente de inteligencia artificial (local con endpoints compatibles OpenAI/LiteLLM y en la nube con OpenAI, Claude y Gemini Live).

---

## 🌟 Características Principales

- **Conectividad Dual Bluetooth, Estabilidad BLE y Ahorro de Batería**:
  - Enlace de alta velocidad **Bluetooth SPP (RFCOMM)** bajo demanda (`isRelayFeatureActive`) para transmisión de paquetes binarios de pantalla HUD y audio, sin despertar innecesariamente el servidor SPP cuando no hay funciones relay activas.
  - Soporte **BLE (Bluetooth Low Energy)** endurecido frente a desconexiones aleatorias: recuperación automática de errores GATT transitorios (`133` hasta 3 intentos y `147` acotado a `MAX_TIMEOUT_147_ATTEMPTS = 1`), propagación de fallos en `GattQueue` (evitando bloqueos silenciosos de suscripciones `0x2022` y del `BleHeartbeat`), validación activa de enlace en `BleHeartbeat` (`20s` estándar, `25s` tras actividad y `30s` en reposo profundo tras `60s`), supresión de falsos callbacks `STATE_DISCONNECTED` tras `close()` y aislamiento de `ACTION_ACL_DISCONNECTED` clásico cuando la sesión BLE sigue `READY`.
  - Arranque Bluetooth sin colisiones de radio: handshake BLE + ráfaga inicial en `CONNECTION_PRIORITY_BALANCED`, conexión clásica HFP/A2DP diferida tras `AUDIO_CONNECT_DELAY_MS` (`1200ms`), transición rápida a `CONNECTION_PRIORITY_LOW_POWER` tras estabilización (`3s`, `BLE_IDLE_SETTLE_MS`), y caché de prioridad solicitada en `BleTransport`.
  - Escaneo BLE filtrado por UUIDs `0x0bd3`/`0x0bd1` o MAC conocida en modo `LOW_POWER` (y `LOW_LATENCY` solo durante emparejamiento inicial) con escaneo pasivo vía `PendingIntent` (`PassiveBleScanReceiver`) tras `MAX_FAST_RECONNECT_ATTEMPTS = 2` que suspende el sondeo activo periódico al estabilizar el modo espera y proxies `AudioProfiles` diferidos hasta `onReady()`.
  - Reacción nativa a `BluetoothAdapter.ACTION_STATE_CHANGED` (`STATE_OFF` entra en reposo de consumo cero y `STATE_ON` retoma conexión) y **Consumo Cero sin Dispositivos Conectados**: `HealthService` (`@Synchronized`, podómetro hardware batched a `120s` sincronizado vía `syncWithConnectedDevices` desde `ConnectActivity` y servicio), `ContextualHudWorker`, `MediaSession`, proxies HFP/A2DP diferidos (`AudioProfiles`), `stopScanning()` con estado `leScanActive` y `TextToSpeechHelper` (con auto-apagado automático tras `120s` de inactividad) permanecen inactivos hasta que exista un dispositivo conectado, además de watchdog WorkManager cada `60 min` con guardia de Bluetooth encendido y arranque consciente en `BootReceiver` (inicia sesión de auriculares sin bucle BLE cuando el dispositivo principal es de audio).
  - Servicio en primer plano persistente Android 15/16 (`MyvuService` con tipos `connectedDevice` + `microphone`, manejo de `onTimeout` y `ForegroundServiceStartNotAllowedException`), watchdog basado en `WorkManager`, errores accionables en UI (`AppError` con botón **Reintentar** en Hoy y Panel de Gafas) y diagnóstico de fallos en almacenamiento interno (`CrashReporter`).

- **Proyección en el HUD de las Gafas**:
  - **Espejo de Notificaciones**: Notificaciones de Android enviadas en tiempo real mediante `MirrorNotificationListener` verificando `ConnectionState.READY`, filtrando estados efímeros de progreso (`EXTRA_PROGRESS_*`, `"Sending…"`, `"Sending file…"`, `"Enviando…"`) y restringiendo parsing métrico a paquetes de salud/wearables.
  - **Teleprompter, Traducción y Navegación**: Indicaciones paso a paso y traducción en vivo al HUD (`TranslationSession` vía IA configurada con fallback HTTP) en bloques legibles de hasta 80 caracteres.
  - **Clima y Hora**: Sincronización automática de condiciones meteorológicas locales.

- **Inteligencia Artificial por Micro-Tareas y Agente Proactivo**:
  - **Pipeline de Micro-Tareas para Modelos Pequeños/Locales (`ai/pipeline/`)**: `SmallModelTaskPipeline`, `TextChunker`, `AudioChunker` y `TranscriptMerger` reemplazan prompts monolíticos y truncamientos ciegos en `NoteAiProcessor`, `MeetingAiProcessor`, STT, TTS y traducción:
    - **Notas y Reuniones (Map -> Tree-Reduce -> Unify)**: extracción visual opcional, diarización por fragmentos, extracción de puntos clave y tareas por chunk (`~1800` chars con solapamiento), reducción jerárquica (Tree-Reduce), deduplicación determinista de tareas, mapa mental Mermaid y etiquetas.
    - **STT por Fragmentos**: `AudioChunker` + `OpenAiTranscriptionClient` / `WhisperLocalClient` dividen audios PCM largos en ventanas con solapamiento y `TranscriptMerger` elimina solapamientos en bordes respetando `Prefs.userLocale` y TLS configurable (`Prefs.ignoreSsl`).
    - **TTS en Streaming Fragmentado**: `HttpTtsClient` + `TtsPlayer` y `TextToSpeechHelper` dividen respuestas largas por oraciones (`<= 360` / `<= 240` chars) con prefetch de fragmentos, ciclo de ducking extendido en `onStart()` (`SpeechAudioSession.extendHold`) y auto-cierre tras `120s` en reposo.
    - **Traducción por Micro-Lotes**: `TranslationSession.translateAndPush` traduce en bloques de oraciones (`<= 450` chars) con contexto mínimo antes de paginar en `HudMessageQueue`.
  - **Agente Proactivo y Planificación Real**: `ContextualHudEngine` + `TodayScreen` generan tarjetas accionables (reuniones próximas `<30 min`, recordatorios vencidos y resumen del día); `ReminderTimeParser` soporta fechas naturales/12h/24h con reporte de fallback y `SmartAgendaPlannerHandler` calcula huecos libres reales y conflictos sobre `CalendarContract`.
  - **Tool Calling Nativo Multi-Proveedor**: Function Calling nativo en **OpenAI / LiteLLM / Local AI**, **Anthropic Claude** y **Gemini**, con poda de herramientas enfocada (`pruneToolsForQuery`) y fallback automático en `AiConversation`.
  - **Notas de Voz y Grabación**: Grabador integrado Compose con forma de onda en tiempo real y análisis chunked (`VoiceRecorderActivity` + `RecordingDetailActivity`).

- **Motor Modular de Habilidades (Skills Engine)**:
  - Sistema extensible de plugins definido por manifiestos `SKILL.md`.
  - 30 habilidades nativas expuestas dinámicamente como herramientas OpenAI/Claude/Gemini Schema (`SkillToolConverter`) listas para interactuar con el entorno (llamadas, calendario, WhatsApp, Telegram, calculadora, traducción, OCR, navegación HUD, etc.).

- **Botón Físico y Gestos Táctiles de Patillas ("Patas")**:
  - **Catálogo Único y Resolución Real por Dispositivo (`GestureAction` ↔ `CommonDeviceActions`)**: Las 17 acciones + lanzamiento de apps (incluyendo `CREATE_AI_NOTE`, `DAILY_BRIEFING`, `READ_UNREAD_NOTIFICATIONS`, `TOGGLE_MIRROR` y `LAUNCH_LOCAL_AI`) mantienen paridad 1:1 entre UI y ejecutores. `TouchGestureManager` y `GlassesEventHandler` leen la configuración viva de `BluetoothDeviceManager.getActiveGlasses()` sincronizada con `Prefs` (migrando automáticamente `MYVU-GLASSES-01` al enlazar la MAC real).
  - **Botón Físico de la Montura**: Pulsación corta (`202`/`230`) abre el HUD nativo; pulsación larga (`231`/`code:3`) respeta el mapeo configurable del botón físico (`actionButtonAction`, ej. Aura, Gemini, Gemini Live, Asistente del teléfono).
  - **Mapeo Personalizable de Patillas**: Soporte completo para todos los emisores táctiles de hardware (`key_event_sender`: 1, 2 y 4) y keycodes Flyme XR (210 Click/Tap, 211 Doble Tap, 212 Pulsación Larga, 206 Deslizar Adelante, 207 Deslizar Atrás; además de 200, 201, 202, 203, 237).
  - **Doble y Triple Toque Sin Colisiones (`TapScheduler` Diferido 350ms + Síntesis 30-1100ms / 1350ms)**: `GlassGesture.fromCode` distingue `code=3` táctil (`TRIPLE_TAP`) del botón físico y evalúa `long_tap`/`long_click` como `LONG_PRESS`. Cuando llegan toques simples (`210`/`200`) separados, `TouchGestureManager` espera la ventana diferida (`TapScheduler`, `350ms`) únicamente si hay doble o triple toque configurado: Tap 2 espera antes de ejecutar cuando `TRIPLE_TAP` está activo para no colisionar con Tap 3, y Tap 1 es inmediato cuando no hay multi-toque configurado.
  - **Deduplicación de Rebotes y Filtrado Antirruido**: Suprime micro-swipes parásitos simultáneos, consolida la pareja `200`+`203` de la patilla izquierda en un único toque, descarta rebotes eléctricos de contacto `< 30ms` sin alterar el acumulador y evita que acciones no configuradas (`NONE`) bloqueen toques posteriores por debounce.
  - **Lanzamiento Directo de Gemini con Activación de Micrófono y Protección contra Secuestro**: Despierta el teléfono con brillo total (`LockScreenHelper.wakeUpScreen`), descarta el keyguard y abre directamente la app oficial de Gemini (`com.google.android.apps.bard`) eliminando llamadas ambiguas al asistente clásico de Google (`googlequicksearchbox`). `AutoSendAccessibilityService` pulsa de forma autónoma el micrófono con gestos por coordenadas para Jetpack Compose, blindado contra falsos clics en widgets del escritorio.
  - **Modo Gemini Live (Conversación Continua)**: Configurable desde Ajustes (`gemini_live`). Lanza la app oficial de Gemini sobre la pantalla desbloqueada, preserva el canal de audio Bluetooth SCO permanentemente abierto durante la charla (ventana de gracia de `6s` al observar la UI de Gemini) y orquesta la pulsación del botón *Live* mediante accesibilidad (`MAX_BFS_GEMINI_NODES = 420`, filtro `isVisibleToUser`, términos ampliados como *"Usar Live"* / *"Go Live"*).
  - **Lanzador de Apps Instaladas**: Vincula cualquier gesto a cualquier app del teléfono (Spotify, WhatsApp, YouTube, Cámara) encendiendo la pantalla y quitando el bloqueo automáticamente.
  - Acciones del sistema: Gemini (App / Asistente), Gemini Live, Asistente del Teléfono, IA Local / Aura, Nota de Voz IA, Resumen del Día, Leer Notificaciones, Play/Pausa, Siguiente, Anterior, Modo Zen, Sincronización del Clima, Alternar Espejo de Notificaciones y Teleprompter.
  - Sincronización dinámica de `set_music_tp_control_mode` respetando `Prefs.musicTouchPanelEnabled` para forzar reenvío de toques desde el launcher de las gafas.

- **Búsqueda Priorizada de Contactos y Fallback Semántico (`ContactHelper`)**:
  - **Prioridad Estricta al Nombre Secuencial**: Las búsquedas por voz priorizan el orden exacto de los nombres ingresados ($Q_0 \rightarrow Q_1$).
  - **Blindaje del Nombre de Pila**: Descarta de inmediato contactos que solo compartan el apellido (ej: `"Denis Castro"` para `"Matias Castro"`), previniendo desvíos accidentales de llamadas o mensajes.
  - **Fallback Semántico**: Mapeo inteligente de diminutivos y alias en español (`"mati"` $\leftrightarrow$ `"matias"`, `"juanca"` $\leftrightarrow$ `"juan carlos"`), parentescos familiares (`"papa"` $\leftrightarrow$ `"padre"`, `"hijo"`) y tolerancia fonética.

- **Interfaz 100% Jetpack Compose + `MyvuTheme` & Componentes Unificados**:
  - **Identidad Gráfica y Launcher Adaptativo (`ic_launcher_hub`)**: Icono continuo squircle sobre gradiente Cupertino Azul/Índigo (`#007AFF` a `#5856D6`).
  - **Design System Unificado (`MyvuTheme` + `MyvuComponents`)**: Tokens semánticos Light/Dark (`success`, `warning`, `danger`, `info`, `surfaceSubtle`), barra superior vectorial unificada (`MyvuTopBar`), `MyvuSearchField`, `StatusPill`, `SeverityBadge`, `ActionBanner`, `ProgressBanner`, `EmptyStateCard` y `ConfirmDialog`.
  - **Cero Pantallas XML Legadas**: Migración completa de todas las pantallas (`HomeActivity`, `ChatActivity`, `NotesActivity`, `NoteDetailActivity`, `VoiceRecorderActivity`, `RecordingDetailActivity`, `TrackpadActivity`, `GoogleOAuthActivity`, `DevicesActivity`, `ConnectActivity`, `SettingsActivity`, `ActivityLogActivity`, `PermissionsActivity` y ajustes por dispositivo) a Jetpack Compose con `enableEdgeToEdge()`, eliminando 21 layouts/menús XML y controladores obsoletos.

- **Plataforma Universal de Agente IA para Dispositivos Bluetooth**:
  - **Soporte Multi-Dispositivo**: Compatible con Gafas Inteligentes AR (MYVU), Auriculares / Audífonos Bluetooth (TWS, diadema, in-ear) y Periféricos / Wearables BT genéricos (`GENERIC` habilitado para configuración en `DeviceRules.configureTarget` y arranque automático de `MediaSession`).
  - **Emparejamiento en Vivo (Pairing Directo)**: Descubrimiento de periféricos cercanos no vinculados y ejecución directa del flujo de vinculación PIN/SSP (`createBond()`) y desvinculación (`removeBond()`) desde el selector de dispositivos, con monitor reactivo de `ACTION_BOND_STATE_CHANGED`.
  - **Dispositivo Principal con Conexión Prioritaria (`isPrimary`)**: Designación persistente en Room (`BluetoothDeviceEntity.isPrimary`) y `Prefs` de un dispositivo maestro por defecto. El panel de conexión (`ConnectActivity`), `BluetoothDeviceDao`, `MyvuService.onMediaButtonEvent`, `HeadphoneGestureManager`, `BluetoothDeviceManager.connectDeviceWithCleanSwitch()` y `HeadphoneSettingsViewModel` priorizan siempre el dispositivo conectado y marcado como principal.
  - **Protocolo Clean Switch (Desconexión Limpia y Relevo Atómico)**: Al pulsar conectar en un nuevo dispositivo desde el área de conexión, el sistema detiene escaneos en curso, ejecuta desconexión preventiva del periférico anterior (desactivando auto-reconexión/watchdog de gafas cuando se cambia a auriculares), actualiza `isPrimary` en Room/`Prefs`, aguarda estabilización de 250ms y reclama prioridad `MediaSession` (`reclaimMediaSessionPriority`) para el nuevo dispositivo.
  - **Detección y Clasificación Automática (`BluetoothDeviceManager`)**: Reconoce y cataloga dispositivos emparejados en el sistema y permite escanear nuevos dispositivos Bluetooth en tiempo real (con guarda anti-duplicado de proxies A2DP/HFP y timeout reducido de `10s`).
  - **Catálogo Unificado de Acciones Comunes (`CommonDeviceActions`)**: Paridad 1:1 con `GestureAction` (17 acciones transversales + apps) que gafas, auriculares o dispositivos BT genéricos pueden ejecutar.
  - **Interfaces Propias y Diferenciadas de Configuración por Dispositivo**:
    - **Gafas AR (`GlassesSettingsActivity`)**: Control total del hardware propio de las gafas AR con persistencia dual en base de datos Room (`BluetoothDeviceEntity`) y `GlassesConfig`/`Prefs`:
      - Sincronización precisa de brillo HUD (niveles de hardware 1 a 5 con comando Flyme XR `set_brightness` en vivo y al guardar).
      - Volumen de audio de las gafas (0..15), Posición Standby de la pantalla (Centro, Superior, Inferior, Lateral), Tiempo de pantalla activa (3..60s) y Duración de notificaciones en el HUD (1..30s).
      - Modo de respuesta de IA propio (Solo voz, Solo pantalla HUD, Voz y HUD).
      - Switches de escucha activa continua, activación por voz (Wake word) y enrutamiento forzoso de micrófono SCO para Gemini.
      - Personalización profunda de gestos en las patillas táctiles ("patas": toque simple, doble toque, triple toque, deslizar adelante, deslizar atrás, pulsación larga) y comportamiento del **Botón de Acción de la montura** (1 toque corto muestra el HUD / Dashboard nativo de las gafas; mantener presionado invoca al Agente de IA configurado).
      - **Aislamiento Anticolisión de Botón Físico**: Desacoplamiento total entre el botón de la montura (`GlassGesture.ACTION_BUTTON`, keycodes `202`, `230` y `231`) y los sensores táctiles capacitivos. Cuenta con reclasificación del keycode `202` (emitido al pulsar 1 vez el botón de la montura) para desplegar el HUD nativo en vez de falsos disparos de doble toque/Google Assistant, consolidación de ruido mecánico `key_code: 200` (Down), ventana de supresión física ampliada a 3000ms (`PHYSICAL_BUTTON_SUPPRESSION_MS`), supresión dinámica de gestos táctiles y notificaciones externas entrantes mientras haya conversación activa con la IA (`AiConversation.isConversationActive`), y deduplicación bidireccional contra triggers concurrentes del firmware Flyme XR, eliminando por completo la sobreescritura del HUD, la ejecución de dos acciones consecutivas o disparos involuntarios de asistentes de terceros.
      - Guardado y lectura 100% confiables: restauración exacta de spinners y controles al reabrir la pantalla gracias al mapeo canónico de acciones y migración automática de `MYVU-GLASSES-01` al conectar MAC real.
    - **Auriculares y Periféricos Bluetooth (`HeadphoneSettingsActivity`)**: Personalización de 1, 2 y 3 toques, pulsación larga, selección entre el **Agente de Voz Aura (STT + API)** o asistentes externos (Gemini, Gemini Live, Asistente de teléfono), activación automática de `MyvuService.ACTION_START_HEADPHONE_SESSION` (`"Dispositivo Bluetooth activo"`) sin escanear gafas cuando están apagadas, señal sonora corta (*earcon*) en lugar de TTS para no contaminar el micrófono de Gemini, switches para **Micrófono Bluetooth para Gemini** y **Mantener Gemini Live con pantalla apagada**, síntesis de voz (TTS), lectura automática de notificaciones y **toggle independiente de escucha activa / diálogo continuo**.
    - **Ajustes Generales Centralizados (`SettingsActivity`)**: Conserva de forma estrictamente limpia los parámetros generales del sistema (modelos y endpoints de IA, STT, TTS, telemetría climática, copias de seguridad en la nube, perfil de usuario, logs y auto-bloqueo tras acciones). Todos los parámetros exclusivos del visor y hardware de las gafas fueron migrados a su interfaz propia.
  - **Interruptor Maestro de Servicios en Segundo Plano (`swMasterService` / `swSettingsMasterService`)**: Switch Material 3 presente tanto en el Dashboard de Gafas como en Ajustes Generales que permite activar o suspender globalmente la ejecución de servicios en segundo plano (`MyvuService`, watchdog en `WorkManager` y bucles de reintento de conexión Bluetooth) con un solo toque, ahorrando batería y evitando consumos innecesarios cuando no se usen los dispositivos.
  - **Garantía de IA 100% Autónoma (Standalone)**: Todas las funcionalidades de Inteligencia Artificial (Chat Aura con modelos locales/cloud, Libreta de Notas IA, Grabadora de Reuniones, Recordatorios y Resumen del Día "Mi Día") funcionan de manera autónoma directamente en el teléfono sin requerir gafas ni audífonos Bluetooth conectados, contando con acceso directo en el Dashboard (`btnOpenAiChat`) y en la barra superior del Chat.
  - **Desconexión Total Unificada (`TotalDisconnectHelper`)**: Botón universal de desconexión completa en Dashboard, menú lateral y panel de dispositivos que inactiva al 100% todos los servicios en segundo plano (`MyvuService`), cancela reconexión automática, escaneo pasivo, `ContextualHudWorker` y watchdog, libera canales de audio SCO y `MediaSession`, detiene `TextToSpeechHelper`, apaga sensores de salud, marca todos los periféricos en Room DB como desconectados y solo invoca `MyvuService` (`ACTION_STOP`) si existe conexión activa (usando `stopService` en frío sin arrancar el servicio).
  - **Protección Activa contra Fugas de Batería y Conexiones**: **Escucha activa deshabilitada por defecto en todos los dispositivos** (`activeListeningEnabled = false`) para evitar drenaje continuo del micrófono y DSP (~16.5%/h) con control individual por dispositivo; **supresión definitiva del bucle ping-pong RFCOMM** con cooldown inteligente de 15s (`SPP_COOLDOWN_MS`) y filtro anti-ráfagas ante peticiones pasivas `CMD_SPP_SERVER_REQUEST_CONNECT` (71/72) de Flyme XR; **RFCOMM estrictamente bajo demanda (`isRelayFeatureActive`)**, manteniendo el radio Bluetooth Classic (BR/EDR) suspendido cuando no se usa Trackpad o grabación de audio IA para permitir que el SoC de las gafas entre en Deep Sleep; **modo pasivo de ultra bajo consumo en `RelaySupervisor`**, respetando `sppServerSuspended` ante despertares no forzados (`wake(force = false)`); **entrega inmediata de notificaciones con latencia <50ms** vía canal BLE cuando el relay no está activo; **perfil cero en reposo sin dispositivos conectados** (`HealthService` batched 120s, `ContextualHudWorker`, `MediaSession`, proxies HFP/A2DP y `TextToSpeechHelper` con auto-cierre 120s completamente desactivados en reposo); **VAD adaptativo dinámico y watchdog de silencio** que finalizan la elocución a 1.2s del cese de voz (evitando esperar 20s); supresión de re-bursts cíclicos de inicialización en RFCOMM; watchdog automático de canales Bluetooth SCO para Gemini Live; receptor de pantalla apagada (`ACTION_SCREEN_OFF`) que suspende radios y libera canales de audio; timeout de seguridad de `10s` para búsquedas Bluetooth (con parada antes de Clean Switch) y apagado limpio de ejecutores en segundo plano.
  - **Configuración Aislada y Persistente en Room (`BluetoothDeviceEntity`)**: Cada dispositivo guarda de manera independiente sus capacidades y asociaciones de gestos.
  - **Gestos Táctiles y AVRCP Reales para Auriculares y BT (`HeadphoneGestureManager` + `MediaButtonReceiver`)**: Detección activa sin duplicados vía proxies `BluetoothProfile.A2DP`/`HEADSET` y `ACTION_CONNECTION_STATE_CHANGED`, migración automática de `HEADPHONES-DEFAULT` al dispositivo real, captura prioritaria de `MediaSession` (`reclaimMediaButtonPriorityIfIdle` al conectar/cambiar auricular, `AudioAttributes` `USAGE_MEDIA` + `CONTENT_TYPE_SPEECH`), soporte de `KEYCODE_MEDIA_PLAY`/`PAUSE`, enrutamiento configurable de `KEYCODE_MEDIA_NEXT`/`STEP_FORWARD` -> `tap2` y `KEYCODE_MEDIA_PREVIOUS`/`STEP_BACKWARD` -> `tap3` (TWS), ventana multi-toque adaptativa (`TAP_WINDOW_MS = 650ms`, commit `520ms` si `tap3 != NONE`, `350ms` si solo `tap2 != NONE`, `0ms` si ambos `NONE`), continuidad multi-toque tras *barge-in* de TTS, supresión anti-bucle en `MediaPlaybackHelper` y selector en `HeadphoneSettingsActivity` sin depender de placeholders ficticios.
  - **Manejo Granular de Notificaciones por Dispositivo (`DeviceNotificationMode`)**: Cada dispositivo Bluetooth permite configurar de forma personalizada el canal de entrega de alertas entrantes:
    - **Visual (HUD)**: Se proyecta en la pantalla microLED de las gafas inteligentes (silencioso, sin interrumpir con voz) si están disponibles y en `ConnectionState.READY`.
    - **Sonora (TTS)**: Se lee en voz alta por síntesis de voz (`TextToSpeechHelper`) hacia los audífonos o altavoces (filtrando estados efímeros como `"Sending…"` o barras de progreso).
    - **Ambos**: Visualización simultánea en pantalla HUD de las gafas y lectura hablada por voz TTS en los auriculares.
    - **Desactivadas**: Silencia completamente las alertas para ese dispositivo específico.
    - **Validación y Pruebas en Vivo**: Botones de prueba instantánea en Gafas AR (`btnTestGlassesNotification`), Auriculares Bluetooth (`btnTestNotification` y `btnTestVoice`) y Dashboard (`btnNotify`) para comprobar la recepción visual y auditiva sin esperar notificaciones reales.
  - **Enrutamiento Inteligente Multi-Dispositivo (`MirrorNotificationListener`)**: Analiza los periféricos activos conectados de manera desacoplada (incluyendo caché `getActiveGlasses()` si el enlace BLE acaba de quedar listo); si las gafas están `READY` y permiten entrega visual proyecta al HUD, y si un dispositivo conectado tiene entrega sonora reproduce *"De [App]: [Título]. [Texto]"* en los auriculares por TTS.
  - **Motor de Audio TTS y Enrutamiento Bluetooth A2DP (`TextToSpeechHelper` & `TtsPlayer`)**: Síntesis nativa para lectura de notificaciones, respuestas del asistente de IA y resúmenes con soporte de arranque en caliente (`context`), encolado en orden (`QUEUE_ADD`), `AudioAttributes` (`USAGE_MEDIA`) y transmisión forzada por `STREAM_MUSIC` hacia los transductores de las gafas MYVU, extendiendo el hold de audio al iniciar realmente la locución (`onStart`) y cerrando el binder tras `120s` de inactividad.
  - **Lectura de Notificaciones a Petición desde las Gafas (IPC `com.upuphone.ai.ttsengine`)**: Interceptación y despacho automático de eventos de lectura solicitados por el usuario desde el visor de las gafas (`com.tts.notification` y `com.tts.assistant`).
  - **Pipeline STT Optimizado y Transcripción sin Latencia**: Soporte nativo para Google/Android STT (`SttProvider.ANDROID`) con fallback transparente en app móvil, despacho inmediato de consulta al LLM en paralelo sin demoras de animación palabra por palabra, supresión de avisos residuales en inglés del firmware (`"Just a moment, please"`), identificación de idioma BCP-47 estricta, tiempos de silencio naturales (1.5s/1.2s), y optimización de audio VAD (`AudioOptimizer`, umbral 180 y 200ms de margen) que rescata fonemas y sílabas suaves en español sin truncamiento destructivo.
  - **Indicadores de Batería Reales en Tiempo Real (`BluetoothDeviceManager` & `InboundRouter`)**:
    - Extracción continua de nivel de batería desde el hardware de las gafas MYVU (`get_device_info`, `sync_glass_battery_info`), broadcasts de Android (`ACTION_BATTERY_LEVEL_CHANGED`), eventos HFP AT `+IPHONEACCEV` para auriculares Bluetooth, y consulta reflexiva a la API nativa de Android (`device.getBatteryLevel()`).
    - Persistencia automática en Room DB y actualización reactiva en `ChatActivity`, `GlassesSettingsActivity`, `HeadphoneSettingsActivity` y `DeviceManagementBottomSheet` sin porcentajes ficticios ni simulados.
  - **Hub Principal y Chat Compose (`HomeActivity` & `ChatActivity`)**: Navegación inferior vectorial limpia (**Hoy**, **Biblioteca**, **Agente**, **Ajustes**) con acceso directo a `ChatActivity` (cabecera compacta con píldora de dispositivo y ajustes, barra de skills rápidas, burbujas Markdown, adjuntos de imagen, dictado STT y envío con Enter).
  - **Sistema Unificado de Registro de Actividad y Crashes (`ActivityLogActivity` Compose)**:
    - **Filtros Ortogonales Fuente + Nivel (`LogFilter`)**: Chips independientes por origen (`Todos`, `Gafas`, `Bluetooth`, `IA`, `Sistema`) y severidad (`Todos`, `Error`, `Aviso`, `Info`, `Debug`) con contadores en tiempo real y pausa/reanudación en vivo.
    - **Visor de Crash Integrado (`CrashReporter`)**: Si existen archivos de crash en `filesDir/logs/`, muestra banner superior para inspeccionar, copiar o compartir el último fallo sin exportar manualmente.
    - **Inspección, Copia y Exportación**: Trazas colapsables con botón rápido de copia, copia de logs filtrados y exportación segura vía `FileProvider`.

  - **Patrón de Diseño Apple (iOS 18 Human Interface Guidelines - Cupertino Style)**:
    - **Inset Grouped Table Views**: Todas las pantallas de ajustes (`GlassesSettingsActivity`, `HeadphoneSettingsActivity`, `SettingsActivity`) estandarizadas con tarjetas agrupadas de esquinas redondeadas continuas (`16dp`/`14dp`), líneas divisorias finas de `0.5dp` (`ios_separator`) y cabeceras de sección en mayúsculas pequeñas.
    - **Selectores y Spinners Estilo Cupertino (`bg_ios_spinner`)**: Reemplazo de spinners planos sin flecha por componentes con fondo secundario y glifo de chevron desplegable `ic_ios_chevron_down` a la derecha.
    - **Controles Deslizantes con Iconos Inline**: Sliders de brillo de pantalla HUD y volumen flanqueados por iconos semánticos de mínimo y máximo (`ic_brightness_low`, `ic_brightness_high`) idénticos al Centro de Control de iOS.
    - **Normalización Ergonómica de Botones y Fuentes**: Botones táctiles con altura estándar de 48dp/52dp, insets normalizados (`insetTop="0dp"`, `insetBottom="0dp"`) que impiden deformaciones, desbordes o textos cortados al aumentar el tamaño de fuente del sistema por accesibilidad.
    - **Safe Area Insets Fluidos y Edge-to-Edge (`EdgeToEdgeHelper`)**: Integración dinámica de insets de ventana (`systemBars()` y `displayCutout()`) en todas las pantallas. En `ActivityLogActivity` y `NotesActivity`, las barras superiores se ajustan fluidamente a la barra de estado y al recorte del notch sin aplastar títulos ni controles (`minHeight="56dp"`), las listas mantienen `clipToPadding="false"` para evitar recortes, y los clusters flotantes (como el Speed Dial FAB de Notas) elevan sus márgenes automáticamente por encima de la barra de navegación por gestos del sistema Android.
    - **Paleta Semántica Dinámica iOS Day/Night**: Adaptación automática a modo claro (`#F2F2F7` / `#FFFFFF`) y modo oscuro (`#000000` / `#1C1C1E`) sin fondos estáticos o desajustes de contraste.
  - **Barra de Acceso Rápido a Funcionalidades de IA**: Botones de 1-toque en la pantalla principal para:
    - 📝 **Notas IA**: Abre la libreta y gestión de notas inteligentes.
    - 🎙️ **Grabar Reunión**: Dispara instantáneamente la grabación de reuniones con análisis de acuerdos y mapa mental.
    - ☀️ **Mi Día**: Sintetiza en voz y publica en chat el Daily Briefing ejecutivo.
    - ✅ **Mis Tareas**: Consulta rápida de pendientes.
    - 🎧 **Dispositivos**: Selector y gestor Bluetooth.

- **Interfaz Moderna**:
  - Construida 100% con **Jetpack Compose (BOM 2026.08.00) + Material Design 3 & `MyvuTheme`** (sin layouts XML de actividades/diálogos ni `EdgeToEdgeHelper`, usando `enableEdgeToEdge()` nativo en todas las Activities).
  - Modo pantalla de bloqueo (`LockScreenHelper`) para interactuar con las gafas sin desbloquear el teléfono.

---

## 🏗️ Arquitectura del Sistema

```mermaid
graph TD
    Glasses[Meizu Myvu AR Glasses] <--> |Bluetooth SPP / BLE| Transport[Transport Layer: BtConnection / BleManager]
    Transport <--> Protocol[Protocol Layer: TLV Codecs & Frame Handlers]
    Protocol <--> Service[Foreground Service: MyvuService]

    Service <--> Skills[Skills Engine: SkillManager]
    Service <--> Mirror[Notification Mirror Listener]
    Service <--> AutoSend[Accessibility Service: Auto-Send]

    Skills <--> AI[AI Engine: OpenAI / Claude / LiteLLM / Gemini]
    Skills <--> DB[(Room Database: Notes & Reminders)]
    Skills <--> External[System APIS: Contacts / Calendar / Location]

    Service <--> UI[UI Layer: Home, Connect, Chat, ActivityLog, Notes, Settings]
```

### Módulos del Código (`app/src/main/java/com/myvu/client/`)

| Paquete | Descripción |
|---|---|
| `transport/` | Gestión de conexiones Bluetooth SPP (RFCOMM) y BLE GATT (`BleTransport`, `GattQueue`, `BleHeartbeat`, `GlassesScanner`). |
| `protocol/` | Encoders/decoders TLV (Type-Length-Value), tramas binarias y protocolo de enlace. |
| `service/` | Servicios en segundo plano: `MyvuService`, `MirrorNotificationListener`, `AutoSendAccessibilityService`, `ServiceWatchdogReceiver` (WorkManager), `PassiveBleScanReceiver`. |
| `skills/` | Orquestador de habilidades (`SkillManager`, `BaseSkillHandler`) y handlers de negocio en `handlers/`. |
| `ai/` & `ai/pipeline/` | Motores de IA con tool calling nativo (`OpenAiClient`, `ClaudeClient`, `GeminiClient`, `AiHttpClient` TLS fail-closed, `TranslationSession`) y pipeline de micro-tareas (`SmallModelTaskPipeline`, `TextChunker`, `AudioChunker`, `TranscriptMerger`). |
| `recorder/` | Grabación de notas de audio, reuniones (`MeetingAudioRecorder`) y procesamiento de voz. |
| `reminder/` | Planificador de alarmas, `ReminderTimeParser` (fechas naturales/12h/24h) y recordatorios sincronizados con el HUD. |
| `database/` / `data/` | Entidades y repositorios Room (`NoteRepository`, `ReminderRepository`, `AppDatabase`). |
| `ui/` | Pantallas 100% Jetpack Compose + ViewModels (`home/`, `settings/`, `devices/`, `panel/`, `device/`, `log/`, `notifapps/`, `permissions/`, `common/DetailComposePanels.kt`, `components/MyvuComponents.kt`, `theme/MyvuTheme.kt`, `chat/ChatActivity`, `NotesActivity`, `NoteDetailActivity`, `VoiceRecorderActivity`, `RecordingDetailActivity`, `TrackpadActivity`, `GoogleOAuthActivity`). |

---

## 🧰 Catálogo de Habilidades (Skills Integradas)

Ubicadas en `app/src/main/assets/skills/built-in/`:

| Skill | Función |
|---|---|
| `ai-voice-recorder` | Graba audio de notas de voz y genera transcripciones/resúmenes. |
| `gemini-live-assistant` | Conversación interactiva con el asistente de Google Gemini en tiempo real. |
| `hud-navigation` | Proyección de direcciones y guiado GPS en el HUD de las gafas. |
| `smart-translate-hud` | Traducción en vivo proyectada en pantalla vía IA configurada (`TranslationSession`) con fallback HTTP. |
| `smart-ocr-scanner` | Escaneo y reconocimiento de texto óptico. |
| `create-note` / `create-reminder` | Creación rápida de notas y recordatorios sincronizados. |
| `call-contact` | Marcación rápida de contactos del teléfono mediante comandos de voz. |
| `voip-call` | Llamadas VoIP por WhatsApp, Microsoft Teams o Google Chat/Meet. |
| `send-whatsapp` / `send-telegram` | Redacción y envío asistido de mensajes instantáneos. |
| `health-summary` | Resumen de pasos diarios, nivel de estrés, ritmo cardíaco y actividad física. |
| `unread-notifications` | Resumen de notificaciones pendientes leídas en el HUD. |
| `weather-forecast` | Consulta meteorológica en tiempo real proyectada en el display. |
| `google-search` / `duckduckgo-search` | Respuestas rápidas de motores de búsqueda. |
| `app-media-control` | Control de NewPipe, OpenTune, Spotify, YouTube Music, saltar canciones y qué está sonando. |
| `code-calculator-math` | Resolución de cálculos matemáticos al instante. |
| `daily-briefing` | Resumen ejecutivo matutino ("Mi Día"): clima, agenda, tareas pendientes, avisos VIP y batería de gafas. |
| `routine-macros` | Macros contextuales de una frase: Modo Reunión (Zen + vibración), Conducción (brillo alto), Gimnasio y Noche. |
| `spatial-memory` | Memoria espacial para recordar dónde estacionó el auto ("¿dónde estacioné?") con cálculo de distancia y rumbo. |
| `shopping-checklists` | Gestión manos libres de listas de compras ("agrega pan a las compras", "tacha pan", "ver compras"). |
| `quick-location-dispatch` | Envío instantáneo de coordenadas GPS con enlace de Google Maps a contactos vía WhatsApp o Telegram. |

---

## 🚀 Requisitos y Compilación

### Requisitos del Entorno
- **JDK**: 21+ (p. ej. Temurin OpenJDK 21 en `~/.jdks/` o OpenJDK 25 en `/opt/jdk-25`; `build.sh` autodetecta `MYVU_JDK`, `JAVA_HOME`, `/opt/jdk-25`, `/usr/lib/jvm/default`, `~/.jdks/*`).
- **Bytecode Compatibilidad**: Java 21 (`sourceCompatibility = JavaVersion.VERSION_21`, `jvmTarget = "21"`).
- **Android SDK**: `compileSdk 37`, `targetSdk 36`, `minSdk 26`.
- **Gradle**: 9.9.2 con wrapper `./gradlew` (AGP 9.5.2, JDK 21+, Android SDK con plataforma 37).

### Comandos de Compilación

```bash
# Recomendado: script que genera los APK en dist/ con verificación de 16 KB (zipalign -c -P 16 4) y SHA256SUMS
./build.sh both --test      # opciones: debug | release | both   [--clean] [--test]

# Directo con Gradle: compilar APK en modo Debug
./gradlew assembleDebug

# Ubicación de los APKs resultantes:
# dist/myvu-<version>-debug.apk
# dist/myvu-<version>-release-unsigned.apk (o -release.apk con keystore.properties)

# Ejecutar pruebas unitarias
./gradlew testDebugUnitTest
```

Para generar versiones firmadas para producción, consultar la [Guía de Construcción y Despliegue](BUILD_INSTRUCTIONS.md).

---

## 📲 Instalación y Configuración en Android

Para instrucciones completas paso a paso, consulta la [Guía de Instalación y Configuración de Permisos](docs/ANDROID_SETUP_GUIDE.md).

### Instalación Rápida
```bash
# Instalar APK en el dispositivo y otorgar permisos estándar
adb install -r -g dist/myvu-0.3-debug.apk
```

### ⚙️ Permisos y Ajustes del Sistema Indispensables
1. **Permisos de la Aplicación** (`Ajustes -> Aplicaciones -> MyVU Client -> Permisos`):
   - **Dispositivos cercanos** (`BLUETOOTH_CONNECT`, `BLUETOOTH_SCAN`)
   - **Ubicación** (`ACCESS_FINE_LOCATION` para clima/navegación HUD/memoria espacial; `BLUETOOTH_SCAN` usa `neverForLocation`)
   - **Contactos** (`READ_CONTACTS`)
   - **Teléfono y SMS** (`CALL_PHONE`, `SEND_SMS`)
   - **Cámara** (`CAMERA` - para linterna y OCR)
   - **Micrófono** (`RECORD_AUDIO`)
   - **Calendario** (`READ_CALENDAR`, `WRITE_CALENDAR`)
2. **Acceso a Notificaciones** (`Ajustes -> Notificaciones -> Acceso a notificaciones`): Activar **MyVU Client** para proyectar alertas y mensajes en el HUD.
3. **Servicio de Accesibilidad** (`Ajustes -> Accesibilidad -> MYVU Auto-Send Assistant`): Activar para permitir el envío automático de WhatsApp, Telegram y SMS sin pulsar la pantalla (salida de costo `0` IPC y guardia silenciosa `hasPendingUnlockAutomation()` en `USER_PRESENT` sin automatización ni sesión Live activa, `try/catch` global, validación de coordenadas dentro de pantalla visible, `MAX_BFS_NODES = 160` en mensajería / `MAX_BFS_GEMINI_NODES = 420` con filtro `isVisibleToUser` en Gemini y throttle de `120ms`).
   - *Watchdog proactivo*: Si actualizas la app y Android apaga el servicio, la app te notificará inmediatamente y mostrará un banner de reactivación en el Dashboard.
   - *Auto-activación opcional vía ADB*: El manifiesto no declara `WRITE_SECURE_SETTINGS`; si deseas auto-reactivación tras updates, puedes otorgarlo manualmente una única vez vía ADB:
     ```bash
     adb shell pm grant com.myvu.client android.permission.WRITE_SECURE_SETTINGS
     ```
     La app podrá reactivarse automáticamente tras actualizaciones o reinicios mientras mantenga dicho permiso.
4. **Desbloqueo Extendido / Smart Lock** (`Ajustes -> Seguridad -> Desbloqueo extendido -> Dispositivos de confianza`): Añadir las gafas **MYVU** para permitir el envío de WhatsApp/Telegram y control de apps con el teléfono en el bolsillo sin requerir PIN.
5. **Asistente Digital Predeterminado** (`Ajustes -> Aplicaciones -> Aplicaciones predeterminadas -> Aplicación de asistente digital`): Seleccionar **MyVU Client**.
6. **Batería sin Restricciones** (`Ajustes -> Aplicaciones -> MyVU Client -> Batería`): Seleccionar **Sin restricciones** para evitar que Android mate el servicio en reposo.
7. **Escucha y Ahorro de Batería** (`Ajustes -> Escucha y Ahorro de Batería`): La **Escucha activa continua** y la **Activación por voz (Wake word)** vienen desactivadas por defecto para optimizar la batería de las gafas (~16.5% de ahorro estimado por hora). Además, el cliente incluye filtrado de tramas obsoletas en init burst, heartbeat BLE adaptativo (`20s`/`25s`/`30s` en reposo profundo tras `60s`) y guardia de enlace, prioridad BLE `BALANCED` durante el burst inicial y `LOW_POWER` en reposo tras `3s`, conexión clásica HFP/A2DP diferida tras ECDH, escaneo pasivo por `PendingIntent` sin sondeo periódico activo, detección de estado de adaptador BT (`ACTION_STATE_CHANGED`), sensores de salud batched (`120s`) activados solo con dispositivo conectado, `MediaSession`/`TextToSpeechHelper` (con auto-apagado tras `120s` de inactividad)/`ContextualHudWorker` bajo demanda, arranque consciente en `BootReceiver` y watchdog `WorkManager` cada 60 min (solo con BT encendido).
8. **Gestos Táctiles en Patilla (Touchpad)** (`Ajustes -> Gestos de la Patilla Táctil`):
   - **Doble Toque Predeterminado**: Lanza **Gemini (Asistente / App)** o **Gemini Live (Conversación)** despertando y desbloqueando el teléfono automáticamente.
   - **Enrutamiento Directo de Micrófono SCO**: Activa por defecto el micrófono integrado de las gafas Meizu MYVU (`AudioDeviceInfo.TYPE_BLUETOOTH_SCO`).
   - **Modo Escucha Inmediato y Auto-Click Dual**: En modo Asistente normal, la app abre Gemini y activa automáticamente el micrófono mediante el servicio de accesibilidad (`canPerformGestures="true"`, exploración BFS de hasta 420 nodos visibles y doble despacho Compose Action + DispatchGesture por coordenadas) para que puedas hablar de inmediato. En modo **Gemini Live**, abre directamente Gemini con audio Bluetooth listo, pulsa automáticamente el botón *Live* (con ventana de gracia `6s`) y mantiene el canal de audio SCO permanentemente abierto manos libres sin interrupción.
   - **Auto-Bloqueo de Pantalla Parametrizable**: Temporizador configurable en Ajustes (15s a 300s, por defecto **60s / 1 min**) que apaga y bloquea automáticamente la pantalla tras ejecutar acciones desde las gafas, protegiendo el móvil en el bolsillo y ahorrando batería.
   - **Detección Táctil Optimizada**: Debounce ágil a 200ms, ventana ampliada de toques (`30ms..1100ms` doble / `1350ms` triple), confirmación diferida de 350ms (`TapScheduler`) cuando hay doble o triple toque configurado, sincronización por timestamps de hardware de las gafas y resolución por dispositivo (`BluetoothDeviceManager.getActiveGlasses()`).

---

## 📖 Documentación Adicional

- [Guía de Instalación y Permisos en Android](docs/ANDROID_SETUP_GUIDE.md): Paso a paso detallado para configuración de permisos estándar y especiales.
- [Arquitectura Técnica y Protocolos](docs/ARCHITECTURE.md): Explicación detallada de frames TLV, enlace Bluetooth y motor de habilidades.
- [Registro de Memoria y Contexto](docs/PROJECT_MEMORY.md): Bitácora de decisiones, historial de ajustes y memoria persistente.
- [Planes de Implementación](docs/superpowers/plans/): Planes arquitectónicos por feature o tarea.
- [Guía de Compilación de APK](BUILD_INSTRUCTIONS.md): Pasos para firmar y desplegar versiones de producción.

---

## 📄 Licencia

Este proyecto está bajo la Licencia Apache 2.0. Consulta el archivo `LICENSE` para más detalles.
