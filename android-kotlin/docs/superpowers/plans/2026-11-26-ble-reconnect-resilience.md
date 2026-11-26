# Plan: resiliencia de reconexión BLE (log 2026-11-25/26)

Origen: `myvu_activity_log.txt`. Gafas puestas y cerca del móvil → descartado "fuera de alcance".

## Hallazgos
- H1: tras 2 intentos rápidos `scheduleReconnect` solo registraba un scan BLE pasivo (PendingIntent) y suspendía todo
  sondeo (`shouldScheduleSlowPoll = !passiveScanActive`). Si el scan no dispara (gafas sin anunciarse, Doze) no hay
  reconexión jamás: 10 h sin reintentos (21:09 → 07:49).
- H2: causa de la caída sin confirmar (supervision timeout + RFCOMM read -1 con gafas cerca). Falta telemetría.
- H3: `app relay is DOWN` en cada arranque.
- H4: `SpeechAudioSession hold expired` ~cada hora.
- H5: `ForegroundServiceDidNotStartInTimeException` x4 (build anterior, `DevicesViewModel.disconnect:107`).
- H7: `ActivityLogActivity.share` → `TransactionTooLargeException` (EXTRA_TEXT = log completo).

## Fases
1. `ConnectionManager.reconnectDelayMs(attempt)`: backoff 2s…cap 5 min, **sin fin** mientras autoReconnect activo.
   Scan pasivo queda como disparador extra, ya no sustituye el poll.
2. Relay SPP: investigar `app relay DOWN` en arranque (RelaySupervisor).
3. Compartir log: quitar log completo de EXTRA_TEXT; truncar fallback.
4. SpeechAudioSession: revisar interferencia con HFP.
5. Confirmar H5 con build actual.
6. Telemetría de desconexión: status GATT, batería, Doze/ahorro.

## Verificación
`./gradlew :app:testDebugUnitTest`, `:app:lintDebug`, `trivy fs --scanners vuln,secret,misconfig .`
