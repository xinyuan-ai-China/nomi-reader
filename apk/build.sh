#!/usr/bin/env bash
# Gradle-free Android build (Linux / macOS / Git Bash on Windows):
#   aapt2 -> javac -> d8 -> zip(classes.dex) -> zipalign -> apksigner
#
# Required env:
#   ANDROID_SDK_ROOT (or ANDROID_HOME) with build-tools + platforms/android-35
# Optional env:
#   VERSION_NAME, VERSION_CODE   override AndroidManifest.xml
#   KEYSTORE, KS_PASS, KEY_ALIAS signing key (defaults to ./debug.keystore, android, androiddebugkey)
#
# Before the first build run: bash apk/fetch-deps.sh
# (downloads sherpa-onnx AAR + kotlin-stdlib + the offline voice model into third_party/ and assets/tts/)
set -euo pipefail

cd "$(dirname "$0")"

EXE=""
case "$(uname -s)" in
    MINGW*|MSYS*|CYGWIN*) EXE=".exe" ;;
esac

SDK="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-}}"
if [ -z "$SDK" ] || [ ! -d "$SDK" ]; then
    echo "ERROR: set ANDROID_SDK_ROOT (or ANDROID_HOME) to your Android SDK" >&2
    exit 1
fi

if [ -n "${ANDROID_BUILD_TOOLS:-}" ]; then
    BT="$ANDROID_BUILD_TOOLS"
else
    BT="$(ls -d "$SDK"/build-tools/*/ 2>/dev/null | sort -V | tail -1 || true)"
    [ -n "$BT" ] || { echo "ERROR: no build-tools found under $SDK/build-tools" >&2; exit 1; }
fi
BT="${BT%/}"

PLATFORM_JAR="$SDK/platforms/android-35/android.jar"
[ -f "$PLATFORM_JAR" ] || PLATFORM_JAR="$SDK/platforms/android-34/android.jar"
[ -f "$PLATFORM_JAR" ] || { echo "ERROR: android-34/35 platform not found" >&2; exit 1; }

AAPT2="$BT/aapt2$EXE"
ZIPALIGN="$BT/zipalign$EXE"
if [ -n "$EXE" ]; then
    D8="$BT/d8.bat"
    APKSIGNER="$BT/apksigner.bat"
else
    D8="$BT/d8"
    APKSIGNER="$BT/apksigner"
fi
for f in "$AAPT2" "$ZIPALIGN" "$APKSIGNER"; do
    [ -e "$f" ] || { echo "ERROR: missing $f" >&2; exit 1; }
done

if [ -n "${JAVA_HOME:-}" ] && [ -x "$JAVA_HOME/bin/javac$EXE" ]; then
    JAVAC="$JAVA_HOME/bin/javac$EXE"
else
    JAVAC="$(command -v javac || true)"
fi
[ -n "$JAVAC" ] || { echo "ERROR: javac not found (set JAVA_HOME, JDK 17 recommended)" >&2; exit 1; }
if [ -n "${JAVA_HOME:-}" ]; then
    export PATH="$JAVA_HOME/bin:$PATH"
fi

