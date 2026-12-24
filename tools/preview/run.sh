#!/bin/bash
# Desktop preview of the DOCX engine (needs a Kotlin compiler on PATH and a JDK 17+).
#   tools/preview/run.sh input.docx out/page [pixelsPerPoint]
# Pages are written as out/page-1.png, out/page-2.png, ...
set -e
HERE="$(cd "$(dirname "$0")" && pwd)"
SRC="$HERE/../../ext-docx/src/main/java/app/litereader/docx"
OUT="$(mktemp -d)"
kotlinc "$SRC"/*.kt "$HERE/Preview.kt" -include-runtime -d "$OUT/preview.jar" 2>/dev/null
java -cp "$OUT/preview.jar" app.litereader.docx.preview.PreviewKt "$@"
