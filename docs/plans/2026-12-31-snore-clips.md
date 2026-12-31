# Snore clips from solo naps: Implementation Plan

> Project rule (CLAUDE.md): Sonnet implements, Opus reviews each diff and runs the checks, then commits. Implementers don't commit. Tasks run in order.

**Goal:** record a nap, count snoring minutes, and keep short snore clips on the phone.
**Architecture:** the microphone service feeds half-second blocks of sound to `NapRecorder`, which has no Android code: it holds the last 15 s, asks a `Recogniser` for scores, and applies the rules in `SnoreRules`. Clips and naps go to `ClipStore` and the existing database. Two plain screens read from there.
**Tech:** Kotlin, Views, platform SQLite, LiteRT 1.4.2. Tests: Robolectric `@Config(sdk = [35])`.
**Spec:** [2026-12-31-snore-clips-design.md](../superpowers/specs/2026-12-31-snore-clips-design.md). Exact screen texts and rules live there; not repeated here.

**Start condition:** a working build. The owner's Mac has one. A cloud session has no Android SDK and only JDK 21, so first install JDK 17, the command-line tools from `dl.google.com`, platform 36 and matching build tools, and get the existing tests passing. Don't commit `local.properties`.

## Global Constraints
- One new dependency: `com.google.ai.edge.litert:litert:1.4.2`. No MediaPipe. No paid service.
- New permissions, and no others: `RECORD_AUDIO`, `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_MICROPHONE`, `WAKE_LOCK`.
- Every number from the spec's section 4 is a named constant in `SnoreRules.kt`, once.
- Only clips the rules pick are ever written to disk. Never log sound or speech scores for a rejected clip.
- Colours through theme attributes only. Tap targets at least 48 dp. DESIGN.md spacing and type sizes.
- Test first; see it fail. Never weaken a test. The only existing test allowed to change: `everyUpgradeEndsWithTheSameTables`, for version 5 and the two new tables.
- Made-up names only: the repo is public. No recordings in the repo.

## Review Focus
- A call arrives mid-nap: Android sends silence, not an error. It must count as blocked, not as quiet sleep.
- The phone's clock or time zone changes mid-nap: length comes from the samples heard, not the clock.
- The app is killed mid-nap and opened days later: the nap reads `Stopped early at …`, not a days-long nap.
- `Stop` is tapped mid-snore: the unfinished clip is saved shorter, not lost, and nothing crashes on missing sound.
- `Record snoring` is tapped twice, or the screen rotates while starting: one nap, not two.

## Files
| File | Does |
|---|---|
| `SnoreRules.kt` | constants; which pieces are snores, snoring minutes, which clips to keep |
| `NapRecorder.kt` | the last 15 s of sound, cutting pieces and clips, boost, blocked time |
| `NapDb.kt` | nap and clip rows, as extension functions on `Db` (like `CsvRestore.kt`) |
| `ClipStore.kt` | WAV files, the 200 MB limit, deleting |
| `Recogniser.kt` | the interface, and YAMNet through LiteRT |
| `SnoreService.kt` | microphone, notification, wake lock, start and stop |
| `SnoreActivity.kt`, `NapActivity.kt` | the list of naps; one nap |
| `ClipPlayer.kt` | plays one clip at a time |

### Task 1: Rules and recorder
**Files:** create `SnoreRules.kt`, `NapRecorder.kt`; tests `SnoreRulesTest`, `NapRecorderTest` (plain JUnit)

**Produces:** positions are sample counts from the start of the nap, at 16,000 a second.
```kotlin
enum class ClipKind { SNORE, OTHER }
class Scores(val snore: Float, val speech: Float)
fun interface Recogniser { fun scores(piece: FloatArray): Scores }          // 15,600 samples, -1..1
class ClipSpec(val from: Long, val kind: ClipKind, val score: Float, val loudness: Float) // loudness: dBFS
interface ClipSink { fun save(spec: ClipSpec, pcm: ShortArray); fun remove(spec: ClipSpec) }
class SnoreRules { fun add(start: Long, s: Scores, loudness: Float): List<Decision>; fun finish(): List<Decision>; val snoreMs: Long }
sealed interface Decision { class Save(val spec: ClipSpec, val replaces: ClipSpec?) : Decision }
class NapRecorder(private val recogniser: Recogniser, private val sink: ClipSink) {
    fun hop(samples: ShortArray, blocked: Boolean)   // exactly 7,800 samples
    fun finish()
    val heardMs: Long; val snoreMs: Long; val blockedMs: Long
}
```

