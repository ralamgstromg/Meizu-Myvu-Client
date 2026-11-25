#!/usr/bin/env bash
# Genera APKs de Myvu Client.
#   ./build.sh debug     APK de desarrollo (applicationId .debug, logs detallados)
#   ./build.sh release   APK final (R8, logs mínimos; firmado si hay keystore.properties)
#   ./build.sh both      ambos (por defecto)
# Opciones: --clean (limpia antes) --test (corre tests unitarios antes)
# Entorno: MYVU_JDK (JDK 21+), ANDROID_HOME (SDK). Salida en dist/ con SHA256SUMS.
set -euo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")"
mode="both"; extra=()
for a in "$@"; do
  case "$a" in
    debug|release|both) mode="$a" ;;
    --clean|--test) extra+=("$a") ;;
    -h|--help) sed -n '2,7p' "${BASH_SOURCE[0]}" | sed 's/^# \{0,1\}//'; exit 0 ;;
    *) echo "error: opción desconocida: $a (usa debug|release|both [--clean] [--test])" >&2; exit 2 ;;
  esac
done
case "$mode" in
  debug) flags=(--debug) ;;
  release) flags=(--release) ;;
  both) flags=() ;;
esac
exec scripts/build-apk.sh "${flags[@]}" "${extra[@]}"
