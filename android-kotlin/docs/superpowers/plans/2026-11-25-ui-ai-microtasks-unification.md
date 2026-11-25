# Plan: Unificación UI Compose, Limpieza de Opciones, Logs/Conexión Pro y Micro-Tareas IA

## Contexto y Objetivo
Transformar **MYVU Client** en un **Agente de IA proactivo** con una **UI 100% unificada en Jetpack Compose** (eliminando las 8 pantallas XML heredadas y sus ~21 layouts/menus obsoletos), reduciendo ruido y opciones duplicadas/sin uso, mejorando radicalmente **gestión de logs** y **conexión de dispositivos**, y rediseñando todos los flujos de IA (**STT, TTS, resúmenes, notas/reuniones, traducción, agenda/recordatorios y agente**) en **micro-tareas pequeñas (chunking + map-reduce + unificación)** para que modelos pequeños/locales respondan con alta precisión sin truncamientos ni fallos de JSON.

> [!IMPORTANT]
> **Gatekeeper (`AGENTS.md`)**: Este plan requiere aprobación explícita del usuario antes de modificar código (`[ESPERANDO APROBACIÓN DEL USUARIO PARA EJECUTAR WRITER]`).

---

## Fase 1 — Design System Unificado (`MyvuTheme` + Componentes Compartidos)
Archivos clave: `ui/theme/MyvuTheme.kt`, `ui/components/SettingsComponents.kt`, `ui/components/MyvuComponents.kt` (nuevo), `ui/home/HomeActivity.kt`, `ui/home/HomeTab.kt`.

1. **Tokens Semánticos Light/Dark (`MyvuTheme.kt`)**:
   - Extender esquema Cupertino + Material 3 con tokens semánticos vía `CompositionLocal` (`MyvuColors`): `success` (`#34C759` / `#30D158`), `warning` (`#FF9500` / `#FF9F0A`), `danger` (`#FF3B30` / `#FF453A`), `info` (`#007AFF` / `#0A84FF`), `surfaceSubtle`, `cardBorder`, tipografía consistente y radios (`16.dp` cards, `12.dp` pills/inputs).
   - Leer `Prefs.themeMode(ctx)` correctamente en Compose si aplica junto a AppCompat night mode.
2. **Librería Compartida `MyvuComponents.kt`**:
   - `MyvuTopBar(title, subtitle?, onBack?, actions)` reemplazando los `"‹ Atrás"` de texto crudo por iconos vectoriales consistentes (`Icons.AutoMirrored.Rounded.ArrowBack` / Material Symbols).
   - `MyvuSearchField`, `StatusPill` (punto animado/color + estado + batería), `SeverityBadge` (`ERROR`/`WARN`/`INFO`/`DEBUG`), `ActionBanner` (errores accionables con reintento), `EmptyStateCard` (icono + título + acción sugerida), `QuickActionChip`.
3. **Navegación Principal (`HomeActivity.kt` & `HomeTab.kt`)**:
   - Reemplazar emojis crudos (`"🏠"`, `"📚"`, etc.) de `NavigationBar` por iconos vectoriales reales con estados `selected/unselected` y soporte limpio de edge-to-edge.

---

## Fase 2 — Limpieza de Opciones Sin Uso, Logs Pro, Dispositivos Pro y Migración XML -> Compose
### 2.1 Eliminación de Opciones Sin Uso, Duplicados y Ruido
- **`ui/chat/ChatSidebarBottomSheet.kt` + `res/layout/fragment_chat_sidebar.xml`**: Eliminar (duplicado huérfano/heredado del chat y drawer).
- **`res/menu/menu_navigation_drawer.xml` + `nav_header_drawer.xml`**: Eliminar Drawer lateral de `ChatActivity` (duplica pestañas de `HomeActivity` y `MoreScreen`); reemplazar por TopBar limpia con selector de sesión/historial, nueva charla, voz y acceso rápido a dispositivo activo.
- **`ui/panel/GlassPanelContent.kt`**:
  - Quitar clutter de prueba/duplicación de la vista principal: `"Notificación de prueba"`, campo suelto `"Teleprompter"` y `"Navegación (Destino vacío = demo)"` (mover diagnóstico/pruebas opcionales de HUD a una hoja colapsable de diagnóstico o eliminarlos si no aportan al flujo diario).
  - Quitar los 6 links duplicados `"Ir a"` y las vistas previas duplicadas de `"Notas recientes"` / `"Próximos recordatorios"` (ya viven en *Hoy* y *Biblioteca*).
  - Mover campo crudo `"Dirección MAC (opcional)"` a diálogo/opción avanzada de dispositivo para mantener la tarjeta de conexión limpia.
