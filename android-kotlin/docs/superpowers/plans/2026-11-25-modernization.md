# Plan: Myvu Client android-kotlin — UI, Android 15/16, BLE, logs, errores, IA, build

## Context
App Views/XML (HomeActivity + 4 fragments, SettingsActivity 1100 líneas, Glasses/Headphone settings casi duplicadas), targetSdk 35, deps ya recientes, sin R8, LogBus sin diferencia debug/release, ConnectionManager de un solo dispositivo, IA con bugs de config. Objetivo: UI simple (Compose), Android 15/16, BLE/batería, logs útiles, errores, IA más útil, deps actualizadas, `build.sh`.
Decisiones usuario: migrar a Compose (incremental, interop con Views), compile/target 36, IA nueva = HUD proactivo, memoria+personas, traducción/reuniones.

## Fase 0 — Docs/memoria (CLAUDE.md protocolo)
- Plan copia en `docs/superpowers/plans/`; al final actualizar `README.md`, `docs/ARCHITECTURE.md` (§11/12 desactualizados), `docs/PROJECT_MEMORY.md`; `codegraph sync`.
- Rama git nueva; commits por fase.

## Fase 1 — Build, deps, SDK 36, `build.sh`
- `gradle/libs.versions.toml`: subir AGP/Kotlin/KSP/Gradle/libs a última estable (verificar con `./gradlew dependencyUpdates` o maven). Añadir Compose BOM + plugin `kotlin-compose`, material3, activity-compose, lifecycle-viewmodel-compose, navigation-compose.
- `app/build.gradle.kts`: compile/target 36; buildTypes `debug` (applicationIdSuffix `.debug`, debuggable, `BuildConfig.DEBUG`) y `release` (R8 `isMinifyEnabled`+`isShrinkResources`, reglas en `proguard-rules.pro` para Room/reflexión de `GlassesConfig`, firma vía `keystore.properties`).
- `build.sh` (raíz de `android-kotlin/`; envuelve/reemplaza `scripts/build-apk.sh`): `./build.sh debug|release|both [--clean] [--test]`, detecta JDK/SDK, `set -euo pipefail`, copia APK a `dist/` con SHA256SUMS, avisa si falta keystore (release sin firmar).
- Verificación 16KB: `zipalign -P 16` / revisar .so del APK.

## Fase 2 — Android 15/16 y robustez de servicio
Archivos: `AndroidManifest.xml`, `core/ServiceKeepAliveHelper.kt`, `service/ServiceWatchdogReceiver.kt`, `service/BootReceiver.kt`, `service/MyvuService.kt`, `core/EdgeToEdgeHelper.kt`.
- FGS: añadir tipo `microphone` + `FOREGROUND_SERVICE_MICROPHONE` (grabación en background); capturar `ForegroundServiceStartNotAllowedException`; watchdog con WorkManager/alarma exacta permitida en vez de `set()` inexacto; `onTimeout` si aplica.
- Quitar filtros `POWER_CONNECTED`/`USER_PRESENT` muertos; `BootReceiver` exported=false salvo necesario; ubicación `maxSdkVersion=30` si no se usa para clima; quitar `WRITE_SECURE_SETTINGS`/`USE_EXACT_ALARM` redundantes (verificar uso).
- Edge-to-edge en todas las Activities (Trampoline/OAuth), `enableOnBackInvokedCallback=true`, network security config sin user CAs en release.
- `ACTION_START` no fuerza `setAutoReconnectEnabled(true)`.

## Fase 3 — Bluetooth y batería
Archivos: `transport/ble/GlassesScanner.kt`, `BluetoothDeviceManager.kt`, `ConnectionManager.kt`, `BleHeartbeat.kt`, `AudioProfiles.kt`, `Bonding.kt`.
- `ScanFilter` (UUID 0x0bd3 / MAC conocida) en ambos scanners; detener `startDiscovery()` clásico al encontrar target; scan LOW_POWER por defecto, LOW_LATENCY solo en emparejado inicial.
- Reconexión: reaccionar a `ACTION_STATE_CHANGED`/ACL_CONNECTED y a scan pasivo con filtro (PendingIntent scan) en vez de 144 intentos/día; backoff conservado.
- `requestConnectionPriority` LOW_POWER en idle, BALANCED/HIGH en transferencia (OTA/audio) y volver.
- Multi-dispositivo: `targetMac` por dispositivo activo con cambio limpio (reconstruir `AudioProfiles`), estado por dispositivo expuesto a UI; unregister garantizado en `Bonding`/`AudioProfiles`; validar wake locks con timeout.

