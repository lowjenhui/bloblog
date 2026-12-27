# Scale pairing, steady listening, last caught, CSV restore: Implementation Plan

> Project rule (CLAUDE.md): Sonnet implements, Opus reviews each diff and runs the checks, then commits. Implementers don't commit.

**Goal:** build the four features in the approved design.
**Spec:** [2026-12-27-pairing-restore-design.md](../superpowers/specs/2026-12-27-pairing-restore-design.md) (exact texts and rules live there; not repeated here).
**Tech:** Kotlin, Views, platform SQLite, JobScheduler. Tests: Robolectric `@Config(sdk = [35])`.

## Global Constraints
- No new dependencies, no new permissions (`RECEIVE_BOOT_COMPLETED`, already held, allows persisted jobs). No database version change.
- Colours through theme attributes only. Tap targets at least 48 dp. Weights 2 decimals, `Locale.ROOT`; dates `Locale.ENGLISH`; time zone read at use.
- Test first; see it fail. Never weaken a test. The only existing tests allowed to change are the exact-text checks in `CsvExportTest`, for the four new columns.
- Android starts at most 5 scans per 30 s: never start a scan from a render function.
- Example names `Alex` and `Sam Lee`; made-up weights only.

## Review Focus
- Changing scale while a scan is running: Android ignores a second start with the same PendingIntent, so the old one must be stopped first.
- A file saved again by a spreadsheet: BOM, `\r\n` and quoted fields still parse; changed date formats are rejected, not guessed.
- Restoring the same file twice, or an old-format file and then a new one: nothing doubles.
- Restore fails halfway: no weigh-ins and no new person left behind.
- Find your scale closed right after tapping `Use this scale`: the weigh-in is still saved.

### Task A1: Pairing storage and filter
**Files:** create `Pairing.kt`; modify `Scanner.kt`, `Db.kt`; test `PairingTest`
- `object ScalePrefs { fun get(c: Context): String?; fun set(c: Context, id: String); fun autoPair(c: Context, db: Db) }`, preferences `settings`, keys `scale_id` and `scale_autopair_done`. `Db.scaleIds(): List<String>` (distinct). `autoPair` does nothing once done or paired, and only pairs an ID of 12 hex digits.
- `Scanner.start` calls `autoPair` after the permission check, then filters on `AA BB` plus the six ID bytes when paired. Extract `internal fun scanFilter(scaleId: String?): ScanFilter`.
- `Scanner.restart(context): State` = `stopScan(pendingIntent)` then `start`.
- `handleWeighIn` returns null, saving nothing, when a scale is paired and `p.scaleId` differs.
- `Scanner.state(context): State`: permission, then Bluetooth, then the last `start` result in this process; if there is none, call `start`.
- Tests: `autoPairsWhenOneScale`, `noAutoPairWithTwoScales`, `autoPairTriedOnce`, `otherScaleIgnoredWhenPaired`, `anyScaleAcceptedWhenUnpaired`, `filterCarriesScaleId`, `restartStopsFirst`.

### Task A2: Find your scale
**Files:** create `FindScaleActivity.kt`; modify `AndroidManifest.xml` (not exported), `MainActivity.kt`; test `FindScaleTest`
- A foreground callback scan (`SCAN_MODE_LOW_LATENCY`, `scanFilter(null)`) runs only while the screen is started. `internal fun onPacket(raw: ByteArray, atMs: Long)` handles each packet; only `isFinal` ones count. 60 s timeout through a main-thread `Handler`, cancelled on stop and when found.
- `Use this scale`: `ScalePrefs.set`, `Scanner.restart`, then `handleWeighIn` with the shown packet and its time, in `withContext(NonCancellable)`, then `finish()`.
- Layout: theme background, `fitsSystemWindows`, scale sticker 96 dp (bluetooth sticker for not found), title 16 sp bold, body 14 sp, button like the notice strip's (`bl_select`, radius 20, 48 dp).
- `MainActivity.onResume`: open it once (key `find_scale_shown`) when `db.me() != null`, state is `LISTENING` and nothing is paired. Also check after setup is saved and after Bluetooth is allowed.
- Tests: `showsLookingThenFound`, `measuringPacketIgnored`, `newerScaleReplacesShown`, `useThisScalePairsAndSaves`, `alreadySavedWeighInNotDoubled`, `timeoutShowsTryAgain`, `bluetoothOffShowsTryAgain`, `opensOnceWhenUnpaired`, `doesNotOpenWhenPaired`.

