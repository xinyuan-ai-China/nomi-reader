#!/usr/bin/env bash
# Fetch the third-party pieces needed to build Nomi's built-in offline voice ("诺眠离线语音"):
#   - sherpa-onnx AAR 1.12.20 (Apache-2.0): classes.jar + JNI libs for the selected ABIs
#   - kotlin-stdlib + org.jetbrains annotations jars (Apache-2.0, needed at runtime by classes.jar)
#   - kokoro-int8-multi-lang-v1_1 model (Kokoro-82M-v1.1-zh, Apache-2.0; Chinese + English,
#     24 kHz, int8, 103 speakers: 55 Chinese female + 45 Chinese male + 3 English)
# Everything is verified by SHA-256 and cached so repeated CI runs are fast.
#
# Usage: bash apk/fetch-deps.sh
# Env:   NOMI_ABIS="arm64-v8a armeabi-v7a x86_64"   (default; override to slim the APK)
set -euo pipefail

cd "$(dirname "$0")"

SHERPA_VERSION="1.12.20"
MODEL_NAME="kokoro-int8-multi-lang-v1_1"
ABIS="${NOMI_ABIS:-arm64-v8a armeabi-v7a x86_64}"

SHERPA_SHA="e3905b1258b577d8d374db798618602ceaaff5805cbf9b356ab25267cd98144d"
MODEL_SHA="6ea79a9e7384721688b715d0fd4075a057559ca98e82b17760ead993918c777c"
KOTLIN_SHA="f31cc53f105a7e48c093683bbd5437561d1233920513774b470805641bedbc09"
ANNOT_SHA="ace2a10dc8e2d5fd34925ecac03e4988b2c0f851650c94b8cef49ba1bd111478"

TP="third_party"
ASSETS="assets/tts"
CACHE="$TP/.download"
mkdir -p "$CACHE" "$TP/sherpa" "$TP/jni" "$ASSETS"

PY=""
for c in python3 python; do
    if command -v "$c" >/dev/null 2>&1 && "$c" -c "import zipfile" >/dev/null 2>&1; then
        PY="$c"
        break
    fi
done
[ -n "$PY" ] || { echo "ERROR: python3 not found (needed to extract zip/jar files)" >&2; exit 1; }

fetch() { # url out sha256
    local url="$1" out="$2" want="$3"
    if [ -f "$out" ] && [ "$(sha256sum "$out" | awk '{print $1}')" = "$want" ]; then
        return 0
    fi
    echo "  downloading $(basename "$out")"
    curl -fL --retry 4 --retry-delay 2 --connect-timeout 30 -o "$out.part" "$url"
    local got
    got="$(sha256sum "$out.part" | awk '{print $1}')"
    if [ "$got" != "$want" ]; then
        echo "ERROR: sha256 mismatch for $out" >&2
        echo "  expected $want" >&2
        echo "  got      $got" >&2
        rm -f "$out.part"
        exit 1
    fi
    mv -f "$out.part" "$out"
}

echo "==> [1/3] sherpa-onnx v${SHERPA_VERSION} (classes.jar + JNI for: ${ABIS})"
AAR="$CACHE/sherpa-onnx-${SHERPA_VERSION}.aar"
fetch "https://github.com/k2-fsa/sherpa-onnx/releases/download/v${SHERPA_VERSION}/sherpa-onnx-${SHERPA_VERSION}.aar" "$AAR" "$SHERPA_SHA"
"$PY" - "$AAR" "$TP" "$ABIS" <<'PY'
import os, shutil, sys, zipfile
aar, tp, abis = sys.argv[1], sys.argv[2], sys.argv[3].split()
with zipfile.ZipFile(aar) as z:
    with open(os.path.join(tp, "sherpa", "classes.jar"), "wb") as dst:
        dst.write(z.read("classes.jar"))
    for abi in abis:
        d = os.path.join(tp, "jni", abi)
        os.makedirs(d, exist_ok=True)
        for lib in ("libonnxruntime.so", "libsherpa-onnx-jni.so"):
            with z.open("jni/%s/%s" % (abi, lib)) as src, open(os.path.join(d, lib), "wb") as dst:
                shutil.copyfileobj(src, dst)
print("  extracted classes.jar + JNI libs for: " + " ".join(abis))
PY

