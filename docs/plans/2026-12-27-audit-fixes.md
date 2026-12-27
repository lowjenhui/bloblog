# Audit fixes (2026-12-27): Implementation Plan

> Project rule (CLAUDE.md): Sonnet implements, Opus reviews the diff and runs the checks, then commits. Implementers don't commit.

**Goal:** fix the findings of the 2026-12-27 whole-codebase audit.

**Spec:** [SPEC.md](../../SPEC.md). Each task updates the SPEC lines it changes.

## Global Constraints
- No new dependencies and no new permissions beyond what a `JobService` declares. Views and platform SQLite only.
- Screen text stays exactly as in SPEC.md unless a task says otherwise.
- Test first: write the test, see it fail, then fix. Never weaken, skip or delete an existing test.
- Full check: `:app:testDebugUnitTest :app:assembleRelease :app:lintDebug`, 0 failures, 0 lint errors.

## Review Focus
- Upgrading a v2 database: existing weigh-ins keep their old Health Connect ID (`reading-<row id>`), so they can still be removed.
- Tapping the newest month's chip, then a new month starting: History moves on.
- A small clock correction (a few seconds back) during a weigh-in: still one reading.
- Bluetooth permission revoked: the retry job stops rather than looping.
- The screen closing mid-delete: data finishes, and no UI is touched on the dead screen.

### Task 1: Database v3, stable Health Connect IDs, duplicate check
**Files:** `Db.kt`, `ScalePacket.kt`, `HealthConnect.kt`; tests `DbTest`, `ScalePacketTest`; `SPEC.md` (rules 2 and 4, Data)
- `Reading` gains a last parameter `val hcId: String = "reading-$id"`. Column `reading.hc_id TEXT` (nullable): null means a legacy row, which uses the default. `saveIfNew` stores `"reading-" + UUID.randomUUID()`.
- New table `last_capture(id INTEGER PRIMARY KEY, taken_at INTEGER NOT NULL, weight_centi INTEGER NOT NULL)`, one row with id 1. `saveIfNew` compares with that row, or with the newest reading if there is none (just upgraded). It inserts the reading and replaces the row in one transaction. `delete` doesn't touch it.
- DB version 3; `onUpgrade` handles 1→3 and 2→3; `onCreate` matches.
- `shouldSave`: use `abs(nowMs - lastMs) > 120_000`.
- `HealthConnect.write` uses `r.hcId`; `remove` looks the reading up and uses its `hcId` (if the reading is gone, `"reading-$readingId"`).
- Tests: `deletedWeighInStaysDeleted` (save, delete, same packet 2 s later → null; 121 s later → saved), `hcIdsAreUniqueAcrossInstalls` (save; reset and delete the DB file; save: both row ids equal, `hcId`s differ), `upgradesV2KeepsLegacyHcId` (build a v2 file by hand with a written row id 7 → `hcId == "reading-7"`, `written`), `clockMovedBackIsNewWeighIn` (last is a day ahead → true), `smallClockCorrectionIsSameWeighIn` (5 s back → false).

### Task 2: Health Connect errors and cancellation
**Files:** `HealthConnect.kt`, `RowActions.kt`; tests `RowActionsTest`
- `hasPermission`: catch `Exception`, log a warning, return false. In it, `write` and `remove`, rethrow `CancellationException`.
- `moveReading`, `deleteReading` and each `writeIfDue` in `syncPending`: run the lock plus the Health Connect call plus the database update in `withContext(NonCancellable)`. Clear the notification there too. After it, call `currentCoroutineContext().ensureActive()` before any toast or `onChanged()`.
- Test: `closingScreenMidDeleteStillFinishes` (fake whose `remove` waits on a gate; cancel the job while it waits; open the gate; join → the row is gone, `changed == 0`) and the same for a move away from the owner.

### Task 3: Capture survives a reboot with Bluetooth off
**Files:** `Scanner.kt`, `AndroidManifest.xml`; new test `BootTest`; `SPEC.md` (rule 1, gap 7)
- `class ScanRetryJob : JobService` in `Scanner.kt`; `android:permission="android.permission.BIND_JOB_SERVICE"`, not exported.
- `BootReceiver`: if `Scanner.start` returns `BLUETOOTH_OFF` or `FAILED`, schedule the job (`ScanRetryJob.schedule(context)`, fixed job id, minimum latency 30 s, exponential backoff from 30 s). `NO_PERMISSION` never retries.
- `onStartJob` calls `Scanner.start`: retry (`jobFinished(params, true)`, return true) on `BLUETOOTH_OFF`/`FAILED`; otherwise return false. `onStopJob` returns true.
- Tests: `bootWithBluetoothOffSchedulesRetry`, `bootWithBluetoothOnSchedulesNothing`, `bootWithoutPermissionSchedulesNothing`.
- SPEC gap 7 stays: turning Bluetooth off later, while the phone is running, is still untested.

