# libs/ — Firebase Messaging dependencies (v0.7)

Manual headless build (no Gradle): these jars are the Firebase
Messaging dependency closure, resolved from Google Maven
(`dl.google.com/dl/android/maven2`) and vendored here so the build
is reproducible offline.

- `jars/` — every dependency's classes (plain JARs copied as-is;
  AARs' `classes.jar` extracted, one file per artifact).
- `aar-res/` — the `res/` trees of the 8 AARs that ship resources,
  compiled by aapt2 in build.sh. The other AARs have no resources.

Resolved versions (Nov 30, 2026):
- com.google.firebase:firebase-messaging 26.0.2
- com.google.firebase:firebase-common 23.0.0,
  firebase-components 20.0.0, firebase-datatransport 21.0.0,
  firebase-installations 20.0.0 (+ interop 18.0.0,
  firebase-iid-interop 17.1.0, firebase-measurement-connector 19.0.0)
- com.google.android.gms:play-services-base 18.9.0,
  play-services-basement 18.9.0, play-services-tasks 18.4.0,
  play-services-cloud-messaging 17.4.0, play-services-stats 17.0.2
- com.google.android.gms:play-services-location 21.3.0 (v0.8,
  geofence arrival routine; classes.jar only — the AAR ships no
  res/, so no aar-res entry and no extra --extra-packages line;
  resolved by tools/resolve-fcm.py, Dec 1, 2026)
- com.google.android.datatransport: transport-api/backend-cct/runtime 5.0.0
- androidx.core 1.9.0 (+ annotation 1.8.1, lifecycle 2.3.1,
  fragment 1.1.0, etc. — the transitive closure)
- org.jetbrains.kotlin:kotlin-stdlib 2.1.21 (+ coroutines 1.10.2)

Re-resolve (needs network): `python3 tools/resolve-fcm.py
com.google.firebase firebase-messaging 26.0.2` downloads to
/tmp/fcm-libs; then re-run the extraction step that produced this
directory. The resolver reads POMs recursively (including
`runtime`-scope deps — the first run skipped them and resolved
stale versions).