## Fase 4 — Logging y errores
- `core/LogBus.kt`: nivel por build (`BuildConfig.DEBUG`): debug = trace + tags estructurados (módulo, MAC truncada, correlación por sesión de conexión); release = solo I/W/E, sin trace; redacción (tokens, emails, MAC, texto de notificaciones); arreglar race `ENTRIES`/`BUFFER`; clasificación de fuente por tag explícito en vez de regex; formateador sin lock. Migrar los 5 `Log.*` directos.
- `ActivityLogActivity`: filtros por módulo/nivel, exportar log (debug).
- `CrashReporter`: no tragar excepciones en release (delegar al handler por defecto); logs de crash en almacenamiento interno.
- Errores: ampliar `AppError`/`attempt()` a Connection/AI/Transport; reemplazar `catch {}` vacíos en scanner/conexión por `LogBus.w` mínimo; superficie central única (Snackbar/estado en UI + texto de notificación FGS) con acción "Reintentar"; reemplazar Toasts de error.

## Fase 5 — UI Compose (incremental, interop)
Estrategia: Compose en `ComposeView` dentro de fragments/Activities existentes; migrar por pantalla, sin big-bang. Tema M3 compartido (`ui/theme`).
Orden: (1) `MoreFragment` → lista jerárquica; (2) `SettingsActivity` partido en secciones (IA, Voz, Notificaciones, Cuenta/Respaldo) con modo Básico/Avanzado (claves, VAD, parámetros ocultos); (3) pantallas Gafas/Audífonos con componentes compartidos (`GestureConfigSection`, selector de acción en diálogo, no spinners); (4) `DevicesActivity`/`ConnectActivity`/`DeviceManagementBottomSheet` unificados en un flujo "Mis dispositivos" (tarjeta por dispositivo: batería, estado, ajustes); (5) Home/Today. Chat/Notas/Grabadora quedan en XML (fuera de alcance salvo tema).
- Ajustes: `core/Prefs.kt` expuesto vía repositorio/StateFlow para Compose; unificar persistencia duplicada de gafas (Room vs `GlassesConfig`); `BackupManager` sigue compatible.
- Config IA: selector de proveedor/modelo con lista, botón "Probar conexión", validación de clave, personas.

## Fase 6 — IA
Archivos: `ai/AiProvider.kt`, `AiHttpClient.kt`, `AiConversation.kt`, `Prefs.kt` (system prompt), `skills/`, `routines/`.
- Bugs: modelo vacío usa `provider.displayName` (`AiHttpClient.kt:26`) → `defaultModel`; default de proveedor consistente; actualizar modelo Claude por defecto.
- Tool-calling para Claude y OpenAI (hoy solo `LocalAiClient`), eliminando ruta legacy `[SKILL:]` cuando haya soporte.
- Memoria multi-turno (ventana + resumen) por sesión de voz; personas seleccionables (Aura, Conciso, Traductor, etc.) con locale/moneda configurables (hoy hard-coded es-CO/COP); fallback entre proveedores en voz (reusar `MeetingAiProcessor.getFallbackAiClient`); retry en timeouts.
- HUD proactivo: `ContextualHudEngine` (reglas por rutina/hora/agenda/batería/notificaciones → tarjetas cortas vía `AiProtocol`/`AiResponseDelivery`, con límite de frecuencia y opt-in); reutiliza `RoutineStore`, daily briefing, resumen de notificaciones.
- Traducción en vivo: subtítulos en HUD sobre `TranslationSession`; reuniones: resumen + acciones/tareas post-reunión en `MeetingAiProcessor` guardando en notas/recordatorios.
- Visión con cámara de gafas: fuera de alcance (no elegida).

## Verificación
- `./build.sh both --test` (tests existentes JUnit/Robolectric; añadir tests de LogBus redacción, `AppError`, ScanFilter/backoff, personas/memoria, HUD engine).
- Lint: `./gradlew lint` (lint por defecto del proyecto). `trivy fs .` por regla de sesión.
- Manual en dispositivo Android 15/16: conectar/desconectar gafas, background mic recording, boot/watchdog, consumo (`adb shell dumpsys batterystats`), `adb logcat` en debug vs release, APK release R8 funcional (reflexión `GlassesConfig`).

## Riesgos
- Compose + R8 + SDK 36 + deps en una pasada: commits por fase, `./build.sh` verde antes de seguir.
- Sin dispositivo/gafas en CI: validación BLE solo manual.
- Fase 5 grande: si hay presión, entregar 1-4 primero y 5-6 después.