**Decisions the spec leaves open:**
- A piece is 15,600 samples, and one starts every 7,800. Loudness is the piece's RMS in dBFS, floor -100.
- Snoring minutes: from the start of a stretch's first snore piece to the end of its last one. "10 seconds apart" is from the end of one snore piece to the start of the next. An open stretch counts already.
- A snore clip starts 2 s before its piece, or at 0. The decision comes once its 10 s have been heard. If speech rejects it, the 30 s wait and the limit of 60 don't count it.
- "Stands out from the background": at least 10 dB above the median loudness of the previous 120 pieces, with at least 20 to go on.
- An other sound is decided once 10 s have passed with no snore. While one is waiting, a louder one replaces it. When 10 are kept, a louder one replaces the quietest (`replaces`, which the recorder passes to `sink.remove`).
- A hop is blocked if the caller says so or if every sample is 0. Pieces touching a blocked hop aren't scored and don't count as background. Clips aren't cut across a blocked hop.
- Boost, for the recogniser only: gain = 0.1 / RMS, kept between 1 and 31.6 (30 dB), then clipped to -1..1.
- `finish()` saves waiting clips with the sound there is. A waiting other sound is saved if no snore came.

**Steps**
- [ ] Write `SnoreRulesTest`: `scoreAtLimitIsSnore` (0.3 yes, 0.29 no), `gapOfTenSecondsJoins`, `longerGapSplits`, `openStretchCounts`, `clipsThirtySecondsApart`, `sixtyClipsThenMinutesStillCount`, `speechRejectsClipAndFreesTheSlot`, `otherSoundNeedsTenDecibels`, `otherSoundNearSnoreDropped` (snore 9 s before, and 9 s after), `louderOtherReplacesQuietest`, `noOtherSoundsBeforeBackgroundKnown`.
- [ ] Write `NapRecorderTest` with a fake recogniser: `clipStartsTwoSecondsBefore` (use a counting ramp as sound and check the first sample), `clipIsTenSeconds`, `clipAtStartIsClamped`, `stopMidSnoreSavesShortClip`, `silenceCountsAsBlocked`, `blockedPiecesNotScored`, `quietSoundBoostedForRecogniserOnly` (RMS 0.001 reaches it at 0.0316; the saved clip is unchanged), `loudSoundNotReduced`, `heardComesFromSamples`.
- [ ] Run `./gradlew :app:testDebugUnitTest --tests '*SnoreRulesTest' --tests '*NapRecorderTest'`; see them fail. Implement. Run again: pass.

### Task 2: Naps and clips on disk
**Files:** create `NapDb.kt`, `ClipStore.kt`; modify `Db.kt`, `res/xml/data_extraction_rules.xml`; tests `NapDbTest`, `ClipStoreTest`, `DbTest`, `PrivacyTest`