- **`ui/home/MoreScreen.kt` y `ui/settings/SettingsPages.kt`**:
  - Eliminar rutas duplicadas: dejar `"Asistente de IA"` en un único lugar lógico, `"Registro de actividad"` bajo *Sistema* (no repetido 3 veces), y centralizar `"Conexión en segundo plano"` en *Dispositivos* / *Servicios*.
  - En `SettingsActivity.leave()`: si `isTaskRoot`, volver a `HomeActivity` en vez de `ChatActivity`.

### 2.2 Mejora Completa de Gestión de Logs (`ActivityLogActivity`, `ActivityLogViewModel`, `LogFilter`, `LogBus`)
- Separar **Filtro de Fuente** (`Todos`, `Gafas`, `Bluetooth`, `IA`, `Sistema`) de **Filtro de Nivel** (`Todos`, `Errores`, `Avisos`, `Info`, `Debug`) con contadores en vivo.
- Añadir **barra de resumen de salud / crashes**: si existen archivos en `CrashReporter.logFiles()`, mostrar banner superior directo para previsualizar, copiar o compartir el último crash sin tener que exportarlo a ciegas.
- Mejorar tarjetas de log: badge de severidad, chip de fuente/dispositivo, timestamp thread-safe (`DateTimeFormatter` o `ThreadLocal`), expansión de stacktrace con botón `"Copiar traza"`, indicador visual **En Vivo / Pausado**, botón rápido `"Copiar filtrados"` además de `"Compartir"` y `"Limpiar"`.

### 2.3 Mejora Completa de Conexión de Dispositivos (`DevicesContent`, `DevicesActivity`, `ConnectActivity`, `DeviceManagementBottomSheet`)
- **Tarjeta Hero de Dispositivo Principal**: muestra nombre, tipo (Gafas / Audífonos), estado de conexión (`Conectado`, `Reconectando`, `En espera`), batería en tiempo real, y botón primario contextual (`Conectar` / `Panel HUD` / `Configurar` / `Desconectar`).
- **Sección Emparejados y Cercanos Unificada**: separación clara entre dispositivo activo, otros emparejados y descubrimiento BLE con feedback visual de escaneo, sin menús crípticos (`⋯` reemplazado por icono `MoreVert` + hoja/menú claro).
- **`ConnectActivity` (`GlassPanelContent`)**: enfocado en estado de gafas + controles rápidos útiles (Wi-Fi, Modo Zen, Detección de uso, Touchpad música, Modo avión, Reflejo de notificaciones, Posición standby, Trackpad y Ajustes de gafas).

