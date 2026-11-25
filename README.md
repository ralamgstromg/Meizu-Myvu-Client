# Meizu MYVU AR Glasses — Android Client

Cliente Android de código abierto para gafas inteligentes de realidad aumentada **Meizu MYVU** (AR Smart Glasses) y auriculares Bluetooth compatibles. Proporciona enlace dual BLE/RFCOMM SPP estable con recuperación ante fallos GATT, prioridad de conexión adaptativa y perfil de consumo cero sin dispositivos conectados (sensores, workers, `MediaSession` y `TextToSpeech` bajo demanda, watchdog de 60 min con guardia de adaptador BT y reconexión BLE pasiva sin polling), **interfaz 100% Jetpack Compose Material 3**, **arquitectura de IA por micro-tareas** (`ai/pipeline/`: chunking, Map -> Tree-Reduce -> Unify en LLM/STT/TTS/traducción para modelos pequeños/locales), **agente proactivo en Hoy y HUD**, gestión avanzada de logs y dispositivos, tool calling nativo multi-proveedor (OpenAI / Claude / Local AI / LiteLLM / Gemini Live) con TLS estricto fail-closed, notas, recordatorios, grabadora de reuniones y rutinas diarias.

## Estructura del Repositorio

- [`android-kotlin/`](android-kotlin/): Código fuente de la aplicación Android nativa (Kotlin 2.4.21, AGP 9.5.2, `compileSdk 37` / `targetSdk 36`, Jetpack Compose Material 3, Room, Coroutines, WorkManager, Foreground Service Android 15/16 con `connectedDevice` + `microphone`, watchdog vía WorkManager y errores accionables en UI).
  - [`android-kotlin/README.md`](android-kotlin/README.md): Documentación detallada del cliente móvil, stack, compilación, UI Compose y características.
  - [`android-kotlin/docs/ARCHITECTURE.md`](android-kotlin/docs/ARCHITECTURE.md): Arquitectura completa de capas, protocolos BLE/SPP, TLV, pipeline de audio, micro-tareas de IA (`ai/pipeline/`) e interfaz Compose.
  - [`android-kotlin/docs/PROJECT_MEMORY.md`](android-kotlin/docs/PROJECT_MEMORY.md): Memoria viva del proyecto, bitácora de decisiones, contexto de cambios, correcciones y estado técnico acumulado.
  - [`android-kotlin/docs/superpowers/plans/`](android-kotlin/docs/superpowers/plans/): Planes detallados de ejecución previa a implementaciones.
  - [`android-kotlin/build.sh`](android-kotlin/build.sh): Script unificado de compilación (`debug` / `release` / `both`, `--clean`, `--test`) con verificación de alineación a páginas de 16 KB (`zipalign -c -P 16 4`), salida en `dist/` y `SHA256SUMS`.
- [`graphify-out/`](graphify-out/): Mapeo estructural y grafo de dependencias generado por `graphify`.
- [`.codegraph/`](.codegraph/): Base de conocimiento e índices de símbolos locales indexados mediante `codegraph`.
- [`skills/`](skills/): Definición y catálogo de habilidades / skills del cliente y flujos de trabajo.

## Reglas Maestras de Operación
Para consultar las reglas de desarrollo, convenciones de agentes, sincronización de `codegraph`, compresión de comandos vía `rtk` y protocolo de memoria viva, consultar [`AGENTS.md`](AGENTS.md).
