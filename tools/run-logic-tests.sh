#!/usr/bin/env bash
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
AJ="${ANDROID_JAR:-/tmp/opencode/sdk_dl/android.jar}"
LX="${LIBXPOSED_JAR:-/tmp/opencode/libxposed_api/classes.jar}"
OUT="${TMPDIR:-/tmp}/forceapplink-logic-tests"
rm -rf "$OUT"
mkdir -p "$OUT/classes"
javac -source 17 -target 17 -Xlint:-options -cp "$AJ:$LX" -d "$OUT/classes" \
  "$ROOT/app/src/main/java/io/github/quangvnmc/applinkverify/AppLinkConfig.java" \
  "$ROOT/app/src/main/java/io/github/quangvnmc/applinkverify/Approver.java" \
  "$ROOT/app/src/main/java/io/github/quangvnmc/applinkverify/ConfigProvider.java" \
  "$ROOT/app/src/main/java/io/github/quangvnmc/applinkverify/ManifestHosts.java" \
  "$ROOT/tools/src/io/github/quangvnmc/applinkverify/LogicTests.java"
java -cp "$OUT/classes:$AJ" io.github.quangvnmc.applinkverify.LogicTests