### 2.4 Migración de las 8 Pantallas XML Restantes a Jetpack Compose + `MyvuTheme`
Migrar y eliminar layouts XML (`activity_*.xml`, `bottom_sheet_record_meeting.xml`, `dialog_edit_*.xml`, `item_*.xml`):
1. **`ChatActivity.kt`** -> Compose (`ChatScreen` + `ChatViewModel` o estado reactivo): burbujas modernas Markdown, selector de modelo/sesión en modal sheet, preview de imagen adjunta, barra inferior unificada texto + micrófono STT + cámara/galería + indicador de herramientas ejecutadas (`ExecutedToolAction` pills).
2. **`NotesActivity.kt`** -> Compose (`NotesScreen`): filtros rápidos (*Todo*, *Notas*, *Recordatorios*, *Tareas*), búsqueda en vivo, FAB unificado (+ Nota / + Recordatorio / + Tarea / 🎙️ Grabar), diálogo Compose para crear/editar tareas y recordatorios.
3. **`NoteDetailActivity.kt`** -> Compose (`NoteDetailScreen`): pestañas limpias *Contenido*, *Resumen IA*, *Tareas*, *Mapa Mental*, con progreso paso a paso por micro-tareas y edición/adjuntos Compose.
4. **`VoiceRecorderActivity.kt`** + **`LiveRecordingBottomSheet.kt`** -> Compose (`VoiceRecorderScreen` + modal Compose de grabación en vivo con waveform Canvas, categoría, pausa/reanudar, guardar y disparar transcripción chunked).
5. **`RecordingDetailActivity.kt`** -> Compose (`RecordingDetailScreen`): reproductor de audio con velocidad (`0.75x..2x`), progreso real de chunking STT/resumen, pestañas *Transcripción*, *Resumen*, *Tareas*, *Mapa Mental*.
6. **`TrackpadActivity.kt`** -> Compose (`TrackpadScreen`): superficie táctil Compose (`pointerInput` con detección de tap, doble tap, long press y swipe direccional + feedback háptico + estado de conexión unificado).
7. **`GoogleOAuthActivity.kt`** -> Compose (`GoogleOAuthScreen`): `TopBar` unificada + banner de estado + `AndroidView(WebView)`.
8. Eliminar todos los XML layouts/menus obsoletos (`activity_chat.xml`, `activity_notes.xml`, etc.) tras verificar 0 referencias en código/tests/manifest.

---

## Fase 3 — Arquitectura IA Basada en Micro-Tareas para Modelos Pequeños + Agente Proactivo
Nuevo paquete modular: `android-kotlin/app/src/main/java/com/myvu/client/ai/pipeline/`

### 3.1 Descomposición de Texto y Map-Reduce (`TextChunker.kt` + `SmallModelTaskPipeline.kt`)
- **`TextChunker`**:
  - Divide cualquier texto largo en bloques respetando párrafos y oraciones (`chunkSize` configurable, p.ej. `1600–2000` chars para análisis LLM, `500` para traducción, `220–360` para TTS) con `overlapChars` opcional para no cortar ideas.
  - **Adiós truncamiento ciego** (`startPart ... TRUNCADO ... endPart` eliminado en `MeetingAiProcessor`).
- **`SmallModelTaskPipeline`** (reemplaza los prompts monolíticos 5-en-1 de `MeetingAiProcessor` y `NoteAiProcessor`):
  - **Micro-tarea A (Solo Audio -> Texto)**: transcripción por fragmentos (ver 3.2).
  - **Micro-tarea B (Map por Chunk)**: cada fragmento de 1600–2000 chars recibe un prompt corto y específico (~3–5 líneas de instrucción):
    - extraer `bullets` clave y `decisions` en lista simple o JSON mínimo;
    - extraer `action_items` del fragmento (`task`, `owner`, `deadline`).
  - **Micro-tarea C (Reduce — Unificación de Resumen)**: unifica los bullets de todos los fragmentos en un resumen ejecutivo coherente (si hay muchos fragmentos, hace *tree-reduce* jerárquico manteniendo siempre el prompt dentro de la ventana segura del modelo pequeño).
  - **Micro-tarea D (Diarización / Limpieza ligera por Chunk, opcional en reuniones)**: limpia repeticiones y etiqueta hablantes por fragmento, luego une en orden.
  - **Micro-tarea E (Síntesis de Tareas Unificadas)**: deduplica tareas similares entre chunks y normaliza fechas/responsables.
  - **Micro-tarea F (Mapa Mental Mermaid)**: genera `mindmap` a partir del resumen unificado compacto (prompt corto, sin ruido).
  - **Micro-tarea G (Etiquetas)**: sugiere 2–4 tags desde el resumen unificado.
  - **Resiliencia por micro-tarea**: si un chunk o micro-tarea falla por timeout/rate-limit, reintenta con proveedor de respaldo (`getFallbackAiClient`) antes de degradar solo esa micro-tarea sin perder el resto del progreso, reportando `onProgress("Procesando parte X/N...")`.

