# SideFlow

SideFlow is a compact Android sidebar for launching installed apps from two-column groups. Tap the edge handle to open; tap an app to launch it. Add, Edit, and Settings are directly available in the panel. The native editor has Apps, Appearance, and Handle pages. A persistent notification includes Stop.

Version **0.3.1 (code 17)** keeps application ID `eu.astancu.sideflow` and shelf format v2 for an in-place update. It restores group and app editing, adds system-derived Pixel colors with light/dark/OLED modes, and exposes panel/icon sizing and configuration export/import. The visible tap handle sits flush against the selected screen edge, while its 28 dp touch area extends inward. Handle transparency is adjustable from 0% to 90%, with a 50% default. Existing height and vertical position remain intact. Keyboard avoidance keeps the handle and panel above reserved keyboard space. Both left and right edges are supported.

The first load preserves a private original configuration and raw recovery archive. Imports validate the full document and use a durable rollback journal. Existing IDs, labels, groups, order, package targets, and legacy preferences are retained. The app does not request Internet access or add a new activation gesture. See [implementation and verification gates](docs/PIXEL_MODERNIZATION.md) and [rollback prerequisites](docs/ROLLBACK.md).

The owner accepted the same-certificate **signed R8 release**, version 0.2.4 / code13, on 15 October 2026. [Issue #10](https://github.com/anervalens-netizen/sideflow/issues/10) is closed on that acceptance. Repeated opening/closing, appearance and a FieldOps launch were accepted; the exhaustive target/lifecycle matrix and matched performance/battery measurements were not completed. See the [dated delivery and recovery record](docs/DELIVERY_20261015.md). No RAM, battery or frame-time improvement is claimed without measurements.

Build with JDK 17 and Android SDK 34:

```bash
./gradlew --no-daemon --max-workers=2 testDebugUnitTest assembleDebug assembleRelease assembleDebugAndroidTest lintDebug lintRelease
```

Android instrumentation tests require an emulator; the real-overlay tests are restricted to emulator hardware because they temporarily configure overlay input and the keyboard. A release update requires the original signing certificate; local builds without signing properties produce an unsigned release APK. Normal CI does not contain the signing key. The [0.2.4 architecture and migration record](docs/SIDEFLOW_MINIMAL.md) remains available for historical context.

SideFlow derives from [Smart Edge](https://github.com/Imtiaz-Official/Smart-Edge) by Imtiaz. The original and derivative work retain the [MIT license](LICENSE).
