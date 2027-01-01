# Snore clips from solo naps: Design

**Status:** built, to be tested on the phone. Its limits and wording are updated by [2027-01-01-whole-nights-design.md](2027-01-01-whole-nights-design.md). Approved by the owner, 2026-12-31, with LiteRT. The boost in rule 1 and the two extra columns in section 6 were added while planning. Plan: [2026-12-31-snore-clips.md](../../plans/2026-12-31-snore-clips.md). Base spec: [SPEC.md](../../../SPEC.md). Look and feel: [DESIGN.md](../../../DESIGN.md). Times and numbers in the examples are made up.

## 1. Why
When two people share a room, the phone's own snore detection can't say whose snoring it heard. The owner wants to track each person's snoring and compare nights.

This is step one: naps are recorded and labelled with who was napping. It shows whether the phone catches snoring reliably, and collects clips known to be each person's. Labelling who was added by the owner on 2026-12-31, as the second person naps too.

**Goals:** one tap to start; a small, fixed amount of space; easy to hear what was caught, and what was not.

**Not included:** the app telling two people apart by itself, whole nights with two people, graphs or comparisons, sending clips off the phone, snoring in the CSV or Health Connect, any medical reading of the results.

**Constraint (owner, 2026-12-31):** the project stays free, with no paid services to build or run it. That is the reason for avoiding cloud services; being offline is not a requirement in itself.

**Must not happen:** the whole nap being saved; speech being saved on purpose; recording without a visible sign; a gap in listening shown as quiet sleep.

## 2. Approaches considered

| Approach | For | Against |
|---|---|---|
| **Listen live, save only snore clips (chosen by the owner)** | About 22 MB a nap at most | A missed snore is gone, so some other sounds are kept too |
| Record everything, check afterwards | Nothing is missed, and it can be checked again | About 115 MB an hour, and keeps every household sound |
| Save anything loud | Simplest | Fills up with traffic, doors and fans |