### 3.2 Transcripción de Audio por Fragmentos (`AudioChunker.kt` + `TranscriptMerger.kt`)
Archivos: `ai/pipeline/AudioChunker.kt`, `ai/pipeline/TranscriptMerger.kt`, `ai/OpenAiTranscriptionClient.kt`, `ai/WhisperLocalClient.kt`, `ai/MeetingAiProcessor.kt`, `ai/VoiceNoteRecorder.kt`.
- **`AudioChunker`**:
  - Para PCM directo (`transcribe(pcm, sampleRate, channels)`): divide en ventanas de ~`45–60s` con `1.5s` de solapamiento (buscando energía mínima/silencio cerca del corte).
  - Para archivos `.m4a`/`.mp3`/`.aac`/`.wav` largos (`MeetingAudioRecorder` / `VoiceNoteRecorder`): decodifica vía `MediaExtractor` + `MediaCodec` a PCM 16kHz mono en streaming o temporal WAV por segmentos de ~`60s` (`<= 2MB` por petición HTTP) — si `MediaCodec` no aplica en tests JVM o archivo ya es pequeño (`< 1.5 MB` / `< 60s`), envía directo en 1 chunk.
- **`TranscriptMerger`**: une las transcripciones de cada segmento eliminando duplicación en bordes mediante coincidencia de sufijo/prefijo por palabras (case-insensitive, normalizando puntuación).
- **Fixes clave en STT**:
  - Usar `Prefs.userLocale(context).language` en `OpenAiTranscriptionClient` / `MeetingAiProcessor` (quitar `"es"` hardcodeado).
  - Respetar `Prefs.ignoreSsl(context)` en `WhisperLocalClient` y `HttpTtsClient` (quitar bypass SSL incondicional).

### 3.3 Voz a Texto (TTS) por Micro-Fragmentos en Streaming (`TtsPlayer.kt`, `TextToSpeechHelper.kt`, `HttpTtsClient.kt`)
- **HTTP TTS (`HttpTtsClient` + `TtsPlayer`)**:
  - Divide el texto normalizado con `TextChunker` en bloques de `<= 360` caracteres por oración/cláusula.
  - Sintetiza el **chunk 1 inmediatamente** y lo reproduce en `MediaPlayer` mientras en paralelo pre-sintetiza el **chunk 2, 3...** en cola (`pipelined prefetch`).
  - Cancela limpiamente por `requestGeneration` si el usuario interrumpe o inicia nueva consulta; fallback por chunk a Android TTS si HTTP falla.
- **System TTS (`TextToSpeechHelper`)**:
  - Divide textos largos en fragmentos `<= 240` chars (siempre debajo de `TextToSpeech.getMaxSpeechInputLength()`) con un único ciclo limpio de `SpeechAudioSession` ducking cubriendo toda la secuencia.

### 3.4 Traducción por Micro-Lotes + Unificación (`TranslationSession.kt` + `SmartTranslateHudHandler.kt`)
- `TranslationSession.translateAndPush`:
  - Divide texto largo en micro-lotes de oraciones (`<= 450` chars).
  - Traduce cada micro-lote con contexto mínimo (última frase previa como referencia) usando proveedor principal o fallback (`groq`/`openai`/`claude`/`nvidia`) antes de caer a HTTP Google Translate.
  - Unifica la traducción completa en orden y envía páginas limpias al HUD (`HudMessageQueue`).

