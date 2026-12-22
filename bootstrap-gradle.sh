#!/bin/sh
set -eu
ROOT=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd -P)
DIR="$ROOT/gradle/wrapper"
JAR="$DIR/gradle-wrapper.jar"
URL="https://raw.githubusercontent.com/gradle/gradle/v9.9.3/gradle/wrapper/gradle-wrapper.jar"
EXPECTED="621008afc4f5d59357fcf06ffa644dd5aade5e091bdc363742710445f73cdaf8"
mkdir -p "$DIR"
if [ ! -s "$JAR" ]; then
  if command -v curl >/dev/null 2>&1; then
    curl -fL --retry 3 "$URL" -o "$JAR"
  elif command -v wget >/dev/null 2>&1; then
    wget -O "$JAR" "$URL"
  else
    echo "Brak curl lub wget." >&2
    exit 1
  fi
fi
if command -v sha256sum >/dev/null 2>&1; then
  ACTUAL=$(sha256sum "$JAR" | awk '{print $1}')
elif command -v shasum >/dev/null 2>&1; then
  ACTUAL=$(shasum -a 256 "$JAR" | awk '{print $1}')
else
  echo "Brak programu sha256sum lub shasum." >&2
  exit 1
fi
[ "$EXPECTED" = "$ACTUAL" ] || { rm -f "$JAR"; echo "Błędna suma SHA-256." >&2; exit 1; }
echo "Gotowe. Możesz teraz otworzyć projekt w Android Studio."
