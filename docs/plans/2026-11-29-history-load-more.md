# History "Show N more" and Day label: Implementation Plan

> Project rule (CLAUDE.md): Sonnet implements, Opus reviews each diff and runs the checks, then commits. Implementers don't commit.

**Goal:** History shows the 5 newest weigh-ins of the selected month, then a `Show N more` pill that reveals the rest. The empty Day graph says `No weigh-ins yet today`.

**Decided by the owner, 2026-11-29 (1A, 2–4 as recommended):** one tap shows every remaining row (not 5 at a time); switching month or person goes back to 5; unassigned rows keep their date order and can be hidden behind the pill; the History header count stays the month total. Mockup: [docs/mockups/2026-11-29-history-load-more.html](../mockups/2026-11-29-history-load-more.html), option A.

## Global constraints
- Every shell: `export JAVA_HOME=/opt/homebrew/opt/openjdk@17/libexec/openjdk.jdk/Contents/Home`. Full check: `./gradlew :app:testDebugUnitTest :app:assembleDebug`, all green.
- Colours via theme attributes only. No new dependencies, no new files in `app/src/main`.
- Smallest diff that does it. Don't refactor surrounding code.

### Task 1: Day label
- `HomeAdapter.kt:162`: `"No weigh-in yet today"` → `"No weigh-ins yet today"`.
- Update the two tests that pin the old text: `HomeTest.dayWithoutTodayShowsRun` and `EmptyGraphLabelTest.dayLabelFitsOnOneLine` (it must still fit on one line).

### Task 2: History shows 5, then `Show N more`
**Files:** `HomeAdapter.kt`, `MainActivity.kt`, `HomeTest.kt`.
1. `HomeItem`: add `class More(val count: Int) : HomeItem`.
2. `MainActivity`: add `private var showAllRows = false`. Set it to `false` in `selectTab` and in the `onMonth` callback (both already reset or set `month`). Not saved in `onSaveInstanceState`, so reopening or recreating the app goes back to 5.
3. In `render()`, after `val rows = db.historyMonth(...)`: `val shown = if (showAllRows) rows else rows.take(5)`. Build `Row`/`WhoseRow` items from `shown`, with `last = i == shown.lastIndex`. Then, if `shown.size < rows.size`, add `HomeItem.More(rows.size - shown.size)`. The `HistoryHeader` count stays computed from `rows` (unchanged).
4. `HomeAdapter`: new constructor callback `onMore: () -> Unit` (Compare passes `{}`). `MainActivity` passes `onMore = { showAllRows = true; render() }`. Render `More` as a `TextView`: text `Show ${count} more`, 14 sp, `bl_onGrey`, centred, height 40 dp, `fill(R.attr.bl_surfaceGrey, 20)` (fully rounded like the month chips), margins 16 dp left/right and 12 dp top, clickable, calls `onMore`. Its view type stays 0 (not swipeable): check `getItemViewType` and `readingIdAt` don't treat it as a row.
5. Tests in `HomeTest` (use the existing `add`, `home`, `layOut`, `listTexts` helpers; put all readings in the current month so they land in the selected month):
   - `historyShowsFiveThenMore`: 19 readings → exactly 5 texts ending in ` kg`, and `Show 14 more` present; header still `19 weigh-ins in <Mon>`.
   - `showMoreRevealsAll`: tap the `Show 14 more` view → 19 kg rows, no `Show` text.
   - `fiveRowsNoButton`: 5 readings → 5 rows, no text starting with `Show `.
   - `switchingMonthResetsToFive`: readings in two months (6+ in the current one), tap Show more, select the other month's chip and back (or `selectTab` the same person) → 5 rows and the pill again.
   - Keep every existing test passing; if one relied on more than 5 History rows being visible, give it ≤ 5 readings or tap the pill, and say which in your report.

### Task 3: Docs (same change)
- `SPEC.md` line ~81, rule 8 **Rows**: add a sub-bullet: `Only the 5 newest rows show at first. If the month has more, a pill below them reads `Show N more` (N = hidden rows); tapping it shows the rest of the month. Switching month or person, or reopening the app, goes back to 5. Unassigned rows keep their date order, so one can be behind the pill (the notice strip still points to it).`
- `SPEC.md` line ~173: `No weigh-in yet today` → `No weigh-ins yet today`.
- `DESIGN.md` Components, after **Lists**: `- **Show more pill:** under the 5th History row, 12 above, 16 side margins, 40 tall, fully rounded, `surface-grey` / `on-grey`, 14 text `Show N more`. One tap shows the whole month.`
- `PRD.md`: add `| US-20 | My History shows the latest 5 weigh-ins of a month, and I can show the rest. | `HomeTest`: `historyShowsFiveThenMore`, `showMoreRevealsAll`, `fiveRowsNoButton`, `switchingMonthResetsToFive`. |` after US-19, and `| D-15 | History shows 5 rows, then "Show N more" | Owner, 2026-11-29: "Otherwise there is just a long list of weigh-ins." One tap shows the rest of the month; it resets to 5 on any switch. |` after D-14.

## Report back
Files changed, test count before and after, and any existing test you had to change and why.

## Change after review (owner, 2026-11-29)
The filled grey pill looked like a primary action and like a fourth month chip. Replaced by option A of the second mockup section: a plain `text-muted` row `Show N more ▾`, inset 16, 48 tall, no fill (content description `Show N more`).