echo "==> [2/3] kotlin-stdlib + annotations"
fetch "https://repo1.maven.org/maven2/org/jetbrains/kotlin/kotlin-stdlib/2.0.21/kotlin-stdlib-2.0.21.jar" "$CACHE/kotlin-stdlib-2.0.21.jar" "$KOTLIN_SHA"
fetch "https://repo1.maven.org/maven2/org/jetbrains/annotations/13.0/annotations-13.0.jar" "$CACHE/annotations-13.0.jar" "$ANNOT_SHA"
# Strip module-info / multi-release entries so d8 only sees plain Java 6/8 class files.
"$PY" - "$CACHE/kotlin-stdlib-2.0.21.jar" "$CACHE/annotations-13.0.jar" "$TP" <<'PY'
import os, sys, zipfile
tp = sys.argv[-1]
for src in sys.argv[1:-1]:
    base = os.path.basename(src)
    name = "kotlin-stdlib.jar" if base.startswith("kotlin-stdlib") else "annotations.jar"
    dst = os.path.join(tp, name)
    with zipfile.ZipFile(src) as zin, zipfile.ZipFile(dst, "w", zipfile.ZIP_DEFLATED) as zout:
        for item in zin.infolist():
            n = item.filename
            if n.endswith("/") or n.endswith("module-info.class") or n.startswith("META-INF/versions/"):
                continue
            if n.startswith("META-INF/") and not n.endswith(".class"):
                if not n.endswith("MANIFEST.MF"):
                    continue
            zout.writestr(item, zin.read(n))
print("  prepared kotlin-stdlib.jar + annotations.jar for javac/d8")
PY

echo "==> [3/3] ${MODEL_NAME} voice model (Kokoro-82M-v1.1-zh int8, zh + en, 103 speakers)"
# Old aishell3 assets are no longer used by LocalTts; drop them so they are not packaged.
rm -f "$ASSETS/lexicon.txt" "$ASSETS/phone.fst" "$ASSETS/date.fst" "$ASSETS/number.fst"
NEED=0
for f in model.onnx voices.bin tokens.txt lexicon-us-en.txt lexicon-zh.txt phone-zh.fst date-zh.fst number-zh.fst espeak-ng-data/phondata; do
    [ -s "$ASSETS/$f" ] || NEED=1
done
if [ "$NEED" = "1" ]; then
    TAR="$CACHE/${MODEL_NAME}.tar.bz2"
    fetch "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/${MODEL_NAME}.tar.bz2" "$TAR" "$MODEL_SHA"
    rm -rf "$CACHE/model_extract"
    mkdir -p "$CACHE/model_extract"
    # espeak-ng-data IS required: the Kokoro frontend in sherpa-onnx 1.12.x always initialises
    # espeak-ng (fallback pronunciation for OOV words); LocalTts copies it out of assets on first
    # use. dict / lexicon-gb-en / README / LICENSE are not needed and are not packaged.
    tar -xjf "$TAR" -C "$CACHE/model_extract" --strip-components=1 \
        "${MODEL_NAME}/model.int8.onnx" "${MODEL_NAME}/voices.bin" "${MODEL_NAME}/tokens.txt" \
        "${MODEL_NAME}/lexicon-us-en.txt" "${MODEL_NAME}/lexicon-zh.txt" \
        "${MODEL_NAME}/phone-zh.fst" "${MODEL_NAME}/date-zh.fst" "${MODEL_NAME}/number-zh.fst" \
        "${MODEL_NAME}/espeak-ng-data"
    cp -f "$CACHE/model_extract/model.int8.onnx" "$ASSETS/model.onnx"
    for f in voices.bin tokens.txt lexicon-us-en.txt lexicon-zh.txt phone-zh.fst date-zh.fst number-zh.fst; do
        cp -f "$CACHE/model_extract/$f" "$ASSETS/$f"
    done
    rm -rf "$ASSETS/espeak-ng-data"
    cp -R "$CACHE/model_extract/espeak-ng-data" "$ASSETS/espeak-ng-data"
fi

echo "==> offline TTS dependencies ready"
ls -l "$TP/sherpa/classes.jar" "$TP/kotlin-stdlib.jar" "$ASSETS/model.onnx"
