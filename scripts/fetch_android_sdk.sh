#!/usr/bin/env bash
# Восстановление Android SDK + JDK для локальной сборки Помощника Last Asylum.
#
# Почему нужен: среда чата эфемерна — /tmp (SDK, JDK, javac) сбрасывается при
# перезапуске песочницы. Этот скрипт восстанавливает полный набор инструментов
# из публичного GitHub-бандла, чтобы следующий чат мог сразу собирать APK локально.
#
# Источник (проверен, содержит всё для сборки):
#   https://github.com/whynusn/android-sdk-bundle  (branch main)
#     build-tools_r34-linux.zip         -> aapt2, d8, zipalign, apksigner
#     platform-34_r03.zip               -> platforms/android-34/android.jar
#     platform-tools_r35.0.2-linux.zip
#     OpenJDK17.tar.gz.part-00/01/02    -> полный JDK 17 (java + javac)
#
# Официальный sdkmanager (dl.google.com) в этой среде недоступен, поэтому
# берутся готовые архивы из GitHub (codeload.github.com — reachable).
#
# Использование:
#   bash scripts/fetch_android_sdk.sh
#
# После выполнения:
#   export ANDROID_SDK_ROOT=/tmp/android_sdk
#   export ANDROID_BUILD_TOOLS=34.0.0
#   export PATH=/tmp/android_jdk/bin:$PATH
#   export HELPER_GITHUB_PAT='...' HELPER_KEYSTORE='...'
#   bash asylum_helper_apk/build_helper.sh
set -euo pipefail
export LANG=C.UTF-8 LC_ALL=C.UTF-8

SDK_DIR="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-/tmp/android_sdk}}"
JDK_DIR="${HELPER_JDK_DIR:-/tmp/android_jdk}"
BUNDLE_REPO="${HELPER_SDK_BUNDLE_REPO:-whynusn/android-sdk-bundle}"
BUNDLE_REF="${HELPER_SDK_BUNDLE_REF:-main}"
BT_VERSION="${HELPER_BUILD_TOOLS_VERSION:-34.0.0}"
PLATFORM="android-34"

log() { echo "[sdk] $*"; }
die() { echo "[sdk] ОШИБКА: $*" >&2; exit 1; }
need() { command -v "$1" >/dev/null 2>&1; }

need curl || need wget || die "нужен curl или wget"
need tar  || die "нужен tar"
need unzip || die "нужен unzip"

download() { # $1 = url, $2 = output
  if need curl; then curl -fsSL --retry 3 --connect-timeout 20 "$1" -o "$2";
  else wget -q --tries=3 --timeout=20 "$1" -O "$2"; fi
}

sdk_ready=0
if [ -x "$SDK_DIR/build-tools/$BT_VERSION/aapt2" ] && [ -f "$SDK_DIR/platforms/$PLATFORM/android.jar" ]; then
  sdk_ready=1
fi
jdk_ready=0
if [ -x "$JDK_DIR/bin/javac" ] && [ -x "$JDK_DIR/bin/java" ]; then
  jdk_ready=1
fi

if [ "$sdk_ready" = 1 ] && [ "$jdk_ready" = 1 ]; then
  log "SDK и JDK уже готовы ($SDK_DIR, $JDK_DIR)."
  SDK_DIR="$SDK_DIR"; JDK_DIR="$JDK_DIR"
