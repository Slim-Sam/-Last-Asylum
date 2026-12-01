#!/usr/bin/env bash
set -euo pipefail
export LANG=C.UTF-8 LC_ALL=C.UTF-8
PROJ="$(cd "$(dirname "$0")" && pwd)"
SDK="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-/tmp/android_sdk}}"
if [ -n "${ANDROID_BUILD_TOOLS:-}" ]; then BT="$SDK/build-tools/$ANDROID_BUILD_TOOLS";
elif [ -d "$SDK/android-14" ]; then BT="$SDK/android-14";
else BT="$SDK/build-tools/34.0.0"; fi
if [ -f "$SDK/platforms/android-34/android.jar" ]; then ANDROID_JAR="$SDK/platforms/android-34/android.jar"; else ANDROID_JAR="$SDK/android-34/android.jar"; fi
WORK="$(mktemp -d "${RUNNER_TEMP:-/tmp}/asylum-build.XXXXXXXX")"
trap 'rm -rf "$WORK"' EXIT
OUT_APK="${HELPER_OUTPUT_APK:-/home/user/Помощник_Last_Asylum.apk}"
if [ -z "${HELPER_GITHUB_PAT:-}" ]; then echo 'Отсутствует HELPER_GITHUB_PAT; сборка остановлена.' >&2; exit 1; fi
mkdir -p "$WORK/compiled_res" "$WORK/gen" "$WORK/classes" "$WORK/dex"
echo '[1/6] Компиляция ресурсов'
"$BT/aapt2" compile --dir "$PROJ/res" -o "$WORK/compiled_res/res.zip"
"$BT/aapt2" link -I "$ANDROID_JAR" --manifest "$PROJ/AndroidManifest.xml" -A "$PROJ/assets" -o "$WORK/unsigned_unaligned.apk" --java "$WORK/gen" "$WORK/compiled_res/res.zip"
echo '[2/6] Подготовка временной копии исходников'
cp -a "$PROJ/src" "$WORK/src"
# Токен доступен только внутри временной сборочной копии и результирующего APK.
export HELPER_TEMP_SRC="$WORK/src/ru/doublejoy/asylumhelper/BuiltinToken.java"
python3 - <<'PY'
import json,os,pathlib
p=pathlib.Path(os.environ['HELPER_TEMP_SRC']);s=p.read_text(encoding='utf-8');token=os.environ['HELPER_GITHUB_PAT'].strip()
if not token or '\n' in token or '\r' in token: raise SystemExit('Недопустимый токен')
old='return "__HELPER_BUILTIN_TOKEN__".startsWith("__HELPER_") ? "" : "__HELPER_BUILTIN_TOKEN__";'
if s.count(old)!=1: raise SystemExit('Не найден шаблон токена')
p.write_text(s.replace(old,'return '+json.dumps(token,ensure_ascii=True)+';'),encoding='utf-8')
PY
find "$WORK/src" "$WORK/gen" -name '*.java' > "$WORK/sources.txt"
echo '[3/6] Компиляция Java'
javac -encoding UTF-8 -source 8 -target 8 -classpath "$ANDROID_JAR" -d "$WORK/classes" @"$WORK/sources.txt"
echo '[4/6] Создание DEX'
find "$WORK/classes" -name '*.class' > "$WORK/classes.txt"
"$BT/d8" --lib "$ANDROID_JAR" --min-api 24 --output "$WORK/dex" @"$WORK/classes.txt"
(cd "$WORK/dex" && zip -q "$WORK/unsigned_unaligned.apk" classes.dex)
echo '[5/6] Выравнивание'
"$BT/zipalign" -f -p 4 "$WORK/unsigned_unaligned.apk" "$WORK/unsigned_aligned.apk"
if [ "${HELPER_UNSIGNED_ONLY:-0}" = '1' ]; then
    cp "$WORK/unsigned_aligned.apk" "$OUT_APK"
    echo 'Подготовлен НЕПОДПИСАННЫЙ APK для последующей подписи; установить нельзя.'
    exit 0
fi
KEYSTORE="${HELPER_KEYSTORE:-/home/user/asylum_helper_apk/release-key.jks}"
"$BT/apksigner" sign --ks "$KEYSTORE" --ks-key-alias doublejoy --ks-pass pass:doublejoy2026 --key-pass pass:doublejoy2026 --v1-signing-enabled true --v2-signing-enabled true --v3-signing-enabled true --out "$WORK/signed.apk" "$WORK/unsigned_aligned.apk"
"$BT/apksigner" verify "$WORK/signed.apk"
echo '[6/6] Сохранение APK'
cp "$WORK/signed.apk" "$OUT_APK"