**Sound recogniser** (builder's call): Google's YAMNet model, run with LiteRT 1.4.2. It has a `Snoring` label.
- MediaPipe's ready-made audio library is also free, but was rejected on size: about 21 MB of 64-bit ARM code before compression, against about 4.5 MB. It also brings in a Google reporting library that asks for internet access, which this feature doesn't need.
- The model (4.1 MB) is bundled in the app. The runtime adds about 4.5 MB before compression. The release build includes 64-bit ARM only, so it grows from about 3 MB to roughly 11 MB.
- Accuracy doesn't separate them: MediaPipe runs the same model. On 1,070 ESC-50 recordings (2026-12-31, on a computer), both gave identical snoring scores in all 5,350 pieces compared.
- With this design's half-overlapping pieces and the 0.3 score, LiteRT caught 39 of 40 snoring recordings and wrongly flagged 18 of 1,030 others. Ten of those 18 were breathing (out of 40 breathing recordings), so heavy breathing is the likeliest false snore.
- **Quiet snores:** played at the level a phone across a room might record (-60 dBFS), only 30 of 40 were caught. Boosting quiet sound first caught all 40.
- **Fan or air conditioning:** with steady noise 10 dB below the snore, 25 to 33 of 40 were caught with the boost, at four different levels. A noisy room will undercount.
- Not checked yet: snoring heard across a real bedroom, or battery use on the phone.

## 3. What the owner sees

**Home**, on each person's tab (not Compare), between the graph legend and History. The last nap is that person's, or one with both:

```
Snoring                              [Record snoring]
Last nap Thu 31 Dec · 14 min                        ›
```

- The button starts straight away and opens the Snoring screen. The rest of the row opens the screen without starting. Before the first nap the second line is `Record a nap to hear if you snore.`
- While recording, the button is `Stop` and the second line is `Listening · 23 min`.

**First use:** a dialog before the system's microphone prompt: `Blob-log listens for snores while you nap. It keeps short clips on this phone and throws the rest away. Make sure anyone napping with you is happy with that.` If refused: `Blob-log can't listen without the microphone.` with a button to the app's system settings.

**Who's napping?** In Two people mode, starting asks first, in a dialog titled `Who's napping?`: each person's name, `Both of us`, and `Cancel`. Recording starts on the choice. In Just me it doesn't ask, and the nap is the owner's.

**Snoring screen**, while recording:

```
←  Snoring

Listening for snores                        [Stop]
23 min · 6 min snoring
Leave your phone near the bed, plugged in.
```

After that, the naps, newest first:

```
Thu 31 Dec · 14:10 · 1 h 05 min
Alex · Snoring 14 min                            ›
```

Tapping a nap opens it:

```
Alex                                  [Change]
Snoring 14 min
Microphone was blocked for 12 min        (only if so)

Snores (26)
▶ 14:22   loudest           [Not a snore]
▶ 14:23                     [Not a snore]

Other sounds (8)
▶ 14:40                     [That was a snore]

🗑 Delete nap
```

- **Who:** in Two people mode, `Change` opens the same `Who's napping?` choice, to correct it afterwards. In Just me the name and `Change` aren't shown.
- **A nap with both:** each snore clip also has chips for who it was: each person's name and `Both`. Tapping one picks it, tapping it again clears it. The heading adds `8 labelled`, and clips start with no label, never a guess. The minutes are for the whole nap and aren't split. A nap with one person has no such chips: every snore in it is theirs.
- Tapping a clip plays it; tapping again stops it. Only one plays at a time.
- A mark can be tapped again to undo it. It moves nothing and doesn't change the minutes: the marks say how far to trust the minutes. With any marks, the heading reads `Snores (26) · 2 marked wrong`.
- Deleting a nap asks first and removes its clips.
- **No snores:** `No snores heard.` **Clips removed to save space:** `Clips were deleted to save space.`, and the minutes stay.

**Notification** while recording: `Listening for snores`, with `Stop`. Android also shows its green microphone dot. If notifications are off, recording still works and is stopped in the app.

## 4. Rules
1. **Listening.** Sound is taken as 16 kHz mono and checked in pieces of about 1 second, each overlapping the last by half. Only the latest 15 seconds or so are held, in memory. Quiet sound is boosted by up to 30 dB for the check only. Saved clips and loudness use the sound as recorded, and playback is boosted so quiet clips can be heard.
2. **A snore** is a piece whose `Snoring` score is at least 0.3. That number is a starting guess, to be set from the first naps. It lives in one place in the code.
3. **Snoring minutes** run from the first snore to the last one in a stretch. Snores up to 10 seconds apart belong to the same stretch, so the pause between breaths counts. Minutes keep counting when no more clips can be saved.
4. **Snore clips** are 10 seconds long and start 2 seconds before the snore. At most one starts every 30 seconds, so they spread over the nap, and at most 60 are kept.
5. **Other sounds:** the 10 loudest that stand out from the room's background and are at least 10 seconds from any snore.
6. **Speech:** a clip isn't saved if any piece of it has a `Speech` score of 0.3 or more. This lowers the chance of keeping a conversation, but can't rule it out.
7. **Space.** A clip is about 0.3 MB, uncompressed so later comparison isn't affected. A nap is about 22 MB at most (60 snores and 10 others). All clips together stay under 200 MB: the oldest are deleted first. With under 500 MB free on the phone, no clips are saved, minutes still count, and the nap says `Not enough space to save clips.`
8. **Ending.** It stops on `Stop`, or by itself after 4 hours. A recording under 1 minute is thrown away.
9. **Interruptions.** If another app takes the microphone (a call, or the phone's own snore detection), the blocked time is measured and shown. If Android or a flat battery ends the recording, what was heard so far is kept and the nap says `Stopped early at 14:48`. It never restarts by itself.
10. **Whose.** A nap belongs to one person, or to both. Only a person chooses this; the app never does.

## 5. Privacy
- Clips are in the app's private storage. They are left out of cloud backup already, and will also be left out of direct phone-to-phone transfer. Weigh-ins still transfer as before.
- This feature doesn't use the internet, so the app still doesn't ask for that permission, and the Privacy screen's "nothing leaves your phone" stays true. If a later feature needs the internet, that text changes with it.
- The Privacy screen, README and SPEC gain: `If you record a nap, Blob-log uses the microphone and keeps short clips on this phone. Nothing is recorded unless you start it.`
- Anyone in the room should agree to it first. The first-use dialog says so.
- Uninstalling deletes the clips. There is no copy elsewhere.

## 6. Data and parts
Database version 5 (upgrading keeps everything):
- `nap(id, who, started_at, ended_at, snore_ms, blocked_ms, end_reason, clips_deleted, clips_skipped)`. The last two count clips removed to stay under 200 MB, and clips not saved because the phone was nearly full. `who` is a person's id, or 0 for both. Saved every minute, so a crash loses at most a minute of counting.
- `snore_clip(id, nap_id, at, file, kind, score, loudness, mark, who)`. `kind` is snore or other. `who` is empty until labelled, and only used in a nap with both.

New permissions: microphone, foreground service, foreground service (microphone), wake lock.

Parts, kept separate so the rules can be tested without a microphone:
- **Snore rules:** takes scores and loudness over time, and decides snoring minutes and which clips to keep. No Android code.
- **Recogniser:** one piece of sound in, scores out.
- **Recording service:** microphone, notification, staying awake, blocked time.
- **Clip store:** files, limits, deletion.
- **Snoring screen**, and the Home row.

## 7. Done when
- Tests cover every number in section 4, both ends of each limit, the database upgrade from version 4, and a nap cut off partway.
- On the phone, a nap of at least an hour with the screen locked records to the end, with the battery drop noted.
- At least 9 in 10 snore clips are snores, and no more than 1 of the other sounds is. If not, the 0.3 is adjusted and the nap repeated.
- Snoring minutes look right against a separate recording of one nap, made on another device.

## 8. Later
1. Test whether the two can be told apart: train on some recordings, check on others. Go on only if at least 85% of clear single-person snores are right. This needs a way to get clips off the phone.
2. Nights with both people, then comparing nights.

Each gets its own design.