### Task 4: Home
**Files:** `MainActivity.kt`, `HomeAdapter.kt`, `RowActions.kt`, `activity_main.xml`, `Notifications.kt`, `AndroidManifest.xml`; tests `HomeTest`, `LiveUpdateTest`, a new `HeadlineLayoutTest`
- `month` is only the user's choice: null means "newest". `render()` doesn't assign it, and tapping the newest chip sets null.
- Headline: the label column gets width 0dp and weight 1, the `Space` goes, `headlineName` is one line with an end ellipsis, and line 2 may wrap.
- Time zone: `MainActivity.zone` becomes a getter; `rowFmt` and `whenFmt` become `DateTimeFormatter`s applied with `ZoneId.systemDefault()` at format time. Same patterns.
- `MainActivity` gets `launchMode="singleTop"`; the notification intent gets `FLAG_ACTIVITY_CLEAR_TOP or FLAG_ACTIVITY_SINGLE_TOP`.
- Tests: `newMonthShowsAfterSave` and `newMonthShowsAfterTappingNewestChip` (LiveUpdateTest), `rowTimesFollowTimeZone` (change `TimeZone.setDefault`, restore it in `finally`), `notificationReusesHome` (flags on the saved intent), and `settingsButtonFits` (`w360dp-h740dp-xhdpi`, native graphics, Just me, 105.70 kg five days ago, at font scales 1, 1.3 and 2 and with a 40-letter name: right edge ≤ parent width − its right padding, width ≥ 48 dp).

### Task 5: Graph
**Files:** `TrendChartView.kt`; test `TrendChartViewTest`; the Graph rules in `SPEC.md` and in the design spec
- Y axis: fit the dots **and** the average values that are drawn.
- Day labels: `12:00` at its true position (local noon), shown only when its fraction is ≤ 0.8, so not before noon and not until there is room beside `now`. `00:00` and `now` are unchanged.
- Expose `axis` and `xLabels` as `internal` with a private setter for the tests.
- Tests: `axisCoversAverageLine` (67.20 kg on days 8–13 ago, 66.00 on days 0–6: every drawn average within lo..hi), `noonLabelAtTruePosition` (18:00 → 12/18), `noNoonLabelInTheMorning` (08:00), `noNoonLabelBesideNow` (13:00).

### Task 6: Export, privacy screen, backup
**Files:** `SettingsActivity.kt`, `CsvExport.kt`, `PrivacyActivity.kt`, `AndroidManifest.xml`, new `res/xml/data_extraction_rules.xml`; tests `CsvExportTest`, new `PrivacyTest`; `README.md`, `SPEC.md`, `PRD.md`
- Move the write to `internal fun writeCsv(resolver: ContentResolver, uri: Uri, csv: String)`, using mode `"wt"`, and the name lookup to `internal fun displayName(resolver: ContentResolver, uri: Uri): String?`, which returns null on any exception. Call both on `Dispatchers.IO`, and look the name up only after a successful write.
- `PrivacyActivity`: the text goes in a `ScrollView` with `fitsSystemWindows = true`; the text keeps its 16 dp padding.
- Manifest: `allowBackup="false"` and `dataExtractionRules`. `<cloud-backup>` excludes every domain (`root`, `file`, `database`, `sharedpref`, `external`, and the `device_*` ones). No `<device-transfer>` element, so phone-to-phone transfer stays allowed.
- Tests: `overwritingTruncates` (fake provider or shadow records mode `wt`), `displayNameSurvivesProviderError`, `cloudBackupIsOff` (`FLAG_ALLOW_BACKUP` not set), `privacyTextAvoidsStatusBar`.
- Docs: SPEC and README Privacy: weigh-ins are left out of Google cloud backup; moving to a new phone by direct transfer may bring them along. PRD: decision D-18 (backup, owner, 2026-12-27) and backlog 7 noted as the only way back after a reinstall.

### Task 7: Docs only
- `PRD.md` D-17: drop the real weight.
- The example log line in `SPEC.md`, `CaptureTest`, `docs/plans/2026-11-29-just-me-confirm.md` and `docs/mockups/2026-11-29-just-me-confirm.html`: use made-up weights: 81.00, 65.70 and 81.50 (and the matching integers in the test).
- `SPEC.md` rule 1 and gap 6: pairing isn't built, so any `AA BB` scale in range is accepted, and a neighbour's weigh-in close to someone's weight would be saved as theirs. PRD US-2: mark `Not built`.

**Not in this plan:** scale pairing (a feature with its own screens), and rewriting public git history (needs the owner's explicit go-ahead).
