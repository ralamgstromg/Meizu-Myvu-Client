# Plan: anomalías del segundo log (333 eventos, 25-nov 17:14 → 26-nov 08:17)

Estado: PLAN, pendiente de aprobación. Complementa `2026-11-26-ble-reconnect-resilience.md`.

## Validación
- Desconexión: el único corte es el del 25-nov 21:06-21:48 (ya analizado). Del 26-nov 07:49 a 08:17 el enlace BLE
  estuvo estable (bond, init burst, audio HFP/A2DP ok). No hay `Enlace BLE perdido` nuevo.
- A1 Relay SPP: 08:13:37 `RFCOMM connected` → 60 ms después `SPP server closed by glasses`. Las gafas cierran el relay
  tras nuestro `ability handshake` en el RFCOMM. RelaySupervisor entra a modo pasivo y no reintenta. Teleprompter/HUD nav sin relay.
- A2 `SpeechAudioSession hold expired` (07:55, 07:59, 08:01, 08:16 y ~cada hora el 25-nov): el watchdog salta
  porque nunca llega onDone/onError/onStop del TTS (08:15:48 lectura WhatsApp → 08:16:04 expira, ~hold calculado).
  El volumen se restaura por el watchdog, pero el ref queda sin liberar por el camino normal.
- A3 Reinicios de proceso sin crash: 08:00:15 (sin causa en log), 08:13:27 (MY_PACKAGE_REPLACED = reinstalación). El 25-nov
  17:14 y 17:30 igual. Sin CRASH REPORT asociado → probablemente instalaciones de build.
- A4 `wear_status_change` (status 0 ↔ 5) llega como "unmapped" y se loguea INFO; no se usa. El campo `time` del evento
  viene en hora de China (UTC+8, 13 h de diferencia): las gafas no aplican `timeZoneOffSet` en ese string. Cosmético.
- A5 Ruido: `AutoSendAccessibilityService` sin WRITE_SECURE_SETTINGS en cada arranque.

## Fases
1. A2: instrumentar `TextToSpeechHelper.progressListener` (log trace de onStart/onDone/onError/onStop con id y
   ms desde speak) y detectar si el engine no emite onDone cuando `mode=BOTH` (audio a gafas). Corregir según evidencia
   (p. ej. release por tiempo estimado con callback propio, o `QUEUE_ADD` solo tras onDone).
2. A1: loguear el payload/respuesta del handshake RFCOMM y el motivo del cierre; comparar el handshake del relay con el BLE.
   No cambiar protocolo sin evidencia; si las gafas solo abren SPP bajo demanda (nav/teleprompter), abrir relay en esos casos.
3. A4: mapear `wear_status_change` a estado de uso (solo lectura, sin acción) y exponerlo en `powerContext()` de la telemetría.
4. A3: loguear motivo de arranque de proceso (`ApplicationExitInfo` API 30+) para distinguir kill/crash/reinstall.
5. A5: no tocar (esperado).

## Verificación
`./gradlew :app:testDebugUnitTest :app:lintDebug` (requiere Android SDK; ausente en la máquina actual) y trivy fs.
