#!/usr/bin/env bash
# Builds the APK without Gradle: aapt2 + javac + d8 + zipalign + apksigner.
# Needs: JDK 11+ (compiles with --release 8), aapt2, aapt, zipalign, apksigner, and the Android SDK's android.jar and d8.jar.
#   ANDROID_JAR=/path/android.jar  D8_JAR=/path/d8.jar  KEYSTORE=/path/release.jks (default: ./debug.jks, created)
set -euo pipefail
cd "$(dirname "$0")"
: "${ANDROID_JAR:?set ANDROID_JAR}"; : "${D8_JAR:?set D8_JAR}"
OUT=build; rm -rf "$OUT"; mkdir -p "$OUT"/{res,gen,classes}
PKG=io.github.windows200000.lbpoweramp
aapt2 compile --dir app/src/main/res -o "$OUT/res.zip"
aapt2 link -I "$ANDROID_JAR" --manifest app/src/main/AndroidManifest.xml -o "$OUT/base.apk" \
  --java "$OUT/gen" --min-sdk-version 30 --target-sdk-version 34 --version-code 2 --version-name 0.2.0 "$OUT/res.zip"
javac --release 8 -Xlint:-options -cp "$ANDROID_JAR" -d "$OUT/classes" \
  $(find app/src/main/java "$OUT/gen" -name '*.java')
java -cp "$D8_JAR" com.android.tools.r8.D8 --release --min-api 30 --lib "$ANDROID_JAR" \
  --output "$OUT" $(find "$OUT/classes" -name '*.class')
( cd "$OUT" && aapt add base.apk classes.dex >/dev/null )
zipalign -f 4 "$OUT/base.apk" "$OUT/aligned.apk"
KS="${KEYSTORE:-debug.jks}"
[ -f "$KS" ] || keytool -genkeypair -keystore "$KS" -storepass android -keypass android -alias key \
  -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=lbpoweramp"
apksigner sign --ks "$KS" --ks-pass pass:android --key-pass pass:android --out "$OUT/lbpoweramp.apk" "$OUT/aligned.apk"
echo "built $OUT/lbpoweramp.apk"
