Read `docs/WHERE-WE-LEFT-OFF.md` first if it exists. It's local only and gitignored: never commit it to this public repo.

# Blob-log

Sideloaded Android app (Kotlin) that catches weigh-ins from a Yolanda broadcast-only BLE scale, assigns each to one of two people, stores them in its own database and writes the owner's weight to Health Connect.

- **Source of truth:** `SPEC.md` (behaviour, protocol, exact screen text, known gaps). `PRD.md` holds stories (US-n) and decisions (D-n).
- **Scale protocol fixture:** `docs/scale-capture-2026-11-22.txt`. Parser tests decode it.
- **Re-capture scale packets on the Mac:** run `tools/scan_scale.py` from macOS Terminal.app (not Claude's shell, where macOS kills Bluetooth access with exit 134):
  `uv run --with bleak python tools/scan_scale.py 120`
- **Build and test:** `export JAVA_HOME=/opt/homebrew/opt/openjdk@17/libexec/openjdk.jdk/Contents/Home` (no system Java), then `./gradlew :app:testDebugUnitTest :app:assembleDebug`. The SDK is at `/opt/homebrew/share/android-commandlinetools` (in the gitignored `local.properties`).
- **Install on the phone:** build `./gradlew :app:assembleRelease` (R8-shrunk, ~12 MB, debug-key signed) and install `app/build/outputs/apk/release/app-release.apk` (Google Drive or `adb install -r`). Debug APK is ~45 MB. Logs: `adb logcat -s Bloblog`.
- **Model split (owner's rule):** Opus (medium effort) plans and reviews. Sonnet (medium effort) subagents execute, working from a written plan in `docs/plans/`. Opus reviews each diff and runs the tests before anything is committed. Tell the owner when the split causes a problem.
- Views + platform SQLite; Material Components and RecyclerView allowed; no Compose, Room or chart library (PRD D-9). Code is in `app/src/main/java/app/bloblog/`.
- **Themes:** live in `app/src/main/res/values/themes.xml` as `bl_*` attributes (the DESIGN.md tokens).
- **Design spec:** `docs/superpowers/specs/2026-11-26-readings-screen-design.md`.
- **Build plan:** `docs/plans/2026-11-26-readings-screen.md`.
