# Plan — Persistir WARN/ERROR del log entre reinicios de proceso

**Fecha:** 2026-11-25
**Origen:** log `myvu_activity_log.txt` (274 eventos, empieza en 17:00:25). El buffer de `LogBus` es solo memoria: si el proceso muere y renace, se pierde el motivo de la caída y el export no muestra qué pasó antes.

## Objetivo
Que el log exportado conserve las líneas WARN/ERROR de procesos anteriores y marque cada arranque, para distinguir "enlace BLE caído" de "proceso reiniciado".

## Diseño (dueño: `LogBus`)
- `LogBus.enablePersistence(file)`: llamado una vez desde `MyApp.onCreate`.
  1. Rota si el archivo supera 256 KB (conserva las últimas 500 líneas).
  2. Carga las líneas previas al buffer (`BUFFER`/`ENTRIES`), antes de cualquier evento nuevo.
  3. Registra `WARN "=== Proceso iniciado (pid=N) ==="`, que también se persiste.
- `emit()`: si el nivel es WARN o ERROR y hay archivo, añade una línea al archivo. Escritura en un executor de un hilo para no bloquear hilos BT ni el main.
- Formato por línea: `timestamp \t level \t source \t mensaje` (saltos de línea del mensaje escapados). El mensaje ya va redactado.
- `clear()` también vacía el archivo (deshabilitar logging o limpiar desde la UI borra el histórico persistido).
- Sin cambios en la UI ni en `Prefs`.

## No objetivos
Persistir INFO, subir logs, configurar el tamaño.

## Pruebas
`LogBusPersistenceTest` (JVM, carpeta temporal): persiste WARN/ERROR y no INFO; recarga tras "reinicio"; escapa saltos de línea; rota al superar el límite; `clear()` vacía el archivo.

## Verificación
`./gradlew :app:testDebugUnitTest --tests '*LogBus*'` y `:app:compileDebugKotlin`.
