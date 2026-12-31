#!/usr/bin/env bash
# JDK 17 + Android SDK 34+。可通过 ANDROID_HOME、PLATFORM、BUILD_TOOLS 指定工具链。
set -euo pipefail
cd "$(dirname "$0")"
ROOT=.
APP=MHConnector
if [[ $# == 1 && $1 == --preview-only ]]; then
    ROOT=preview
    APP=MHHistory
elif [[ $# == 1 && $1 == --history-only ]]; then
    ROOT=backfill
    APP=MHBackfill
elif (( $# )); then
    echo "用法：$0 [--preview-only | --history-only]" >&2
    exit 2
fi
SDK=${ANDROID_HOME:-${ANDROID_SDK_ROOT:-/usr/lib/android-sdk}}
PLATFORM=${PLATFORM:-$(ls -1 "$SDK/platforms" | grep -E '^android-[0-9]+(\.[0-9]+)?$' | sort -V | tail -1)}
BUILD_TOOLS=${BUILD_TOOLS:-$(ls -1 "$SDK/build-tools" | grep -E '^[0-9]+\.[0-9]+\.[0-9]+$' | sort -V | tail -1)}
BT="$SDK/build-tools/$BUILD_TOOLS"
ANDROID_JAR="$SDK/platforms/$PLATFORM/android.jar"
if [[ ! -f "$ANDROID_JAR" || ! "$PLATFORM" =~ ^android-([0-9]+) ]] || (( BASH_REMATCH[1] < 34 )); then
    echo '请安装 Android SDK 34 或更高版本，并通过 ANDROID_HOME 和 PLATFORM 指定路径与平台。' >&2
    exit 1
fi
mkdir -p build out
WORK=$(mktemp -d build/pack-XXXXXXXX)
mkdir -p "$WORK/gen" "$WORK/classes" "$WORK/dex"
VERSION=$(sed -n 's/.*android:versionName="\([^"]*\)".*/\1/p' "$ROOT/AndroidManifest.xml")
APK="out/$APP-$VERSION.apk"
echo "Building $APK ($PLATFORM, Build Tools $BUILD_TOOLS)"

"$BT/aapt2" compile --dir res -o "$WORK/res.zip"
"$BT/aapt2" link -o "$WORK/unsigned.apk" -I "$ANDROID_JAR" --manifest "$ROOT/AndroidManifest.xml" \
    --java "$WORK/gen" -R "$WORK/res.zip" -A "$ROOT/assets" --auto-add-overlay
find "$ROOT/src" "$WORK/gen" -type f -name '*.java' -print > "$WORK/sources.txt"
if [[ $ROOT != . ]]; then
    while IFS= read -r name || [[ -n $name ]]; do
        printf 'src/com/operit/mhconnector/%s.java\n' "${name%$'\r'}"
    done < preview/shared-sources.txt >> "$WORK/sources.txt"
fi
if [[ $ROOT == backfill ]]; then
    printf 'src/com/operit/mhconnector/%s.java\n' HistoryJob HistoryWriter >> "$WORK/sources.txt"
fi
javac -source 8 -target 8 -nowarn -encoding UTF-8 -bootclasspath "$ANDROID_JAR:$BT/core-lambda-stubs.jar" \
    -classpath libs/api-82.jar -d "$WORK/classes" "@$WORK/sources.txt"
jar --create --file "$WORK/classes.jar" --no-manifest -C "$WORK/classes" .
java -cp "$BT/lib/d8.jar" com.android.tools.r8.D8 --min-api 21 --release --lib "$ANDROID_JAR" \
    --classpath libs/api-82.jar --output "$WORK/dex" "$WORK/classes.jar"
jar --update --file "$WORK/unsigned.apk" -C "$WORK/dex" .
"$BT/zipalign" -f -p 4 "$WORK/unsigned.apk" "$WORK/aligned.apk"

KEY_ALIAS=${KEY_ALIAS:-androiddebugkey}
if [[ -z ${KEYSTORE:-} && -z ${PASS_FILE:-} ]]; then
    KEYSTORE=build/local-debug.jks
    PASS_FILE=build/local-debug.password
    if [[ ! -e "$KEYSTORE" && ! -e "$PASS_FILE" ]]; then
        (umask 077
            head -c 24 /dev/urandom | base64 > "$PASS_FILE"
            keytool -genkeypair -keystore "$KEYSTORE" -storepass:file "$PASS_FILE" -keypass:file "$PASS_FILE" \
                -alias "$KEY_ALIAS" -keyalg RSA -keysize 2048 -validity 10000 -dname 'CN=MHConnector Local Debug,O=Android,C=US'
        )
    fi
fi
if [[ ! -f ${KEYSTORE:-} || ! -f ${PASS_FILE:-} ]]; then
    echo '请同时提供已有的 KEYSTORE 和 PASS_FILE。' >&2
    exit 1
fi
java -jar "$BT/lib/apksigner.jar" sign --ks "$KEYSTORE" --ks-pass "file:$PASS_FILE" --ks-key-alias "$KEY_ALIAS" \
    --min-sdk-version 21 --v4-signing-enabled false --out "$APK" "$WORK/aligned.apk"
java -jar "$BT/lib/apksigner.jar" verify --verbose "$APK"
"$BT/zipalign" -c -p 4 "$APK"
echo "OK  $APK"
