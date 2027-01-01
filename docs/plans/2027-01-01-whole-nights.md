# Whole nights, quick start and bedtime reminder: Implementation Plan

> Project rule (CLAUDE.md): Sonnet implements, Opus reviews each diff and runs the checks, then commits. Implementers don't commit. Tasks run in order.

**Goal:** record whole nights, start with one tap from anywhere, and be reminded at bedtime.
**Spec:** [2027-01-01-whole-nights-design.md](../superpowers/specs/2027-01-01-whole-nights-design.md). Exact texts live there.
**Tech:** as [2026-12-31-snore-clips.md](2026-12-31-snore-clips.md). Tests: Robolectric `@Config(sdk = [35])`.

## Global Constraints
- No new dependencies and no new permissions. No exact alarms.
- The microphone only starts from `SnoreActivity`, while it is on screen.
- Limits stay named constants in `SnoreRules.kt`. Names in code stay `nap`; only what people read changes.
- Test first; see it fail. Never weaken a test. Existing tests may change only for the new limits (4 to 12 hours, 60 to 120 clips) and the wording table.
- Made-up names only. Never say something works on a phone: it hasn't been tried.

## Review Focus
- Daylight saving, and flying to another time zone: the reminder comes at the local time, once a day.
- `Record snoring` tapped in Quick Settings with the Snoring screen already open: it still starts.
- Two taps on the button: one recording.
- Thinning while a clip failed to save, or was already deleted by the 200 MB limit: nothing crashes.
- Force-stop clears alarms: opening the app sets the reminder again.

### Task 1: Whole nights
**Files:** `SnoreRules.kt`, `NapRecorder.kt`, `SnoreService.kt`, `SnoreActivity.kt`, `NapActivity.kt`, `MainActivity.kt`, `PrivacyActivity.kt`, and their tests

- `Decision` gains `class Remove(val spec: ClipSpec)`; the recorder passes it to `sink.remove`. Thinning emits the removals before the new clip's `Save`.
- Thinning keeps the earliest clip, walks forward, and drops each one closer than the gap to the last kept. It includes the new clip: if the new clip is the one to go, it isn't saved.
- `minText` from 60 minutes up reads like `lengthText`.
- [x] Tests: `SnoreRulesTest`: `hundredAndTwentyClipsThenThinned`, `gapDoublesUntilOneGoes`, `newGapAppliesAfterwards`, `thinnedClipsSpanTheNight` (12 h of steady snoring: at most 120 kept at any time, the last from the final 10 minutes, no gap over twice the current one), `minutesKeepCountingWhenThinned`. `NapRecorderTest.thinnedClipsAreRemoved`. `SnoreServiceTest`: `stopsAtTwelveHours` (replaces `stopsAtFourHours`), `thinningAClipThatWasNotSaved`. `SnoreActivityTest`: `snoringOverAnHour`, and the wording.

### Task 2: Quick Settings button
**Files:** create `SnoreTile.kt`; modify `AndroidManifest.xml`, `SnoreService.kt`, `SnoreActivity.kt`; test `SnoreTileTest`, `SnoreActivityTest`

- `class SnoreTile : TileService()`, exported with `BIND_QUICK_SETTINGS_TILE`. A single-colour vector icon.
- `fun startIntent(c: Context): Intent` in `SnoreActivity`'s companion: `EXTRA_START`, `NEW_TASK | CLEAR_TOP | SINGLE_TOP`. The button and the reminder both use it, and `onNewIntent` acts on it.
- `SnoreService` calls `TileService.requestListeningState` when a recording starts and ends.
- [x] Tests: `tileStartsThroughTheScreen`, `tileLitWhileRecording`, `tileStopsWithoutUnlocking`, `lockedPhoneUnlocksFirst`, `startWhileScreenIsOpen`, `startWhileRecordingDoesNothing`, `addRowOnlyOnAndroid13`, `addRowGoesOnceAdded`.

### Task 3: Bedtime reminder
**Files:** create `Bedtime.kt`; modify `AndroidManifest.xml`, `Scanner.kt` (if `BootReceiver` is there), `SnoreActivity.kt`, `MainActivity.kt`, `SnoreService.kt`; test `BedtimeTest`, `SnoreActivityTest`

- `object Bedtime { fun get(c): LocalTime?; fun set(c, time: LocalTime?); fun schedule(c) }`, kept in the `settings` preferences. `internal fun nextBedtime(now: ZonedDateTime, time: LocalTime): ZonedDateTime`, always after `now`.
- `BedtimeReceiver`, not exported for the alarm; it shows the notification and schedules the next. `setAndAllowWhileIdle`, `RTC_WAKEUP`, one alarm at a time.
- `schedule` also runs on boot, app update, `TIME_SET`, `TIMEZONE_CHANGED`, and when Home opens. Setting it again must not show a second reminder the same evening.
- [x] Tests: `nextBedtimeLaterToday`, `nextBedtimeTomorrow`, `nextBedtimeAcrossClockChange`, `offByDefault`, `setSchedulesOneAlarm`, `turnOffCancels`, `reminderShownAndNextSet`, `notShownWhileRecording`, `goesWhenRecordingStarts`, `reminderStartsThroughTheScreen`, `setAgainAfterBootUpdateAndZoneChange`, `noSecondReminderSameEvening`, `refusedNotificationsKeepItOff`.

### Task 4: Docs
**Files:** `SPEC.md`, `PRD.md` (US-28 whole nights, US-29 quick start and reminder, decisions, backlog), `DESIGN.md`, `README.md`, `docs/PHONE-TESTS.md` (section G, from the spec's section 6), status lines of both designs
- [x] Describe what was built, from the code. Full suite and release build: pass.
