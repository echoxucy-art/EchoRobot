#!/usr/bin/env bash
set -euo pipefail

source_dir=$(cd "$(dirname "$0")" && pwd)
: "${JAVA_HOME:?Set JAVA_HOME to JDK 17}"
: "${MINI_T_ANDROID_JAR:?Set MINI_T_ANDROID_JAR to the API 35 android.jar}"
: "${MINI_T_BUILD_TOOLS:?Set MINI_T_BUILD_TOOLS to Android build-tools 35.0.0}"
: "${MINI_T_SPHINX_AAR:?Set MINI_T_SPHINX_AAR to the pinned CMUSphinx AAR}"
: "${MINI_T_ASSETS:?Set MINI_T_ASSETS to the prepared assets directory}"
: "${MINI_T_KEYSTORE:?Set MINI_T_KEYSTORE to the Mini T signing keystore}"
: "${MINI_T_KEY_PASSWORD:?Set MINI_T_KEY_PASSWORD to the signing password file}"
export PATH="$JAVA_HOME/bin:$PATH"

work=$(mktemp -d "${TMPDIR:-/tmp}/mini-t-build.XXXXXXXX")
trap 'rm -rf "$work"' EXIT
mkdir -p "$work/classes" "$work/dex" "$work/jni" "$work/package/lib" "$work/generated"
unzip -q "$MINI_T_SPHINX_AAR" 'classes.jar' 'jni/*' -d "$work/jni"
cp -R "$work/jni/jni/armeabi-v7a" "$work/jni/jni/arm64-v8a" "$work/package/lib/"
"$MINI_T_BUILD_TOOLS/aapt2" compile --dir "$source_dir/res" -o "$work/resources.zip"
"$MINI_T_BUILD_TOOLS/aapt2" link -I "$MINI_T_ANDROID_JAR" --manifest "$source_dir/AndroidManifest.xml" \
  -A "$MINI_T_ASSETS" --java "$work/generated" -0 mp3 -o "$work/base.apk" "$work/resources.zip"

sources=()
while IFS= read -r -d '' source; do sources+=("$source"); done < <(find "$source_dir/src" "$work/generated" -name '*.java' -print0)
"$JAVA_HOME/bin/javac" -source 8 -target 8 -encoding UTF-8 -Xlint:-options \
  -bootclasspath "$MINI_T_BUILD_TOOLS/core-lambda-stubs.jar:$MINI_T_ANDROID_JAR" \
  -classpath "$work/jni/classes.jar" -d "$work/classes" "${sources[@]}"
"$JAVA_HOME/bin/jar" cf "$work/app.jar" -C "$work/classes" .
"$MINI_T_BUILD_TOOLS/d8" --min-api 19 --lib "$MINI_T_ANDROID_JAR" --output "$work/dex" \
  "$work/app.jar" "$work/jni/classes.jar"
cp "$work/dex/classes.dex" "$work/package/"
(cd "$work/package" && zip -qr "$work/base.apk" classes.dex lib)
"$MINI_T_BUILD_TOOLS/zipalign" -f 4 "$work/base.apk" "$work/aligned.apk"
apk=${1:-"$source_dir/../Aike-Mini-T-1.15.apk"}
"$MINI_T_BUILD_TOOLS/apksigner" sign --ks "$MINI_T_KEYSTORE" --ks-pass "file:$MINI_T_KEY_PASSWORD" \
  --ks-key-alias mini-t --min-sdk-version 19 --v1-signing-enabled true --v2-signing-enabled true \
  --v4-signing-enabled false --out "$apk" "$work/aligned.apk"
"$MINI_T_BUILD_TOOLS/apksigner" verify --min-sdk-version 19 --verbose "$apk"
