#!/usr/bin/env bash
set -euo pipefail
ROOT="$(cd "$(dirname "$0")" && pwd)"
JAVA_HOME="${JAVA_HOME:-$ROOT/tools/jdk17}"
ANDROID_HOME="${ANDROID_HOME:-$ROOT/tools/android-sdk}"
BT="$ANDROID_HOME/build-tools/34.0.0"
ANDROID_JAR="$ANDROID_HOME/platforms/android-34/android.jar"
OUT="$ROOT/build"
FB="$ROOT/tools/firebase-sdk"
mkdir -p "$OUT/classes" "$OUT/dex"
export JAVA_HOME
export PATH="$JAVA_HOME/bin:$PATH"

# --- Resources: app res (+ real Firebase values if supplied) ---
RES_SRC="$OUT/res-src"
rm -rf "$RES_SRC" "$OUT/gen"
mkdir -p "$RES_SRC" "$OUT/gen"
cp -r "$ROOT/android/res/." "$RES_SRC/"
if [[ -f "$ROOT/google-services.json" ]]; then
  python3 "$ROOT/tools/google_services_to_res.py" \
    "$ROOT/google-services.json" "$RES_SRC/values/firebase.xml"
  echo "Firebase: real config from google-services.json"
else
  echo "Firebase: PLACEHOLDER config (push channel inert until" \
       "google-services.json is placed at repo root and rebuilt)"
fi
"$BT/aapt2" compile --dir "$RES_SRC" -o "$OUT/res.zip"

# --- Resources: Firebase/AndroidX AAR res, with generated R ---
EXTRA_PKG_ARGS=()
RES_ZIPS=("$OUT/res.zip")
if [[ -d "$FB/aar-res" ]]; then
  declare -A AAR_PKG=(
    [firebase-common-21.0.0]="com.google.firebase"
    [firebase-messaging-24.1.0]="com.google.firebase.messaging"
    [play-services-basement-18.1.0]="com.google.android.gms.common"
    [play-services-base-18.0.1]="com.google.android.gms.base"
    [core-1.2.0]="androidx.core"
    [coordinatorlayout-1.0.0]="androidx.coordinatorlayout"
  )
  for dir in "$FB/aar-res"/*/; do
    name="$(basename "$dir")"
    zip="$OUT/res-$name.zip"
    "$BT/aapt2" compile --dir "$dir" -o "$zip"
    RES_ZIPS+=("$zip")
    pkg="${AAR_PKG[$name]:-}"
    if [[ -n "$pkg" ]]; then EXTRA_PKG_ARGS+=(--extra-packages "$pkg"); fi
  done
fi
R_ARGS=()
for z in "${RES_ZIPS[@]}"; do R_ARGS+=(-R "$z"); done
"$BT/aapt2" link -o "$OUT/unsigned.apk" -I "$ANDROID_JAR" \
  --manifest "$ROOT/android/AndroidManifest.xml" \
  "${R_ARGS[@]}" --auto-add-overlay \
  --min-sdk-version 31 --target-sdk-version 34 \
  --java "$OUT/gen" \
  "${EXTRA_PKG_ARGS[@]}"

# --- Compile: app sources + generated R + Firebase classes ---
FB_LIBS=()
if [[ -d "$FB/libs" ]]; then
  for j in "$FB"/libs/*.jar; do FB_LIBS+=("$j"); done
fi
CP="$ANDROID_JAR:$ROOT/android/libs/bcprov-jdk18on-1.78.1.jar"
for j in "${FB_LIBS[@]}"; do CP="$CP:$j"; done
find "$ROOT/android/src" -name '*.java' > "$OUT/sources.txt"
find "$OUT/gen" -name '*.java' >> "$OUT/sources.txt"
"$JAVA_HOME/bin/javac" --release 17 -encoding UTF-8 -cp "$CP" \
  -d "$OUT/classes" @"$OUT/sources.txt"

# --- Dex: app classes + Firebase jars (subset jars whose classes
# are fully contained in kotlin-stdlib are dropped to avoid
# duplicate-class errors in d8). ---
DEX_INPUTS=($(find "$OUT/classes" -name '*.class'))
for j in "${FB_LIBS[@]}"; do
  case "$(basename "$j")" in
    kotlin-stdlib-common-*.jar|kotlin-stdlib-jdk7-*.jar|kotlin-stdlib-jdk8-*.jar)
      echo "dex: skipping subset jar $(basename "$j")";;
    *) DEX_INPUTS+=("$j");;
  esac
done
"$BT/d8" --min-api 31 --lib "$ANDROID_JAR" --output "$OUT/dex" \
  "${DEX_INPUTS[@]}" "$ROOT/android/libs/bcprov-jdk18on-1.78.1.jar"
cp "$OUT/unsigned.apk" "$OUT/with-dex.apk"
(cd "$OUT/dex" && zip -q "$OUT/with-dex.apk" classes*.dex)
"$BT/zipalign" -f 4 "$OUT/with-dex.apk" "$OUT/aligned.apk"
SIGN_DIR="$ROOT/tools/signing"; mkdir -p "$SIGN_DIR"; chmod 700 "$SIGN_DIR"
if [[ ! -f "$SIGN_DIR/muse-hands.keystore" ]]; then
  PASS="$(python3 -c 'import secrets;print(secrets.token_urlsafe(32))')"
  printf '%s' "$PASS" > "$SIGN_DIR/keystore-password.txt"; chmod 600 "$SIGN_DIR/keystore-password.txt"
  "$JAVA_HOME/bin/keytool" -genkeypair -keystore "$SIGN_DIR/muse-hands.keystore" -storepass "$PASS" -keypass "$PASS" \
    -alias muse-hands -keyalg RSA -keysize 4096 -validity 3650 -dname 'CN=Muse Hands Phase 0, O=Prashant Roy, C=GB'
  chmod 600 "$SIGN_DIR/muse-hands.keystore"
fi
PASS="$(cat "$SIGN_DIR/keystore-password.txt")"
"$BT/apksigner" sign --ks "$SIGN_DIR/muse-hands.keystore" --ks-pass "pass:$PASS" --key-pass "pass:$PASS" \
  --out "$ROOT/muse-hands-phase2.apk" "$OUT/aligned.apk"
"$BT/apksigner" verify --verbose --print-certs "$ROOT/muse-hands-phase2.apk" | tee "$OUT/apksigner-verify.txt"
sha256sum "$ROOT/muse-hands-phase2.apk" | tee "$OUT/apk-sha256.txt"
