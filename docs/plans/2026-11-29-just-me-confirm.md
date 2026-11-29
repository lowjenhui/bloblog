# Plan: confirm before Just me, and a fuller capture log line

Mockup: `docs/mockups/2026-11-29-just-me-confirm.html`, option A. Owner picked A and said "Build it" on 2026-11-29.
Why: a weigh-in from the second person was held back on 2026-11-29 because the app was in Just me mode, and nobody remembers switching. One tap on `Just me` in Settings switches with no question.

## 1. Confirm dialog (`SettingsActivity.switchTo`)

- When the user taps `Just me` while in Two people **and** a second person exists, show a dialog instead of switching:
  - Custom title, same layout as `RowActions.confirmDelete`: the `R.drawable.blob_question` sticker (56 dp, not read aloud), then the title text `Switch to Just me?` in the Material3 dialog title style.
  - Message: `<name>'s weigh-ins will be held back, and you'll be asked "Whose?" for each one. Their weigh-ins so far are kept.` (`<name>` = the person who isn't me).
  - Buttons `Cancel` / `Switch`. `Switch` gets `fill(R.attr.bl_select, 20)` with `bl_onSelect` text (not the danger colour). Switch → `ModePrefs.set(SOLO)` then `render()`. Cancel or back → nothing changes.
- With no second person, Just me switches straight away as now. Switching to Two people is unchanged.

## 2. Log line (`Scanner.kt`, `handleWeighIn`)

- Replace `Log.i("Bloblog", "saved ${...} kg")` with one line logged **after** assigning, built by a small pure function in `Scanner.kt` so it can be tested:
  `internal fun captureLog(weightCentiKg: Int, mode: PeopleMode, refs: Map<Long, Int>, names: Map<Long, String>, personId: Long?): String`
- Format (two decimals, people in the order of `refs` entries sorted by id):
  - `saved 80.80 kg · mode DUO · refs Alex 66.17, Sam Lee 82.10 → Sam Lee`
  - `saved 80.80 kg · mode SOLO · refs Alex 66.17 → unassigned`
- Use `Locale.ROOT` for number formatting. Compute the mode and refs once and reuse them for `assign`.

## Tests (Robolectric, `@Config(sdk = [35])`)

- `SettingsTest.justMeAsksFirst`: two people, DUO; tap `Just me` → a dialog with `Switch to Just me?` is showing and the mode is still DUO; press Cancel → still DUO.
- `SettingsTest.justMeSwitchConfirmed`: same, press `Switch` → mode is SOLO.
- `CaptureTest.captureLogLine`: the two example strings above from `captureLog`.
- Any existing test that taps Just me and expects an instant switch must confirm the dialog; don't weaken its assertion.

## Done when

`./gradlew :app:testDebugUnitTest :app:assembleDebug :app:lintDebug` passes with 0 lint errors. Don't edit docs, don't commit, don't use adb. Change only `SettingsActivity.kt`, `Scanner.kt` and the tests.
