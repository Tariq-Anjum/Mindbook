#!/usr/bin/env bash
# Offline, SDK-only build of the Mindbook phone app (same method as LiQuiD: no Gradle, no libraries).
# Output: android/dist/Mindbook.apk. The signing key stays in android/release.keystore (never commit it).
set -euo pipefail
cd "$(dirname "$0")"
umask 077
# Needs JDK 17+ (JAVA_HOME or java on PATH) and the Android SDK with platform and build-tools 36 (ANDROID_HOME).
if [ -n "${JAVA_HOME:-}" ]; then export PATH="$JAVA_HOME/bin:$PATH"; fi
SDK="${ANDROID_HOME:-$HOME/Android/Sdk}"
BT="$SDK/build-tools/36.0.0"
JAR="$SDK/platforms/android-36/android.jar"
mkdir -p build
WORK=$(mktemp -d "$PWD/build/package.XXXXXX")
trap 'rm -rf "$WORK"' EXIT
mkdir -p "$WORK/classes" "$WORK/dex"
"$BT/aapt2" compile --dir res -o "$WORK/res.zip"
"$BT/aapt2" link -I "$JAR" --manifest AndroidManifest.xml --java "$WORK/gen" -o "$WORK/base.apk" "$WORK/res.zip"
javac --release 11 -Xlint:-options -classpath "$JAR" -d "$WORK/classes" "$WORK/gen/app/mindbook/R.java" src/app/mindbook/*.java
jar cf "$WORK/classes.jar" -C "$WORK/classes" .
"$BT/d8" --release --min-api 28 --lib "$JAR" --output "$WORK/dex" "$WORK/classes.jar"
jar uf "$WORK/base.apk" -C "$WORK/dex" classes.dex
"$BT/zipalign" -f 4 "$WORK/base.apk" "$WORK/aligned.apk"
if [ ! -f release.keystore ]; then
  keytool -genkeypair -keystore release.keystore -storepass android -keypass android -alias mindbook \
    -keyalg RSA -keysize 3072 -validity 3650 -dname CN=Mindbook >/dev/null 2>&1
fi
"$BT/apksigner" sign --ks release.keystore --ks-pass pass:android --out "$WORK/Mindbook.apk" "$WORK/aligned.apk"
"$BT/apksigner" verify "$WORK/Mindbook.apk"
mkdir -p dist
mv "$WORK/Mindbook.apk" dist/Mindbook.apk
chmod 644 dist/Mindbook.apk
(cd dist && sha256sum Mindbook.apk > SHA256SUMS)   # the release lists this; the app checks it before installing
printf 'Built android/dist/Mindbook.apk (%s bytes)\n' "$(stat -c %s dist/Mindbook.apk)"
