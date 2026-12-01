#!/bin/bash
# Manual headless build (no Gradle): aapt2 -> javac -> d8 -> zipalign -> apksigner
# Same pattern as the PhotosBridge builds (Oct 18, 2026), adapted for the
# Nov 25 toolchain: JDK 17 + Android SDK 34.
# Difference from PhotosBridge: this app uses its own R resources, so aapt2
# link runs first with --java to generate R.java before javac.
# v0.7.1 adds Firebase Messaging (vendored in libs/, see libs/README.md):
# the 8 AAR resource trees are compiled and linked with --extra-packages
# (each library gets its own R class — the manual equivalent of the
# Gradle manifest/resource merge), and all 55 jars go on the javac
# classpath and into d8. v0.7.1: the FirebaseInitProvider is NOT
# declared in the manifest (lazy init in FirebaseInit.java instead —
# the provider was the prime suspect in the v0.7 launch crash).
set -e
cd "$(dirname "$0")"
SDK=$HOME/android-sdk
BT=$SDK/build-tools/34.0.0
JAR=$SDK/platforms/android-34/android.jar
export JAVA_HOME=$HOME/java/jdk17
export PATH=$JAVA_HOME/bin:$PATH
mkdir -p build/classes build/dex build/res_compiled build/gen dist
# Build hygiene (learned in M2): wipe the compiled classes first —
# stale .class files once shipped a deleted class in the APK.
rm -rf build/classes build/dex
mkdir -p build/classes build/dex
[ -f debug.keystore ] || keytool -genkeypair -keystore debug.keystore \
  -alias androiddebugkey -keyalg RSA -keysize 2048 -validity 10950 \
  -storepass android -keypass android \
  -dname "CN=Android Debug,O=Personal,C=US"
$BT/aapt2 compile --dir res -o build/res_compiled/res.zip
# Firebase/AAR resources (v0.7): compile each vendored res tree.
for d in libs/aar-res/*/; do
  name=$(basename "$d")
  $BT/aapt2 compile --dir "$d" -o "build/res_compiled/${name}.zip"
done
$BT/aapt2 link -o build/unsigned.apk -I "$JAR" --manifest AndroidManifest.xml \
  build/res_compiled/res.zip \
  build/res_compiled/annotation-experimental-1.3.0.zip \
  build/res_compiled/core-1.9.0.zip \
  build/res_compiled/datastore-preferences-android-1.1.7.zip \
  build/res_compiled/firebase-common-23.0.0.zip \
  build/res_compiled/firebase-messaging-26.0.2.zip \
  build/res_compiled/lifecycle-runtime-2.3.1.zip \
  build/res_compiled/play-services-base-18.9.0.zip \
  build/res_compiled/play-services-basement-18.9.0.zip \
  -A assets \
  --min-sdk-version 26 --target-sdk-version 34 \
  --extra-packages androidx.annotation \
  --extra-packages androidx.core \
  --extra-packages androidx.core.app \
  --extra-packages androidx.core.content.res \
  --extra-packages androidx.core.graphics.drawable \
  --extra-packages androidx.core.provider \
  --extra-packages androidx.documentfile \
  --extra-packages androidx.documentfile.provider \
  --extra-packages androidx.lifecycle \
  --extra-packages androidx.savedstate \
  --extra-packages com.google.android.datatransport \
  --extra-packages com.google.android.datatransport.runtime \
  --extra-packages com.google.android.datatransport.runtime.retries \
  --extra-packages com.google.android.gms.actions \
  --extra-packages com.google.android.gms.base \
  --extra-packages com.google.android.gms.cloudmessaging \
  --extra-packages com.google.android.gms.common \
  --extra-packages com.google.android.gms.common.api \
  --extra-packages com.google.android.gms.common.api.internal \
  --extra-packages com.google.android.gms.common.internal \
  --extra-packages com.google.android.gms.common.util \
  --extra-packages com.google.android.gms.dynamic \
  --extra-packages com.google.android.gms.tasks \
  --extra-packages com.google.firebase \
  --extra-packages com.google.firebase.components \
  --extra-packages com.google.firebase.datatransport \
  --extra-packages com.google.firebase.installations \
  --extra-packages com.google.firebase.installations.remote \
  --extra-packages com.google.firebase.messaging \
  --extra-packages com.google.firebase.util \
  --java build/gen
CP="$JAR"
for j in libs/jars/*.jar; do CP="$CP:$j"; done
javac --release 8 -encoding UTF-8 -cp "$CP" -sourcepath build/gen \
  -d build/classes src/com/example/reminders/*.java
$BT/d8 --lib "$JAR" --min-api 26 --output build/dex \
  build/classes/com/example/reminders/*.class libs/jars/*.jar
(cd build && zip -q unsigned.apk -j dex/classes.dex)
$BT/zipalign -f 4 build/unsigned.apk build/aligned.apk
$BT/apksigner sign --ks debug.keystore --ks-pass pass:android \
  --key-pass pass:android --out dist/missions-v0.7.1.apk build/aligned.apk
echo "Built dist/missions-v0.7.1.apk"
