#!/usr/bin/env bash
# Bootstrap-and-run wrapper for JavaCodexExtract.
#
# Compiles the bundled JavaParser-based extractor on first use (cached in
# the plugin data dir), then runs it with the given arguments.
#
# Usage:
#   java-codex-extract.sh --jar <sources.jar> --out <artifact-dir> \
#       --coords groupId:artifactId:version \
#       [--packages prefix1,prefix2] [--note "manifest note"]
#
# Requires: JDK (javac/java) and Maven on PATH, CLAUDE_PLUGIN_DATA set.
set -euo pipefail

JP_VERSION="3.28.2"

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
SRC="$SCRIPT_DIR/JavaCodexExtract.java"
DATA_DIR="${CLAUDE_PLUGIN_DATA:?CLAUDE_PLUGIN_DATA is not set}"
TOOL_DIR="$DATA_DIR/.tool"
CLASSES_DIR="$TOOL_DIR/classes"
STAMP="$CLASSES_DIR/.compiled-for"
JP_JAR="$HOME/.m2/repository/com/github/javaparser/javaparser-core/$JP_VERSION/javaparser-core-$JP_VERSION.jar"

command -v java >/dev/null || { echo "error: java not found on PATH (JDK required)" >&2; exit 1; }
command -v javac >/dev/null || { echo "error: javac not found on PATH (JDK required)" >&2; exit 1; }

if [ ! -f "$JP_JAR" ]; then
  command -v mvn >/dev/null || { echo "error: mvn not found on PATH (needed to fetch javaparser-core)" >&2; exit 1; }
  echo "java-codex-extract: fetching javaparser-core $JP_VERSION ..." >&2
  mvn -q dependency:get -Dartifact="com.github.javaparser:javaparser-core:$JP_VERSION" >&2
fi
[ -f "$JP_JAR" ] || { echo "error: could not obtain javaparser-core $JP_VERSION" >&2; exit 1; }

if [ ! -f "$CLASSES_DIR/JavaCodexExtract.class" ] \
   || [ "$SRC" -nt "$CLASSES_DIR/JavaCodexExtract.class" ] \
   || [ "$(cat "$STAMP" 2>/dev/null || true)" != "$JP_VERSION" ]; then
  echo "java-codex-extract: compiling extractor (one-time) ..." >&2
  mkdir -p "$CLASSES_DIR"
  javac -cp "$JP_JAR" -d "$CLASSES_DIR" "$SRC" >&2
  printf '%s' "$JP_VERSION" > "$STAMP"
fi

exec java -cp "$CLASSES_DIR:$JP_JAR" JavaCodexExtract "$@"
