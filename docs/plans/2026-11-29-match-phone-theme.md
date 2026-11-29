# Plan: Appearance "Match phone" (option A)

Mockup: `docs/mockups/2026-11-29-appearance-match-phone.html`, option A. Owner picked A on 2026-11-29.

## Behaviour

- Settings → Appearance gets a fourth radio row at the top: `Match phone`, description `Light by day, Dark when the phone is in dark mode`, one half-white/half-dark dot (16 dp oval, left half `#ffffff`, right half `#16131d`, 1 dp `bl_divider` stroke) instead of three dots.
- While Match phone is chosen, a line under it reads `Light theme:` (12 sp... use 13 sp `bl_textMuted`) followed by two chips `Colourful` and `Calm` (32 dp tall drawn inside a 48 dp tap target, using the existing `fill(attr, radiusDp, inset)` helper; the chosen chip uses `bl_ownerTint`, the other `bl_divider` outline or plain). Indent 30 dp to line up with the row text.
- Tapping Match phone: match on, recreate. Tapping a chip: sets the light theme, recreate. Tapping Colourful / Calm / Dark: match off, that theme, recreate (as now).
- With match on, the app uses Dark when the phone's `uiMode` is night, else the chosen light theme (default Colourful).

## Code

1. `Theme.kt`:
   - `ThemePrefs` keeps key `"theme"` for the fixed choice. Add boolean `"match_phone"` (default false) and `"light_theme"` (COLOURFUL or CALM, default COLOURFUL).
   - `get(context)` still returns the **resolved** `AppTheme`, so `MainActivity` (created-theme check in onResume) needs no change. Night check: `(context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES`.
   - Add `matchPhone(c)`, `setMatchPhone(c, on)`, `lightTheme(c)`, `setLightTheme(c, t)`. Keep `set(c, t)` for the fixed theme and make it also turn match off.
   - `applyAppTheme()`: on API 33+, when match is on, call `splashScreen.setSplashScreenTheme(R.style.Theme_Bloblog_Starting)` instead of the resolved style, so the starting window follows the phone even if it switched while the app was closed.
2. Resources: in `res/values/themes.xml` add `<style name="Theme.Bloblog.Starting" parent="Theme.Bloblog.Colourful"/>`. New `res/values-night/themes.xml` with only `<style name="Theme.Bloblog.Starting" parent="Theme.Bloblog.Dark"/>`. Don't move any other style.
3. `SettingsActivity.kt` Appearance section: add the Match phone row and chip line above the three rows. The three rows show selected only when match is off. Reuse `themeRow`'s layout; don't duplicate it more than needed (a small parameter for "dots or half dot" is fine).

## Tests (Robolectric, `@Config(sdk = [35])`)

- `ThemeTest.matchPhoneFollowsNight`: match on, light = CALM. With qualifiers `notnight` → CALM; after `RuntimeEnvironment.setQualifiers("+night")` → DARK.
- `ThemeTest.fixedChoiceTurnsMatchOff`: match on, then `set(DARK)` → `matchPhone` false.
- `SettingsTest.matchPhoneShowsLightChips`: chips absent with match off; tap Match phone → after recreate the `Light theme:` line, `Colourful` and `Calm` chips exist; tap `Calm` → `lightTheme == CALM`.
- Existing tests keep passing.

## Done when

`./gradlew :app:testDebugUnitTest :app:assembleDebug :app:lintDebug` passes with 0 lint errors. Don't touch docs, don't commit.