### 3.5 Optimización de Agente, Recordatorios, Rutinas, Agenda y Proactividad (`TodayScreen` + `ContextualHudEngine`)
- **`AgenticToolExecutor.kt`**:
  - Mejorar `pruneToolsForQuery` para modelos pequeños (máximo `6–8` herramientas altamente relevantes por intención, sin saturar el contexto con herramientas web cuando es acción local clara; fallback limpio si el modelo pequeño devuelve JSON con comillas/bloques markdown envueltos).
- **`ReminderTimeParser.kt` & `CreateReminderHandler.kt`**:
  - Soportar lenguaje natural común: `"en X minutos/horas/días"`, `"hoy HH:mm"`, `"mañana HH:mm"`, `"pasado mañana HH:mm"`, formato 12h `"7:30 pm"` / `"9 am"`, `"YYYY-MM-DD HH:mm"`.
  - Retornar resultado estructurado (`ParsedReminderTime(millis, usedFallback)`) para avisar explícitamente al usuario si no se entendió la hora; usar `Prefs.userLocale(context)` al formatear fechas.
- **`SmartAgendaPlannerHandler.kt`**:
  - Reemplazar las horas libres hardcodeadas (`10:30 AM`, `03:30 PM`) por **cálculo real de huecos libres** entre eventos del `CalendarContract` (dentro de horario laboral configurable, p.ej. 08:00–19:00), detectando conflictos/traslapes reales y soportando `"hoy"`, `"mañana"`, `"pasado mañana"` y días de la semana.
- **`ScheduleRoutineHandler.kt`**:
  - Mejorar `parseTime` para soportar `"7 am"`, `"7:30 pm"`, `"20:00"` y localización de salida con `Prefs.userLocale(context)`.
- **Agente Proactivo (`ContextualHudEngine.kt`, `ContextualHudWorker.kt`, `TodayViewModel.kt`, `TodayScreen`)**:
  - Enriquecer `HudContext` con: `overdueRemindersCount`, `nextMeetingTitle`, `nextMeetingInMin`, `pendingTasksCount`.
  - Generar sugerencias proactivas accionables tanto en la pantalla **Hoy** (tarjetas inteligentes: reunión próxima en <30 min con acción rápida *Preparar/Grabar*, recordatorios vencidos con acción *Revisar*, resumen matutino/vespertino con 1 toque) como en **HUD** (respetando intervalo mínimo, cooldown y **cero consumo BLE cuando no hay dispositivos conectados**).

---

## Fase 4 — Verificación, Seguridad, Docs y Memoria
1. **Pruebas Unitarias Nuevas y Existentes**:
   - `TextChunkerTest`, `TranscriptMergerTest`, `SmallModelTaskPipelineTest` (mock `AiClient` verificando map-reduce, tree-reduce, fallbacks por micro-tarea y cero pérdida del centro del texto).
   - `ReminderTimeParserTest` (12h/24h, mañana, pasado mañana, relativo, fallback explícito).
   - `SmartAgendaPlannerGapTest` (cálculo real de ventanas libres y detección de conflictos).
   - `LogFilterTest` (filtros combinados fuente + nivel + crash info).
   - `ContextualHudEngineTest` (nuevas tarjetas proactivas de reunión/vencidos + cooldowns).
   - `TranslationSessionTest` y `TtsChunkingTest`.
2. **Compilación y Checks**:
   - `./build.sh both --test` (unit tests + debug + release APKs + 16KB check).
   - `rtk ./gradlew lintDebug` (0 errores nuevos).
   - `rtk trivy fs --scanners vuln,secret,misconfig .`.
3. **Documentación y Cierre**:
   - Actualizar `README.md`, `android-kotlin/README.md`, `android-kotlin/docs/ARCHITECTURE.md`, `android-kotlin/docs/PROJECT_MEMORY.md`.
   - Ejecutar `rtk codegraph sync`.

---

`[ESPERANDO APROBACIÓN DEL USUARIO PARA EJECUTAR WRITER]`