VERSION_NAME="${VERSION_NAME:-$(sed -n 's/.*android:versionName="\([^"]*\)".*/\1/p' AndroidManifest.xml | head -1)}"
VERSION_CODE="${VERSION_CODE:-$(sed -n 's/.*android:versionCode="\([0-9]*\)".*/\1/p' AndroidManifest.xml | head -1)}"
VERSION_NAME="${VERSION_NAME:-1.0.1}"
VERSION_CODE="${VERSION_CODE:-10001}"

KEYSTORE="${KEYSTORE:-debug.keystore}"
KS_PASS="${KS_PASS:-android}"
KEY_ALIAS="${KEY_ALIAS:-androiddebugkey}"
if [ ! -f "$KEYSTORE" ]; then
    echo "ERROR: keystore not found: $KEYSTORE" >&2
    exit 1
fi

# ---- built-in offline voice dependencies (see fetch-deps.sh)
THIRD=third_party
ASSETS_DIR=assets
SHERPA_JAR="$THIRD/sherpa/classes.jar"
KOTLIN_JAR="$THIRD/kotlin-stdlib.jar"
ANNOT_JAR="$THIRD/annotations.jar"
MISSING=""
for f in "$SHERPA_JAR" "$KOTLIN_JAR" \
         "$ASSETS_DIR/tts/model.onnx" "$ASSETS_DIR/tts/voices.bin" "$ASSETS_DIR/tts/tokens.txt" \
         "$ASSETS_DIR/tts/lexicon-us-en.txt" "$ASSETS_DIR/tts/lexicon-zh.txt" \
         "$ASSETS_DIR/tts/phone-zh.fst" "$ASSETS_DIR/tts/date-zh.fst" "$ASSETS_DIR/tts/number-zh.fst" \
         "$ASSETS_DIR/tts/espeak-ng-data/phondata"; do
    [ -f "$f" ] || MISSING="$MISSING $f"
done
if ! find "$THIRD/jni" -type f \( -name 'libonnxruntime.so' -o -name 'libsherpa-onnx-jni.so' \) 2>/dev/null | grep -q .; then
    MISSING="$MISSING third_party/jni/<abi>/*.so"
fi
if [ -n "$MISSING" ]; then
    echo "ERROR: missing offline TTS dependencies:$MISSING" >&2
    echo "       run 'bash apk/fetch-deps.sh' first" >&2
    exit 1
fi

OUT=out
rm -rf "$OUT"
mkdir -p "$OUT/gen" "$OUT/classes" "$OUT/dex"

echo "==> aapt2 compile"
"$AAPT2" compile --dir res -o "$OUT/res.zip"

echo "==> aapt2 link (versionName=$VERSION_NAME versionCode=$VERSION_CODE)"
"$AAPT2" link \
    -I "$PLATFORM_JAR" \
    -A "$ASSETS_DIR" \
    --manifest AndroidManifest.xml \
    --java "$OUT/gen" \
    --min-sdk-version 26 \
    --target-sdk-version 34 \
    --version-code "$VERSION_CODE" \
    --version-name "$VERSION_NAME" \
    -o "$OUT/app-unsigned.apk" "$OUT/res.zip"

echo "==> javac"
CPSEP=":"
case "$(uname -s)" in
    MINGW*|MSYS*|CYGWIN*) CPSEP=";" ;;
esac
EXTRA_CP="$SHERPA_JAR${CPSEP}$KOTLIN_JAR"
find src "$OUT/gen" -name '*.java' > "$OUT/sources.txt"
"$JAVAC" -encoding UTF-8 -source 8 -target 8 -nowarn \
    -bootclasspath "$PLATFORM_JAR" -classpath "$PLATFORM_JAR$CPSEP$EXTRA_CP" \
    -d "$OUT/classes" @"$OUT/sources.txt"

echo "==> d8"
find "$OUT/classes" -name '*.class' > "$OUT/classes.txt"
D8_LIBS=("$SHERPA_JAR" "$KOTLIN_JAR")
[ -f "$ANNOT_JAR" ] && D8_LIBS+=("$ANNOT_JAR")
# Use a d8 argument file: passing 400+ class paths on the command line exceeds the
# Windows cmd.exe limit ("command line too long") when building under Git Bash.
{
    printf '%s\n' "--lib" "$PLATFORM_JAR" "--min-api" "26" "--output" "$OUT/dex"
    cat "$OUT/classes.txt"
    printf '%s\n' "${D8_LIBS[@]}"
} > "$OUT/d8-args.txt"
"$D8" "@$OUT/d8-args.txt"

echo "==> add classes.dex + native libs"
PY=""
for c in python3 python; do
    if command -v "$c" >/dev/null 2>&1 && "$c" -c "import zipfile" >/dev/null 2>&1; then
        PY="$c"
        break
    fi
done
[ -n "$PY" ] || { echo "ERROR: python3 not found (needed to inject classes.dex and native libs)" >&2; exit 1; }
"$PY" - "$OUT/app-unsigned.apk" "$OUT/dex/classes.dex" "$THIRD/jni" <<'PY'
import os, shutil, sys, zipfile
apk, dex, jni = sys.argv[1], sys.argv[2], sys.argv[3]
shutil.copyfile(apk, apk + ".tmp")
count = 0
with zipfile.ZipFile(apk + ".tmp", "a", zipfile.ZIP_DEFLATED) as z:
    z.write(dex, "classes.dex", compress_type=zipfile.ZIP_DEFLATED, compresslevel=9)
    for abi in sorted(os.listdir(jni)):
        d = os.path.join(jni, abi)
        if not os.path.isdir(d):
            continue
        for name in sorted(os.listdir(d)):
            if name.endswith(".so"):
                z.write(os.path.join(d, name), "lib/%s/%s" % (abi, name),
                        compress_type=zipfile.ZIP_DEFLATED, compresslevel=9)
                count += 1
shutil.move(apk + ".tmp", apk)
print("  injected classes.dex + %d native libraries" % count)
PY

echo "==> zipalign"
"$ZIPALIGN" -f 4 "$OUT/app-unsigned.apk" "$OUT/app-aligned.apk"

echo "==> apksigner"
"$APKSIGNER" sign --ks "$KEYSTORE" --ks-pass "pass:$KS_PASS" \
    --ks-key-alias "$KEY_ALIAS" --key-pass "pass:$KS_PASS" \
    --out nomi.apk "$OUT/app-aligned.apk"
rm -f nomi.apk.idsig

"$APKSIGNER" verify --print-certs nomi.apk | head -3
echo
echo "OK: $(pwd)/nomi.apk"
ls -l nomi.apk