**Consumes:** `ClipKind`, `ClipSpec`.
**Produces:**
```kotlin
enum class NapEnd { STOPPED, LIMIT, INTERRUPTED }
const val BOTH = 0L
data class Nap(val id: Long, val who: Long, val startedAt: Long, val endedAt: Long, val snoreMs: Long, val blockedMs: Long,
               val end: NapEnd?, val clipsDeleted: Int, val clipsSkipped: Int)          // end null: recording
data class SnoreClip(val id: Long, val napId: Long, val at: Long, val file: String, val kind: ClipKind,
                     val score: Float, val loudness: Float, val marked: Boolean, val who: Long?)   // marked: the kind is wrong; who: null is unlabelled
fun Db.startNap(who: Long, at: Long): Long                // a person's id, or BOTH
fun Db.setNapWho(id: Long, who: Long)                     // clip labels are kept
fun Db.labelClip(id: Long, who: Long?)
fun Db.updateNap(id: Long, heardMs: Long, snoreMs: Long, blockedMs: Long, end: NapEnd?) // ended_at = started_at + heardMs
fun Db.naps(): List<Nap>                                  // newest first
fun Db.clips(napId: Long): List<SnoreClip>                // oldest first
fun Db.markClip(id: Long, marked: Boolean)
fun Db.closeInterruptedNaps(runningId: Long?): List<Long> // ids of those under 1 minute, for the caller to delete
class ClipStore(context: Context, db: Db, limitBytes: Long = 200_000_000, freeBytes: () -> Long = …) {
    fun save(napId: Long, startedAt: Long, spec: ClipSpec, pcm: ShortArray): Long?      // clip id; null if not saved
    fun remove(clipId: Long); fun deleteNap(napId: Long)
    fun read(clip: SnoreClip): ShortArray?                // null if the file is gone
}
```

**Decisions:**
- Database version 5, through one shared function as version 4 did. `nap(id INTEGER PRIMARY KEY, who INTEGER NOT NULL, started_at INTEGER NOT NULL, ended_at INTEGER NOT NULL, snore_ms INTEGER NOT NULL DEFAULT 0, blocked_ms INTEGER NOT NULL DEFAULT 0, end_reason TEXT, clips_deleted INTEGER NOT NULL DEFAULT 0, clips_skipped INTEGER NOT NULL DEFAULT 0)`; `snore_clip(id INTEGER PRIMARY KEY, nap_id INTEGER NOT NULL, at INTEGER NOT NULL, file TEXT NOT NULL, kind TEXT NOT NULL, score REAL NOT NULL, loudness REAL NOT NULL, mark INTEGER NOT NULL DEFAULT 0, who INTEGER)`.
- Files: `filesDir/snores/<nap id>/<spec.from>.wav`, 16-bit mono PCM with the standard 44-byte header. Write to a `.tmp`, rename, then add the row.
- After each save, delete the oldest clips (file and row) until under the limit, adding to that nap's `clips_deleted`. Under 500,000,000 bytes free: save nothing and add to `clips_skipped`.
- `<device-transfer>` excludes `file` / `snores` only, so weigh-ins still move to a new phone.

**Steps**
- [ ] Write `NapDbTest`: `savedNapReadsBack`, `endComesFromHeardTimeNotClock`, `interruptedNapClosed`, `interruptedShortNapReturnedForDeletion`, `runningNapLeftAlone`, `markAndUnmark`, `napWhoChanges`, `clipLabelledAndCleared`, `clipsStartUnlabelled`. `ClipStoreTest`: `wavRoundTrip`, `oldestDeletedFirstAndCounted`, `minutesStayWhenClipsGo`, `nearlyFullPhoneSkips`, `deleteNapTakesFilesAndRows`, `missingFileReadsNull`. `DbTest`: `upgradesV4KeepsEverything`; extend `everyUpgradeEndsWithTheSameTables` to start from 4 too. `PrivacyTest`: `clipsStayOutOfPhoneTransfer` (parses the XML: `snores` excluded, nothing else in that section).
- [ ] See them fail, implement, then run the full suite: `./gradlew :app:testDebugUnitTest`. Pass.

### Task 3: Recogniser and recording service
**Files:** create `Recogniser.kt` (move the interface here), `SnoreService.kt`, `app/src/main/assets/yamnet.tflite`; modify `app/build.gradle.kts`, `AndroidManifest.xml`; tests `SnoreServiceTest`, `ModelFileTest`

**Consumes:** `NapRecorder`, `ClipStore`, `NapDb` functions.
**Produces:**
```kotlin
class YamnetRecogniser(context: Context) : Recogniser, Closeable
interface Mic : Closeable { fun read(into: ShortArray): Boolean; val silenced: Boolean } // false: the microphone failed
class SnoreService : Service() {
    companion object {
        @Volatile var runningNap: Long?          // the recording nap, or null
        @Volatile var problem: Problem?          // why the last start or stop kept nothing; the screen shows and clears it
        fun start(c: Context, who: Long); fun stop(c: Context)
        internal var newMic: (Context) -> Mic; internal var newRecogniser: (Context) -> Recogniser   // tests replace these
    }
}
enum class Problem { TOO_SHORT, NO_MICROPHONE }
```