else
  log "Скачиваю бандл $BUNDLE_REPO ($BUNDLE_REF)..."
  TMP="$(mktemp -d "${TMPDIR:-/tmp}/asylum-sdk.XXXXXX")"
  trap 'rm -rf "$TMP"' EXIT
  ARCHIVE="$TMP/bundle.tar.gz"
  download "https://codeload.github.com/$BUNDLE_REPO/tar.gz/refs/heads/$BUNDLE_REF" "$ARCHIVE"
  [ -s "$ARCHIVE" ] || die "скачивание бандла не принесло данных"
  log "Распаковываю бандл..."
  mkdir -p "$TMP/x"
  tar -xzf "$ARCHIVE" -C "$TMP/x"
  SRC="$(find "$TMP/x" -mindepth 1 -maxdepth 1 -type d | head -1)"
  [ -n "$SRC" ] || die "в бандле нет каталога"

  # ---- SDK ----
  if [ "$sdk_ready" != 1 ]; then
    log "Настраиваю SDK в $SDK_DIR"
    mkdir -p "$SDK_DIR"

    BT_ZIP="$(find "$SRC" -name 'build-tools_r34-linux.zip' | head -1)"
    [ -n "$BT_ZIP" ] || die "нет build-tools_r34-linux.zip"
    rm -rf "$TMP/bt"; mkdir -p "$TMP/bt"
    unzip -o -q "$BT_ZIP" -d "$TMP/bt"
    BT_SRC="$(dirname "$(find "$TMP/bt" -name aapt2 -type f | head -1)")"
    [ -n "$BT_SRC" ] || die "aapt2 не найден в build-tools"
    rm -rf "$SDK_DIR/build-tools/$BT_VERSION"; mkdir -p "$SDK_DIR/build-tools"
    cp -a "$BT_SRC" "$SDK_DIR/build-tools/$BT_VERSION"
    for t in aapt2 d8 zipalign apksigner; do
      [ -x "$SDK_DIR/build-tools/$BT_VERSION/$t" ] || die "в build-tools нет $t"
    done

    PF_ZIP="$(find "$SRC" -name 'platform-34_r03.zip' | head -1)"
    [ -n "$PF_ZIP" ] || die "нет platform-34_r03.zip"
    rm -rf "$TMP/pf"; mkdir -p "$TMP/pf"
    unzip -o -q "$PF_ZIP" -d "$TMP/pf"
    JAR="$(find "$TMP/pf" -name android.jar | head -1)"
    [ -n "$JAR" ] || die "android.jar не найден в platform"
    PF_SRC="$(dirname "$JAR")"
    rm -rf "$SDK_DIR/platforms/$PLATFORM"; mkdir -p "$SDK_DIR/platforms"
    cp -a "$PF_SRC" "$SDK_DIR/platforms/$PLATFORM"

    PT_ZIP="$(find "$SRC" -name 'platform-tools_r*-linux.zip' | head -1)"
    if [ -n "$PT_ZIP" ]; then
      rm -rf "$TMP/pt"; mkdir -p "$TMP/pt"
      unzip -o -q "$PT_ZIP" -d "$TMP/pt"
      PT_SRC="$(find "$TMP/pt" -name adb -type f | head -1 | xargs -r dirname)"
      [ -n "$PT_SRC" ] && [ -d "$PT_SRC" ] && { rm -rf "$SDK_DIR/platform-tools"; cp -a "$PT_SRC" "$SDK_DIR/platform-tools"; }
    fi
    log "SDK установлен: build-tools/$BT_VERSION, platforms/$PLATFORM"
  fi

  # ---- JDK ----
  if [ "$jdk_ready" != 1 ]; then
    log "Настраиваю JDK 17 в $JDK_DIR ..."
    ARCHIVE2="$TMP/OpenJDK17.tar.gz"; : > "$ARCHIVE2"
    parts=0
    for part in "$SRC"/OpenJDK17.tar.gz.part-*; do
      [ -e "$part" ] || continue
      cat "$part" >> "$ARCHIVE2"; parts=$((parts+1))
    done
    [ "$parts" -gt 0 ] || die "не найдены части OpenJDK17"
    rm -rf "$TMP/jdk"; mkdir -p "$TMP/jdk"
    tar -xzf "$ARCHIVE2" -C "$TMP/jdk"
    JDK_ROOT="$(find "$TMP/jdk" -name javac -type f | head -1 | xargs -r dirname | xargs -r dirname)"
    [ -n "$JDK_ROOT" ] && [ -x "$JDK_ROOT/bin/javac" ] || die "javac не найден в JDK"
    rm -rf "$JDK_DIR"; mkdir -p "$JDK_DIR"; cp -a "$JDK_ROOT/." "$JDK_DIR/"
    [ -x "$JDK_DIR/bin/javac" ] || die "javac не установлен в $JDK_DIR/bin"
    log "JDK установлен: $JDK_DIR"
  fi
fi

# ---- Финальная валидация ----
log "Проверяю инструменты сборки:"
miss=0
for t in aapt2 d8 zipalign apksigner; do
  if [ -x "$SDK_DIR/build-tools/$BT_VERSION/$t" ]; then log "  OK  $t"; else log "  НЕТ $t"; miss=1; fi
done
[ -f "$SDK_DIR/platforms/$PLATFORM/android.jar" ] && log "  OK  android.jar" || { log "  НЕТ android.jar"; miss=1; }
[ -x "$JDK_DIR/bin/javac" ] && log "  OK  javac" || { log "  НЕТ javac"; miss=1; }
[ -x "$JDK_DIR/bin/java" ] && log "  OK  java" || { log "  НЕТ java"; miss=1; }
[ "$miss" = 0 ] || die "некоторые инструменты отсутствуют — см. логи выше"

cat <<EOF

Готово. Для локальной сборки:
  export ANDROID_SDK_ROOT="$SDK_DIR"
  export ANDROID_BUILD_TOOLS="$BT_VERSION"
  export PATH="$JDK_DIR/bin:\$PATH"
  export HELPER_GITHUB_PAT='<ваш токен>'
  export HELPER_KEYSTORE='<путь к release-key.jks>'
  bash asylum_helper_apk/build_helper.sh

(Для публикации релиза локальная сборка не обязательна — можно сразу
запустить workflow: gh workflow run helper-manual-build.yml -f mode=build -f ...)
EOF
