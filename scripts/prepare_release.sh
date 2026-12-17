#!/usr/bin/env bash
# Подготовка нового релиза Помощника: апгрейд версии, коммит, тег.
# После этого публикацию делает GitHub Actions (workflow helper-manual-build.yml).
#
# Использование:
#   bash scripts/prepare_release.sh 1.0.75          # versionCode вычисляется (75)
#   bash scripts/prepare_release.sh 1.0.75 75       # versionCode задан явно
#
# Что делает:
#   1. android:versionCode / android:versionName в AndroidManifest.xml
#   2. «v<версия>» в asylum_helper_apk/assets/helper.html (id="ver")
#   3. git commit «Помощник <версия>: версия, release notes, предрелизная проверка»
#   4. git tag helper-v<версия>
#   и выводит команду для запуска workflow публикации.
set -euo pipefail
export LANG=C.UTF-8 LC_ALL=C.UTF-8

VERSION="${1:-}"
VCODE="${2:-}"
if [ -z "$VERSION" ]; then
  echo "Использование: bash scripts/prepare_release.sh <версия> [versionCode]" >&2
  exit 1
fi
# versionCode по умолчанию = патч версии (как в релизах 1.0.74 -> 74)
if [ -z "$VCODE" ]; then
  VCODE="${VERSION##*.}"
fi

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
MANIFEST="$ROOT/asylum_helper_apk/AndroidManifest.xml"
HTML="$ROOT/asylum_helper_apk/assets/helper.html"
cd "$ROOT"

# Текущая версия из манифesta
OLD_VN="$(grep -oP 'android:versionName="\K[^"]+' "$MANIFEST" | head -1)"
OLD_VC="$(grep -oP 'android:versionCode="\K[^"]+' "$MANIFEST" | head -1)"
[ -n "$OLD_VN" ] && [ -n "$OLD_VC" ] || { echo "Не найдены versionName/versionCode в манифесте" >&2; exit 1; }
echo "[rel] текущая версия: $OLD_VN (code $OLD_VC) -> $VERSION (code $VCODE)"

# 1. Манифест
sed -i "s/android:versionCode=\"$OLD_VC\"/android:versionCode=\"$VCODE\"/" "$MANIFEST"
sed -i "s/android:versionName=\"$OLD_VN\"/android:versionName=\"$VERSION\"/" "$MANIFEST"
grep -q "android:versionCode=\"$VCODE\"" "$MANIFEST" && grep -q "android:versionName=\"$VERSION\"" "$MANIFEST" \
  || { echo "[rel] манифест не обновлён" >&2; exit 1; }

# 2. helper.html: v<старая> -> v<новая>
if grep -q "id=\"ver\">v$OLD_VN<" "$HTML"; then
  sed -i "s#id=\"ver\">v$OLD_VN<#id=\"ver\">v$VERSION<#" "$HTML"
  echo "[rel] helper.html: v$OLD_VN -> v$VERSION"
else
  echo "[rel] WARNING: в helper.html не найдено id=\"ver\">v$OLD_VN< (проверьте вручную)" >&2
fi

# 3. Коммит
git add "$MANIFEST" "$HTML"
git commit -q -m "Помощник $VERSION: версия, release notes, предрелизная проверка"
echo "[rel] коммит: $(git rev-parse --short HEAD)"

# 4. Тег
if git rev-parse -q --verify "refs/tags/helper-v$VERSION" >/dev/null; then
  echo "[rel] тег helper-v$VERSION уже есть — пропускаю" >&2
else
  git tag "helper-v$VERSION"
  echo "[rel] тег: helper-v$VERSION"
fi

cat <<EOF

Готово. Следующий шаг — публикация через workflow (делает сборку + подпись + релиз
на GitHub Actions, без локального SDK). Полный протокол в ПУТЕВОДИТЕЛЕ_ДЛЯ_СЛЕДУЮЩЕГО_ЧАТА.md.

Запускаем workflow (mode=build) с параметрами релиза:
  gh workflow run helper-manual-build.yml -f mode=build \\
    -f version="$VERSION" -f versionCode="$VCODE" -f prev_version="$OLD_VN" \\
    -f notes='<release notes для релиза>'

Затем, когда внешний курьер передаст зашифрованный пакет, запускаем courier с его
адресом blob (начинается как '<run_id>-<40 hex>'), а после успеха — mode=settle.
EOF
