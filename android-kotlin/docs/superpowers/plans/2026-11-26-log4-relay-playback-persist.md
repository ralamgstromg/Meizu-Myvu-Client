# Plan: cuarto log (220 eventos, build con diagnóstico, 09:36:54 → 09:38:27) + crash_report.txt

Estado: PLAN, pendiente de aprobación. Sigue a `2026-11-26-log3-relay-wear-tts.md`.

## Validación
- `crash_report.txt` = cola truncada del crash del 25-nov 15:02 (`ForegroundServiceDidNotStartInTimeException`, stack en
  `DevicesViewModel.disconnect:107` con `startForegroundService`). Build anterior. El código actual de `disconnect` usa
  `stopService` y `MyvuService.onStartCommand` llama a `startInForeground` antes de cualquier ruta. Sin repro, sin cambio.
- Ventana muy corta (93 s, reinstalación `installPackageLI` 09:36:54). No hay desconexión BLE. Sin teclas de media, sin
  `wear_status_change`, sin `hold expired`, sin errores TTS.
- C1 Reintentos forzados del relay mal ubicados: los 3 reintentos (09:36:58, 09:37:00, 09:37:02) se gastaron durante el
  init burst, antes de que la sesión BLE estuviera lista. El relay sí abrió y llegó a "ready" a las 09:37:04.458 (primera
  vez en los logs), y 60 ms después las gafas enviaron STATE_CLOSE otra vez. Luego ~12 peticiones más ignoradas. Patrón
  repetido en 3 logs: las gafas aceptan RFCOMM y cierran su SPP justo tras nuestro handshake/AUTH_SUCCESS. Conclusión: el
  cierre es decisión de las gafas (relay bajo demanda); los reintentos forzados solo generan RFCOMM inútil.
- C2 `Playback org.videolan.vlc -> PAUSED wear=unknown` a las 09:37:02.864, 68 ms tras "init burst complete". Ninguna tecla de media pasó por la app
  (0 líneas `Media key in`/`MediaButtonReceiver`), así que el pausado no vino de nuestro código de teclas. Origen posible:
  AVRCP directo de las gafas al reproductor, foco de audio al enrutar A2DP/HFP, o ajuste de VLC. No se puede distinguir.
- C3 Batería de las gafas: 61 % (07:49) → 55 % (08:44) → 53 % (09:01) → 38 % (09:36). Caída de 15 puntos en ~35 min vs 2 en
  17 min antes. Sin datos del intervalo 09:02-09:36 (el log se reinició con la instalación).
- C4 Pérdida de historial: LogBus solo persiste WARN/ERROR; cada reinstalación/reinicio borra INFO. Por eso 09:02→09:36 no
  existe en ningún log y no se puede correlacionar batería, relay ni reproducción.

## Fases
1. C1: quitar los reintentos forzados del relay por `SPP_SERVER_REQUEST_CONNECT` (volver a wake solo cuando
   `isRelayFeatureActive`), conservar los logs INFO. Eliminar `MAX_SPP_FORCED_RETRIES`/`shouldForceSppWake`/`sppForcedRetries` y su test.
   Alternativa si hay features que necesiten relay: forzar solo una vez, con sesión READY.
2. C4: añadir `LogBus.diag(msg)` (INFO que sí persiste) y usarlo en: cambios de `ConnectionState`, relay ready/closed,
   batería de gafas (solo cuando cambia), `Playback ...` de `PlaybackStateTrace`, `Glasses wear status`, `Media key in`,
   y el arranque/motivo de proceso. Respetar `PERSIST_MAX_BYTES` (256 KB) y `redact()`.
3. C2: en `PlaybackStateTrace` registrar también `AudioManager` focus/ruta: `AudioDeviceCallback` (A2DP/HFP agregado o
   quitado) y cambios de modo de audio, con `diag`, para correlacionar con el pausado. Documentar en el plan el comando de
   captura manual: `adb logcat -b all | grep -iE "avrcp|AudioFocus|MediaSessionService"` durante un evento.
4. C3: registrar batería con `diag` (ya hay `Updated glasses battery`); si la caída persiste, revisar si las gafas pasan
   mucho tiempo con la pantalla activa (`screen_off_time`=7 s, `wear_detection_mode`).
5. Prueba del usuario pendiente (sin código): desactivar "Detección de uso", luego "Control de música en touchpad", y
   comparar el próximo log. Dejar el log corriendo varias horas sin reinstalar.

## Verificación
`./gradlew :app:testDebugUnitTest :app:lintDebug` (requiere Android SDK) y trivy fs.