### Task A3: Steady listening
**Files:** create `ScanJobs.kt` (move `ScanRetryJob` there, add `ScanKeepJob`); `AndroidManifest.xml`, `Scanner.kt`, `MainActivity.kt`; test `BootTest`
- `ScanKeepJob`: job id 2, periodic 15 min, persisted; `onStartJob` calls `Scanner.start` and returns false. `ScanKeepJob.ensure(context)` schedules only if not pending (scheduling again would reset its clock). Called from `BootReceiver` and `MainActivity.onResume`.
- `BootTest` counts all pending jobs today; have it look up the retry job by id (same meaning).
- Tests: `keepJobScheduledOnceAndPersisted`, `keepJobStartsScan`.

### Task A4: Scale section in Settings
**Files:** `SettingsActivity.kt`, `Pairing.kt` (`fun scaleStatus(state: Scanner.State, lastAt: Long?, nowMs: Long, zone: ZoneId): String`), `Db.kt` (`fun lastCaughtAt(): Long?`: `last_capture`, else the newest reading); tests `PairingTest`, `SettingsTest`
- `SettingsActivity` renders in `onResume` instead of `onCreate`, so it is fresh after Find your scale.
- Tests: `statusTexts` (every status and every "last" form), `scaleRowWhenPairedAndNot`, `deletedWeighInStillCounts`.

### Task A5: Docs for A
`SPEC.md` (rule 1, Data, Settings, Find your scale, gaps 6 and 7, build status), `PRD.md` (US-2 built with its tests; new US-21 steady listening, US-22 last caught; D-19 15-minute check instead of a permanent notification).

### Task B1: New columns
**Files:** `CsvExport.kt`, `Db.kt`; test `CsvExportTest`
- `Db` gets a way to read `scale_id` and `raw_hex` for the export without adding them to `Reading`.
- `health_connect_id` is `Reading.hcId`; empty for rows with an unknown ID (B2).

### Task B2: Parse and restore
**Files:** create `CsvRestore.kt`; modify `Db.kt`, `HealthConnect.kt`; test `CsvRestoreTest`
- `data class CsvRow(val takenAt: Long, val centi: Int, val person: String, val sent: Boolean, val scaleId: String, val rawHex: String, val hcId: String?)`
- `fun parseWeighIns(text: String, zone: ZoneId): List<CsvRow>` throws `IllegalArgumentException` on anything it can't read. Columns are found by header name; the first five are required. A weight must be above 0 and at most 655.35. Without `taken_at`, use local date and time.
- `data class RestoreSummary(val added: Int, val skipped: Int, val counts: List<Pair<String?, Int>>, val newPerson: String?)`; `fun Db.previewRestore(rows): RestoreSummary`; `fun Db.restore(rows): RestoreSummary`, which works everything out again and writes in one transaction. Both share one function for the rules. `counts` covers added rows, owner first, null (no name) last.
- Unknown Health Connect ID (`yes` without an ID): store `hc_id = ''`, `hc_written = 1`. `HealthConnect.remove` on a blank ID makes no Health Connect call: it stores a new `reading-<UUID>`, marks it unwritten and returns true. `write` therefore never sees a blank ID.
- Restore doesn't touch `last_capture`.
- Tests: `roundTrip` (export, wipe, restore: same weigh-ins, people, IDs, raw data), `restoreTwiceAddsNothing`, `oldFormatThenNewFormatAddsNothing`, `oldFormatYesIsNotResent`, `idRowsAreResentUnderSameId`, `ownerFoundByHealthConnectWhenNameDiffers`, `addsSecondPerson`, `thirdNameIsUnassigned`, `namesMatchIgnoringCase`, `bomCrLfAndQuotes`, `rejectsBadHeader`, `rejectsOneBadRow`, `failureLeavesNothing`, `removeWithUnknownIdSkipsHealthConnect`.

### Task B3: Restore in Settings
**Files:** `SettingsActivity.kt`; tests `SettingsTest`
- `ActivityResultContracts.OpenDocument` with `*/*` (Drive labels CSVs inconsistently). Read at most 20 MB, UTF-8, on `Dispatchers.IO`; parse, preview and restore there too. A larger file is "not a Blob-log CSV".
- Set `PeopleMode.DUO` after a restore that added a person. Extract the texts to `internal fun restoreTitle(s)` and `restoreBody(s)`.
- `internal fun startRestore(uri: Uri)` holds the flow, so tests can call it.
- Tests: `restoreDialogTexts` (plural, singular, left-out lines), `restoreCancelChangesNothing`, `restoreConfirmedAdds`, `notABlobLogFile`, `nothingToRestore`.

### Task B4: Docs for B
`SPEC.md` (Data section, CSV columns, rule 4, messages), `README.md` ("Keep your data safe": download, reinstall, restore), `PRD.md` (US-23 restore, D-20 keep the ID in the file; backlog 7 done; US-18 columns).
