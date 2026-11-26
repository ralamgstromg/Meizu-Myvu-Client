# Plan: tercer log (459 eventos, build con diagnóstico, 08:44 → 09:02)

Estado: PLAN, pendiente de aprobación. Sigue a `2026-11-26-log2-anomalies.md`.

## Validación
- Desconexión: ninguna en esta ventana. BLE estable 08:44:56 → 09:02 (heartbeat 20 s, bond ok). Sin `Enlace BLE perdido`.
- Reinicio 08:44:55 = `installPackageLI` (reinstalación del dev). Confirma A3: los reinicios eran instalaciones, no crashes.
- B1 Relay: las gafas piden `SPP_SERVER_REQUEST_CONNECT` cada ~2 s (08:45:06→08:45:28, ~12 veces). Abrimos RFCOMM
  (08:45:05), mandamos handshake y 68 ms después las gafas envían STATE_CLOSE. Luego `RelaySupervisor` queda suspendido y
  `wake(force=false)` ignora todas las peticiones siguientes aunque pasó el cooldown de 15 s. Relay nunca vuelve.
- B2 TTS: en la build nueva el ciclo es sano (7 start / 7 done) y 0 `hold expired` en 18 min (antes ~1/h). Ventana corta:
  no concluyente. Dos `speak returned -1` simultáneos a las 08:41:30 (build anterior): motor TTS caído/apagado, sin reintento.
- B3 `wear_status_change` oscila 5↔0 cada 3-10 s (52 cambios en ~9 min) con las gafas puestas. Sensor inestable o
  detección demasiado sensible. Puede apagar pantalla/audio de las gafas y parecer "desconexión".
- B4 Batería gafas 61 %→53 % en ~1 h: sin anomalía.

## Validación adicional: play/pausa de música sin intervención (B6)
- Reporte del usuario: las gafas lanzan play/pausa constante en el móvil, sin tocar nada.
- Log: 0 líneas `Bluetooth media key`, `Touchpad gesture` o `media button` en toda la ventana (08:44-09:02), pese a 52
  cambios de `wear_status_change`. Por tanto el log **no** muestra que la app genere ni reciba teclas de media en ese tramo.
  El tramo 25-nov solo conserva WARN/ERROR, así que no se puede descartar ahí.
- Config enviada en cada conexión (08:45:04): `set_music_tp_control_mode=true` (default `system_music_tp_enabled=true`,
  Prefs.kt:617) y `set_wear_detection_mode=true` (default true, Prefs.kt:607). Ambos hacen que el firmware de las gafas emita
  comandos de medios por AVRCP/A2DP directo al reproductor del móvil, sin pasar por el código de la app.
- Hipótesis principal (media): el sensor de uso oscila 5↔0 cada 3-10 s (B3) y con detección de uso activa el firmware
  pausa/reanuda música en cada cambio (como "in-ear detection"). Encaja con "constante y aleatorio".
- Hipótesis secundaria (baja): bucle interno. `MyvuService.handleMediaKeyEvent` convierte teclas en gestos TAP/DOBLE que
  pueden terminar en `TouchGestureManager.sendMediaKey`; este método NO usa `suppressExternalMediaButtonLoop` (solo
  `MediaPlaybackHelper` lo hace), y como la app tiene prioridad de MediaSession la tecla re-despachada puede volver a
  entrar. No hay evidencia en el log de que ocurra.
- Hallazgo de diagnóstico: la app no registra las teclas de media que llegan por `MediaButtonReceiver`/`onPlay`/`onPause`
  cuando `handleMediaKeyEvent` las descarta (ventana de supresión) ni el origen (A2DP/AVRCP vs sesión), así que falta evidencia.

## Fases
1. B1: en `ConnectionManager.handleSppOpenRequest`, tras el cooldown, tratar la petición explícita de las gafas como
   `wake(force=true)`, con tope de 3 reintentos forzados por sesión BLE (contador reseteado cuando el relay llega a READY).
   Evita bucle: cada reintento ya está limitado por cooldown 15 s y MAX_ATTEMPTS 6. Test en `RelaySupervisorTest`/`ConnectionManagerTest`.
2. B2: en `TextToSpeechHelper.playNow`, si `speak` devuelve ERROR: descartar la instancia TTS, re-inicializar y reencolar
   una sola vez; si falla de nuevo, WARN y liberar. Test en `TtsRegressionTest`.
3. B3: loguear en un solo WARN resumido si hay >N cambios de wear en 60 s (telemetría); sin lógica nueva. Recomendar al
   usuario probar con "Detección de uso" desactivada (ya existe `wearDetectionEnabled` en el panel de gafas) y comparar.
4. B6 diagnóstico: registrar en `MyvuService.handleMediaKeyEvent`, `MediaButtonReceiver` y callbacks `onPlay/onPause` el
   origen, `keyCode`, `eventTime`, `deviceId` de la tecla y si fue suprimida; registrar también cambios de
   `PlaybackState` del reproductor activo (`MediaSessionManager`) para correlacionar con `wear status`.
5. B6 corrección bucle: envolver `TouchGestureManager.sendMediaKey` en `MyvuService.suppressExternalMediaButtonLoop` (como
   `MediaPlaybackHelper`) y ampliar la ventana si hace falta. Test unitario del guard.
6. B6 mitigación de causa probable: debounce/histéresis del `wear_status_change` en `WearState` (solo para decisiones de la
   app) y, si el usuario confirma que corrige, cambiar los defaults a `wearDetectionEnabled=false` y
   `musicTouchPanelEnabled=false` (hoy true) o mostrar aviso en el panel de gafas. Prueba rápida del usuario sin código:
   desactivar "Detección de uso" y luego "Control de música en touchpad" en el panel de gafas, uno por vez, y ver si cesa.
7. Observación: tras instalar, dejar 2-3 h y revisar `hold expired` antes de dar B2 por cerrado.

## Verificación
- B6: tras instalar, el próximo log debe mostrar origen de cada tecla; si hay 0 teclas y la música sigue oscilando, la causa
  es firmware (AVRCP directo) y la solución es desactivar wear detection / touchpad music.

`./gradlew :app:testDebugUnitTest :app:lintDebug` (requiere Android SDK) y trivy fs.