**Decisions:**
- Model: `https://storage.googleapis.com/mediapipe-models/audio_classifier/yamnet/float32/1/yamnet.tflite`, 4,126,810 bytes, SHA-256 `4d8b4a53282dc83ef04e3e7dbc4fbc98082e34e44ed798e16c3a0cdd4c584faf`. Input `[15600]` float, output `[1, 521]` float. Index 38 is Snoring, 0 is Speech. One thread, CPU.
- `ndk { abiFilters += "arm64-v8a" }` for `release` only, so debug still runs on an emulator.
- Microphone: `VOICE_RECOGNITION` source (no automatic level changes), 16 kHz mono 16-bit, a buffer of at least 2 s. `silenced` comes from `AudioRecordingCallback` and `isClientSilenced`.
- One worker thread reads and scores. A partial wake lock is held while recording, with a timeout of 4 h 5 min.
- `START_NOT_STICKY`. A start while recording does nothing. `updateNap` runs every minute and at the end. At 4 hours of heard sound it ends as `LIMIT`; a failed read ends as `INTERRUPTED`.
- Under 1 minute, the nap and its clips are deleted: `TOO_SHORT`, or `NO_MICROPHONE` if the microphone failed.
- Notification channel `snoring`, low importance, ongoing. Tapping opens `SnoreActivity`, which doesn't exist until Task 4: leave the tap out here and add it there.
- On stop, log one line under `Bloblog`: length, snoring minutes, clip counts, blocked time, and the lowest and highest snore score.

**Steps**
- [ ] Write `ModelFileTest.bundledModelIsTheCheckedOne` (size and SHA-256). Write `SnoreServiceTest` with a fake mic and recogniser: `recordsAndSavesNap`, `secondStartIgnored`, `stopsAtFourHours`, `failedMicEndsAsInterrupted`, `shortNapDeleted`, `silencedMicCountsAsBlocked`, `savesEveryMinute`, `wakeLockReleasedOnEveryEnding`, `notificationHasStop`, `manifestDeclaresMicrophoneType`.
- [ ] See them fail, implement, run the full suite: pass.
- [ ] Build the release APK. Check with `apkanalyzer`: the permissions are the old ones plus the four above, only `arm64-v8a` is inside, and note the size (expected about 11 MB). LiteRT's engine can't run in these tests, so YAMNet on the phone is first proven in Task 6's phone checks: confirm R8 kept `org.tensorflow.lite` classes used from native code.

### Task 4: Snoring and nap screens
**Files:** create `SnoreActivity.kt`, `NapActivity.kt`, `ClipPlayer.kt`; modify `AndroidManifest.xml`, `SnoreService.kt` (notification tap); tests `SnoreActivityTest`, `NapActivityTest`

**Consumes:** `SnoreService`, `ClipStore`, `NapDb` functions.
**Produces:** `SnoreActivity` with intent extra `EXTRA_START = "start"`; `NapActivity` with `EXTRA_NAP_ID = "nap_id"`; `fun minText(ms: Long): String` and `fun lengthText(ms: Long): String` in `SnoreActivity.kt`.

**Decisions:**
- `minText`: whole minutes, rounded down; `under 1 min` for 1 to 59 s. `lengthText`: `45 min`, `1 h 05 min`.
- `EXTRA_START` is acted on once, only when `savedInstanceState` is null. Both activities are not exported.
- The first-use dialog has `Cancel` / `Continue`, and shows only while the permission isn't granted. After a refusal, the button is `Open settings`.
- When the screen opens, it calls `closeInterruptedNaps(runningNap)` and deletes the short ones. While recording, it refreshes every 5 s.
- Extra texts: `Stopped after 4 hours.`; `Too short to keep.`; `Couldn't use the microphone. Try again.`; `This clip isn't on this phone.`; with no naps, `Record a nap to hear if you snore.` Delete dialog: title `Delete this nap?`, message `Its clips are deleted too. This can't be undone.`, `Cancel` / `Delete`.
- Order when starting: microphone permission, then `Who's napping?`, then record. The name lists use `Db.activePeople(mode)`. Name chips look like the tag chips in the row sheet and announce on or off (`isSelected`).
- `ClipPlayer` reads the WAV, raises it so the peak is at -3 dBFS, by at most 40 dB, and plays it with `AudioTrack`. It stops when the screen is left. `loudest` marks the snore clip with the highest loudness.
- `Delete nap` isn't shown for the nap being recorded.

**Steps**
- [ ] Write `SnoreActivityTest`: `textsForLengths` (0:59, 1:00, 59:59, 1:05:00), `startAsksThenRecords`, `twoPeopleAskWho`, `cancelWhoRecordsNothing`, `justMeDoesNotAsk`, `refusalOffersSettings`, `rotationStartsOneNap`, `recordingShowsStopAndMinutes`, `napsNewestFirst`, `staleNapReadsStoppedEarly`, `problemsShownOnce`. `NapActivityTest`: `showsSnoresAndOtherSounds`, `loudestLabelled`, `changeWho`, `bothNapLabelsClips`, `labelClearedByTappingAgain`, `onePersonNapHasNoLabels`, `justMeHidesWho`, `markCountsAndUndo`, `markKeepsMinutes`, `blockedTimeShownOnlyIfAny`, `noSnoresText`, `deletedClipsText`, `skippedClipsText`, `deleteNapAsksFirst`, `playingAnotherStopsTheFirst`, `playbackBoostIsLimited`, `tapTargetsAtLeast48dp`.
- [ ] See them fail, implement, run the full suite: pass.

### Task 5: Home row
**Files:** `HomeAdapter.kt`, `MainActivity.kt`; test `HomeTest`

**Consumes:** `SnoreService.runningNap`, `SnoreActivity.EXTRA_START`, `Db.naps()`, `minText`.
- `class HomeItem.Snoring(val line: String, val recording: Boolean)`, placed after `Graph` on every person's tab, not Compare. Its last nap is the newest whose `who` is that person or `BOTH`. `HomeAdapter` gains `onSnoring: () -> Unit = {}` and `onSnoringButton: () -> Unit = {}`.
- The button opens `SnoreActivity` with `EXTRA_START`, or calls `SnoreService.stop` while recording. Home redraws once a minute while recording and visible, keeping its scroll position. It closes interrupted naps when it resumes, as the Snoring screen does.
- [ ] Tests: `snoringRowOnEachPersonsTab`, `notOnCompare`, `rowShowsThatPersonsLastNap`, `snoringRowBeforeFirstNap`, `snoringRowShowsLastNap`, `recordButtonStarts`, `stopButtonWhileRecording`, `snoringRowNotSwipeable`. See them fail, implement, run the full suite: pass.

### Task 6: Privacy text, docs and phone checks
**Files:** `PrivacyActivity.kt`, `PrivacyTest.kt`, `README.md`, `SPEC.md`, `DESIGN.md`, `PRD.md`, `docs/PHONE-TESTS.md`, `CLAUDE.md` (APK size), the design's status line
- [ ] Test `privacyTextCoversMicrophone` with the spec's exact sentence, added after the existing text. See it fail, then change `PrivacyActivity`.
- [ ] `PRD.md`: US-26 with the tests above; decisions for listening live over recording everything, LiteRT over MediaPipe (size), and the owner's rule that the project stays free, with no paid services, which is why it avoids cloud services. Narrow D-9 to allow LiteRT. Backlog: the design's section 8.
- [ ] `README.md`: YAMNet and LiteRT are Apache 2.0.
- [ ] `PHONE-TESTS.md`, section F, from the design's section 7, plus: one nap with the fan or air conditioning on and one without; a call during a nap; `Stop` from the notification; force-stop, then reopen; a normal weigh-in is still caught while recording.
- [ ] Full suite and release build: pass.
