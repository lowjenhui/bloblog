# Blob-log — Spec (milestone 1)

Source of truth for behaviour. PRD.md holds goals, stories and decisions.

## What it is

A sideloaded Android app (Kotlin) on the owner's phone. It catches weigh-ins from the Yolanda "feelfit" bathroom scale in the background, decides whether each one is the owner's or their partner's, stores every reading in its own database, and writes the owner's weight to Health Connect. It can also record a nap or a night, count the minutes of snoring and keep short snore clips on the phone. Nothing goes to the cloud. Fitbit is out of scope.

## Build status (v0.3.1)

Whole-night recording, a Quick Settings button and a bedtime reminder (2027-01-01, design `docs/superpowers/specs/2027-01-01-whole-nights-design.md`) are built and pass their tests. Nothing in them has been tried on a phone (docs/PHONE-TESTS.md, section G). They extend snore recording (2026-12-31, design `docs/superpowers/specs/2026-12-31-snore-clips-design.md`), which has never run on a phone either (section F).

Built since, not yet tried on a phone (docs/PHONE-TESTS.md): a goal weight per person, and tags and a note on each weigh-in. Done since v0.3.1: restoring weigh-ins from a downloaded CSV file (the download gained four columns for it), scale pairing and the Find your scale screen, a 15-minute check that keeps listening, and the Scale section in Settings with the last weigh-in caught. Still to do on the phone: that listening comes back after Bluetooth is toggled. Done in v0.3.1: blob moments (empty-range and Day stickers, a peek on the delete dialog, a cheer on a first weigh-in), a CSV download of all weigh-ins in Settings → Data, and year dividers in the History month chips. Done in v0.3: the redesigned Home (person view with trend graph and History, Compare, Settings with People and Appearance, row sheet, delete confirmation, snackbars, live updates), three themes, Just me / Two people modes, and rules 2–7 with the new rule 3. The owner is set up first; the second person is added in Settings, and their readings stay in Blob-log only. Not done: delivering the second person's data anywhere else (PRD D-11). Still to do: the on-phone checks in the design spec §10 (scrolling with the pinned headline, press-and-slide, swipe-to-delete, a live snackbar, adding Sam Lee with backfill, that Health Connect never receives the second person's data).

## Scale protocol (observed 2026-11-22)

The scale is broadcast-only: it has no name, advertises no services, and is never connected to. Every reading comes from BLE advertisement manufacturer data with company ID `0xFFFF`. The raw capture is in `docs/scale-capture-2026-11-22.txt`.

| Bytes (0-based) | Meaning | Confidence |
|---|---|---|
| 0–1 | `AA BB` header | matches openScale |
| 2–7 | scale ID (`ed 67 39 86 b4 d7` for this scale) | constant across the capture |
| 8–10 | 24-bit little-endian counter, most likely a seconds clock | went from `68 42 e1` to `52 53 e5` between captures about 3 days apart (+265k) |
| 15 | status: `0x02`/`0x03` = measuring, `0x23` = final (bit `0x20` set = locked) | observed |
| 17–18 | weight, little-endian uint16, 0.01 kg (`6d 1a` = 67.65 kg) | matches the scale display |
| 11–14, 16 | constant (`00 ff ff ff`, `10`) | both captures |
| 19–21 | constant `52 59 04`, even with nobody on the scale | both captures, so not a body reading |
| 22–23 | counter that ticks until the weight locks, then freezes | both captures |

No impedance is broadcast, so this scale gives weight only (see Known gaps 1).

## Rules

1. **Capture.** A background BLE scan filtered on manufacturer ID `0xFFFF` and data prefix `AA BB` wakes the app. It keeps running after reboot and with the app closed. If the scan can't start at boot or after an update (Bluetooth off, or the start fails), a system job retries, first after 30 s and then backing off; without the Bluetooth permission it doesn't retry. A system job (every 15 minutes or so, kept across restarts) starts the scan again, so it comes back after Bluetooth is turned off and on. Doze can delay it.
   - **Paired scale:** once a scale is paired, only its packets count, both in the scan filter (`AA BB` plus its ID) and again when a packet arrives. Unpaired, any `AA BB` scale in range is accepted.
   - **Automatic pairing, once:** the first time listening starts, if every saved weigh-in has the same scale ID, that scale is paired. It isn't tried again.
2. **One weigh-in = one reading.** Only locked packets (status bit `0x20`) with weight > 0 count. A locked packet whose weight is within 0.1 kg of the last saved reading, and arrives within 120 s of it (before or after, so a small clock correction changes nothing), is the same weigh-in and is ignored. The last saved reading is remembered even if it is then deleted, so its late packets don't bring it back.
3. **Who's who.** A person's *reference weight* is their 7-day average at the moment of the reading. If they have no weigh-ins in the last 7 days, it's their latest assigned reading; if they have none, their starting weight. For reading `r`, let `d1` be its distance to the nearest active person's reference weight and `d2` its distance to the other's.
   - Auto-assign to the nearest person when `d1 ≤ 2 kg` **and** `d2 − d1 ≥ 2 kg`.
   - Otherwise the reading is **unassigned**, and the app posts the notification below.
   - Active people: in Just me only the owner (`d2` is infinite, so only "within 2 kg of the owner's reference weight" applies); in Two people both.
   - Known limit: someone holding a bag that brings them within 2 kg of the other person's average is still auto-assigned to that person. Fix it in the row sheet.
   - After a person is added, unassigned readings are gone through oldest to newest and rule 3 applied with updated reference weights. Only assignments to the new person are kept, nothing is written to Health Connect, and the rest stay unassigned.
4. **Health Connect.** Only readings assigned to the person marked "This is me" are written, as a `WeightRecord` (time = capture time, `clientRecordId` = `reading-<random UUID>`, kept with the reading so it can't repeat after a reinstall; weigh-ins saved before database version 3 keep `reading-<row id>`). Reassigning a reading away from the owner deletes its record. Reassigning one to the owner writes it. Unassigned and partner readings are never written. A restored weigh-in that came with its ID counts as not sent; if it's the owner's it is sent again under the same ID, which replaces the old record instead of adding one. A restored weigh-in marked as sent but without an ID is never sent again, and its record can't be found: deleting or moving it leaves the Health Connect copy, and it gets a new ID.
5. **Storage.** Every reading is kept in the app database, including the raw advertisement hex, so it can be re-decoded later.
6. **Deleting.** "Delete weigh-in" (after confirmation) removes the reading from the database, and from Health Connect if it was written there.
7. **Units.** Everything is stored and shown in kg, with 2 decimal places.

## Recording rules

A nap and a night are the same kind of recording. Times and limits are constants in `SnoreRules.kt`. Names in the code and database say `nap`.

1. **Listening.** Sound is 16 kHz mono, checked in pieces of about 1 second, each overlapping the last by half, by Google's YAMNet model (in the app, run by LiteRT on the phone). Only the latest 15 seconds are held, in memory. Quiet sound is boosted by up to 30 dB for the check only; saved clips and loudness use the sound as recorded.
2. **A snore** is a piece with a `Snoring` score of at least 0.3 (a starting guess, not yet checked against real sleep).
3. **Snoring minutes** run from the first snore to the last in a stretch. Snores up to 10 seconds apart are in the same stretch. They keep counting when clips can't be saved.
4. **Snore clips** are 10 seconds long and start 2 seconds before the snore. At first they start at least 30 seconds apart, and a recording keeps at most 120. A clip is shorter if the recording stops or the microphone is blocked first.
   - **Spread:** when a 121st would be kept, the gap doubles (1 minute, 2, 4 and so on) until at least one clip has to go. The earliest clip stays. Each clip closer than the new gap to the one kept before it is deleted, even if it was marked or labelled. The new clip can be the one that goes. The new gap applies from then on, so a nap keeps clips close together and a night has them from start to end.
5. **Other sounds:** up to 10 per recording, the loudest that are at least 10 dB above the middle loudness of the last minute and at least 10 seconds from a snore.
6. **Speech:** a clip isn't saved if a piece in it has a `Speech` score of 0.3 or more. This can't rule out keeping some talk.
7. **Space.** A clip is about 0.3 MB (16-bit WAV), so a recording is about 42 MB at most. All clips together stay under 200 MB (about 5 full nights); the oldest are deleted first, and the minutes stay. With under 500 MB free on the phone, no clips are saved.
8. **Ending.** It stops on `Stop`, or by itself after 12 hours of sound. A recording under 1 minute is thrown away. Its length comes from the sound heard, not the phone's clock.
9. **Interruptions.** While Android silences the microphone (a call, for example), or the sound is all zeros, the time counts as blocked, not as quiet. The recording is saved every minute. If Android or a flat battery ends it, what was last saved is kept, and the recording says `Stopped early at 14:48`. It never restarts by itself.
10. **Whose.** A recording is one person's, or both people's. Only a person chooses this. In Just me every new recording is the owner's. Snoring minutes aren't split between two people.

## Data

Database version 5. Upgrading from an earlier version keeps everything that's there.
- `person(id, name, startWeightKg, isMe, goal_centi nullable)`: one or two rows. Exactly one has `isMe = true`. A person's order (and so their colour) comes from the order they were added; the first is the owner.
- `reading(id, takenAt, weightKg, rawHex, personId nullable, writtenToHealthConnect, hcId nullable, note nullable)`. The app reads `writtenToHealthConnect` as `Reading.written`. `hcId` is the Health Connect `clientRecordId`; null on rows from before version 3, meaning `reading-<id>`; empty on a restored row that was sent under an unknown ID.
- `tag(id, name, name_key, hidden)`: `name_key` is the name in lower case, so names are unique ignoring case (not only ASCII). Seven to start with, in this order: `Ate out`, `Late dinner`, `Alcohol`, `Travel`, `Ill`, `Exercise`, `Poor sleep`. A tag removed from the list is `hidden`. The list is shared by both people.
- `reading_tag(reading_id, tag_id)`: one row per tag on a weigh-in.
- Tags, notes and goals never go to Health Connect.
- `lastCapture(takenAt, weightKg)`: one row, the last weigh-in saved (rule 2). Deleting a reading leaves it, and a restore doesn't touch it.
- `SharedPreferences` `"settings"`: `"theme"` (Colourful, Calm or Dark; default Colourful), `"match_phone"` (default off), `"light_theme"` (Colourful or Calm, used while Match phone is on; default Colourful), `"people_mode"` (Just me or Two people), `"scale_id"` (the paired scale, 12 hex digits), `"scale_autopair_done"`, `"find_scale_shown"`, `"bedtime"` (the reminder time, absent when off), `"bedtime_due"` (when the pending reminder is meant for), `"bedtime_shown"` (the date of the last reminder dealt with) and `"snore_tile_added"`.
- `nap(id, who, started_at, ended_at, snore_ms, blocked_ms, end_reason nullable, clips_deleted, clips_skipped)`: `who` is a person's id, or 0 for both. `end_reason` is empty while recording, then `STOPPED`, `LIMIT` or `INTERRUPTED`. `clips_deleted` counts clips removed to stay under 200 MB, and `clips_skipped` clips not saved because the phone was nearly full.
- `snore_clip(id, nap_id, at, file, kind, score, loudness, mark, who nullable)`: `kind` is `SNORE` or `OTHER`, `mark` is 1 if marked as the wrong kind, `who` is empty until labelled.
- Clips are WAV files in the app's private storage, under `files/snores/<nap id>/`. Recordings and clips aren't in the CSV or Health Connect.
- Month chips, counts, 7-day averages and Compare values are computed from `reading` and `person`.
- Privacy: weigh-ins are left out of Google cloud backup. Moving to a new phone by direct transfer may bring them along.
- Snore clips are left out of both cloud backup and direct transfer. The records of recordings are in the database, so a direct transfer may bring those, without their sound. Uninstalling deletes the clips; there is no other copy.

## Screens and messages (exact text)

Look and feel: DESIGN.md. Design spec: `docs/superpowers/specs/2026-11-26-readings-screen-design.md`. "Alex" and "Sam Lee" stand for the people's names, and the weights are examples.

### Home: person view (first screen)

Top to bottom, scrolling as one page:

1. **Top notice strip** (only when needed), edge to edge, above everything. One at a time, in this priority:
   1. Bluetooth permission missing: `Blob-log listens for your scale in the background.` with the button `Allow Bluetooth`
   2. Bluetooth off: `Bluetooth is off. Turn it on, then reopen Blob-log.`
   3. Listening failed: `Couldn't start listening. Reopen Blob-log to try again.`
   4. Unassigned weigh-ins, on every tab: one: `Whose is 81.20 kg on Mon 23 Nov? ›`; several: `2 weigh-ins need a name ›`. Tapping opens the row sheet for the newest unassigned weigh-in.
   5. Health Connect not connected, on the owner's tab only: `Health Connect isn't connected. Readings are saved here but not sent.` with the button `Connect`

   If Health Connect isn't available on the phone at all, nothing shows here. The owner's row in Settings → People says `Health Connect isn't available on this phone` in place of `Sent to Health Connect`.
2. **Person chips:** `Alex` · `Sam Lee` · `Compare`, then ⚙ (opens Settings). The selected chip uses the gradient. Chips follow the order people were added; the owner is first.
3. **Headline**, pinned to the top while scrolling, with a shadow only while pinned:
   - Weight: the person's latest weigh-in, e.g. `65.70 kg`
   - Label line 1: the person's name, on one line (a long one ends with `…`)
   - Label line 2: `today · 7-day avg 65.58` if the latest weigh-in is from today, otherwise `Wed 25 Nov · 7-day avg 65.58`
   - No weigh-ins yet: weight `–`, line 2 `No weigh-ins yet`
   - While pressing and sliding the graph, it shows the point under the finger: weight in `owner-text`, line 2 `Thu 19 Nov · 07:38`. On release it reverts.
4. **Range pills:** `Day` `Week` `Month` `3M` `Year`. Default `Month`. The choice is remembered per app session (not saved).
5. **Graph** (Graph rules below), then the legend: `● weigh-ins  ━ 7-day average · press and slide: the number above follows your finger`. On Day: `● weigh-ins · press and slide: the number above follows your finger`.
   - For a person with a goal, one line under the legend (12, muted), on every range: `Goal 63.00 kg · average 2.58 kg above`, `… · average 0.40 kg below`, or `… · average at goal` within 0.05 kg. With no weigh-ins, only `Goal 63.00 kg`. The average is the headline's 7-day average, and it doesn't change while sliding.
6. **Snoring row** (see Snoring below).
7. **History:** the title `History`, with the count on the right, e.g. `19 weigh-ins in Nov` (`1 weigh-in in Nov` for one).
8. **Month chips:** months that have weigh-ins for this person, or unassigned ones. Newest on the right and scrolled into view on open. Chips show the month only (`Aug`). Before each year's group of chips is a year label (`2026`), and a hairline divider separates one year from the next. Default: the newest month, and History moves on when a newer one starts unless an older month was picked.
9. **Rows** for the selected month, newest first:
   - Assigned row: `Wed 25 Nov · 07:15`, with `65.70 kg` on the right. The owner's rows not yet in Health Connect add `· not sent yet` in `warn-text`.
   - An assigned row with tags or a note has a second line (12, muted), one line with `…` if too long: the tags in list order, then the note, joined with ` · `, e.g. `Ate out · Late dinner · birthday at Mum's`.
   - Unassigned row (shown on every tab, in its month): a full-bleed `notice` background with square corners, the question sticker, `Mon 23 Nov · 09:12`, and `81.20 kg · Whose?`.
   - No line under the last row.
   - Only the 5 newest rows show at first. If the month has more, a plain text row below them reads `Show N more ▾` in `text-muted` (N = hidden rows, including `Whose?` rows, so it can be one more than the header count suggests; read aloud as `Show N more`); tapping it shows the rest of the month. Switching month or person, or reopening the app, goes back to 5. Unassigned rows keep their date order, so one can be behind the pill (the notice strip still points to it).
   - Tap a row → row sheet. Swipe a row left → delete confirmation.
   - A person with no weigh-ins at all: peek sticker plus `No weigh-ins yet. Step on the scale.`

### Compare view

- The top strip and chips as on Home, with `Compare` selected. The same notice rules apply, except "Health Connect not connected" doesn't show here.
- Caption: `Change since 27 Oct · 7-day averages` (the date is the start of the range).
- Range pills: `Week` `Month` `3M` `Year`. There's no Day. If Day was selected on a person tab, Compare opens on `Week`.
- Graph: one line per person, with one point per day. A day's value is the person's 7-day average at the end of that day. If they have no weigh-ins in those 7 days, that day is a gap and the line breaks. The baseline is the same 7-day average at the start of the range, using weigh-ins from before the window; if there's none, the first day in the range that has a value. Each point is plotted as its value minus the baseline. A dashed zero line. Each line is labelled with the name only, at its right end, in the person's colour with a white halo. The labels hide while sliding.
- Summary under the graph, one line per person:
  - resting: `Today`, then `Alex is at 65.58 kg, down 0.45 kg.` (`up` / `down`; `no change` when |change| < 0.05)
  - sliding: the date (`Thu 19 Nov`), then `Alex was at 65.65 kg, down 0.38 kg.`
  - a person with no weigh-ins in the range: `Sam Lee has no weigh-ins in this range.` (no line drawn)
  - a person with weigh-ins in the range but none in the 7 days ending on that day: `Sam Lee has no weigh-ins that week.`
- No headline, no History.

### Settings (from ⚙)

The title is `Settings`. Four sections, **People**, **Appearance**, **Scale** then **Data**.

**People**
- `Who weighs in?` with a segmented control `Just me` | `Two people` at the top (see Modes).
- The wave sticker beside: `Who steps on the scale. Weigh-ins are matched to the closest person.`
- One row per person:
  - two-letter avatar in their colour (first letters of the first two words, or the first two letters of a one-word name, upper case)
  - the name, with ` (Me)` in muted text for the owner
  - `Sent to Health Connect` for the owner, `Saved in Blob-log only` for others
  - `Started at 66.30 kg`, or `Started at 66.30 kg · Goal 63.00 kg` with a goal
  - `›`
- Button: `+ Add person`, hidden once there are two people.
- Note under the people list: in Just me, `Weigh-ins far from your weight are held back and ask “Whose?”, so guests and bags never reach Health Connect.`; in Two people, `Weigh-ins are matched to the closest person. Only the person marked (Me) is sent to Health Connect.`
- Tap a person → an edit dialog with fields `Name`, `Starting weight (kg)` and `Goal (kg, optional)`, and the buttons `Cancel` / `Save`. A filled field has its name above it (12, muted); an empty one shows it inside. Validation: `Enter a name.` and `Enter a weight between 20 and 250 kg.` (for the goal too; an empty goal means none). The owner (Me) can't be changed.
- Add person → the same dialog, titled `Add person`. After saving, unassigned weigh-ins are matched to the new person (rule 3), then the message `Matched 6 earlier weigh-ins to Sam Lee` shows (none if 0).

**Appearance**
- Four radio rows, one selected. First `Match phone`: `Light by day, Dark when the phone is in dark mode`, with one half-white, half-dark dot. While it is chosen, a line under it reads `Light theme:` with two chips, `Colourful` and `Calm` (the chosen one filled `owner-tint`). The app then shows Dark when the phone is in dark mode, else that light theme, and switches when the phone does.
- Then three rows, each with three colour dots for that theme (choosing one turns Match phone off):
  - `Colourful`: `Blob colours and a soft gradient`
  - `Calm`: `Neutral greys with soft blob colours`
  - `Dark`: `Easy on the eyes at night`
- Choosing a row applies the theme straight away and saves it.
- Note: `Each person's colour is also their line on the Compare tab. Only the person marked (Me) is sent to Health Connect.`

**Scale**
- One line: `<status> · <last>`.
  - Status: `Listening`, `Not listening: Bluetooth is off`, `Not listening: Bluetooth isn't allowed`, or `Not listening: reopen Blob-log to try again`.
  - Last: `last weigh-in caught today at 07:42`, `last weigh-in caught Wed 25 Nov at 07:15`, or `no weigh-ins caught yet`. A caught weigh-in counts even if it was deleted later.
- One row: `Use a different scale ›` when a scale is paired, `Find your scale ›` when not. It opens Find your scale.
- The section is brought up to date each time Settings comes to the front.

**Data**
- Two rows, with a divider between them.
- First row: the notebook sticker, `Download weigh-ins (CSV)`, and the caption `Everyone's weigh-ins, one row each.`
- Tapping it opens the system Save-to picker with the file name `blob-log-<yyyy-MM-dd>.csv` (today's date, e.g. `blob-log-2026-11-26.csv`).
- The file has the header `date,time,weight_kg,person,in_health_connect,taken_at,scale_id,raw_hex,health_connect_id,tags,note`, then one row per weigh-in, oldest first, for everyone including hidden and unassigned ones. `date` is `yyyy-MM-dd` and `time` is `HH:mm`, both local. `weight_kg` has 2 decimals. `person` is the name, empty if unassigned. `in_health_connect` is `yes` or `no`. `taken_at` is the capture time in milliseconds, `scale_id` the scale, `raw_hex` the raw advertisement, and `health_connect_id` the record's ID (empty if unknown). `tags` are the weigh-in's tags separated by `;`, and `note` its note. The goal isn't in the file, as no settings are. Values with a comma, quote or newline are quoted.
- After saving: the notebook sticker plus `Saved blob-log-2026-11-26.csv`. If it fails: `Couldn't save the file. Try again.`
- Second row: `Restore weigh-ins (CSV)`, and the caption `Adds weigh-ins from a downloaded file.` Its text lines up with the first row's; it has no sticker.

**Restore**
- Tapping the row opens the system file picker (any file type). The file is at most 20 MB, UTF-8. Older five-column files can be restored too.
- Then a dialog with the notebook sticker above the title `Restore 188 weigh-ins?` (`Restore 1 weigh-in?`). The body has one line each, leaving out what doesn't apply: `Alex 150 · Sam Lee 38 · no name 3`; `Sam Lee will be added as the second person.`; `24 more are already here and will be skipped.` (`1 more is already here and will be skipped.`). Buttons `Cancel` / `Restore`.
- Then the message `Restored 188 weigh-ins` (`Restored 1 weigh-in`).
- Nothing new: no dialog, only `Nothing to restore. Those weigh-ins are already here.`
- Not a readable Blob-log file: `That isn't a Blob-log CSV. Nothing was restored.` One bad row rejects the whole file.
- Saving fails: `Couldn't restore the file. Nothing was changed.`

**Restore rules**
- It only adds, all or nothing. It never changes, reassigns or deletes a weigh-in, and posts no notifications.
- **Columns** are found by header name; `date`, `time`, `weight_kg`, `person` and `in_health_connect` are required. Dates are `yyyy-MM-dd`, times `HH:mm`, weights above 0 and at most 655.35 with up to 2 decimals. Without `taken_at`, the local date and time are used. Other formats are rejected, not guessed.
- **Already here** = a weigh-in with the same weight in the same minute. It is left alone, even if its tags or note differ.
- **Tags and notes:** files without the `tags` and `note` columns still restore. Tags missing from the list are added, matching names without case; a tag that was removed from the list here stays removed. A tag over 20 characters or a note over 200 rejects the file.
- **People**, comparing names without case:
  1. A name that matches a person is that person.
  2. If the owner's name isn't in the file, the name with weigh-ins marked `yes` for Health Connect is the owner (the one with the most, if several).
  3. If there is no second person, the remaining name with the most weigh-ins (and at least one new one) is added as one, with their earliest weight in the file as starting weight, and the app switches to Two people.
  4. Anyone else, or an empty name, is unassigned (`Whose?`).
- **Health Connect:** see rule 4. A weigh-in with no ID that is marked `no` gets a new one, and is sent if it's the owner's.

### Row sheet (tap a row, or tap the notice strip)

- A drag handle at the top. Header: the sticker (question for unassigned), the weight, and `Mon 23 Nov · 09:12 · not assigned`, or the person's name if assigned.
- The sheet opens fully and scrolls if it's taller than the screen.
- Assigned weigh-ins only, under the header: `What happened the day before?`, then the tags as wrapping chips, then `+ Add tag`, then `✎ Add a note` (once there is a note, `✎` and the note).
  - Tapping a tag switches it on or off and saves straight away. Home behind the sheet refreshes.
  - `+ Add tag`: a dialog with one field, `Tag`, and `Cancel` / `Add`. At most 20 characters, no `;`. Empty: `Enter a tag.` The tag is switched on for this weigh-in; a name that already exists, in any case, switches that one on (and puts it back on the list).
  - Press and hold a tag: `Remove "Travel" from the list?` with `Weigh-ins that have it keep it.` and `Cancel` / `Remove`. A removed tag still shows in the sheet of a weigh-in that has it.
  - Note: a dialog with one field and `Cancel` / `Save`, at most 200 characters. Saving it empty removes the note.
  - Moving a weigh-in keeps its tags and note. Deleting it deletes them.
- `Move to`, then one row per person other than the current owner of the reading (avatar and name).
- `🗑 Delete weigh-in` in plain `text`.
- Moving follows rule 4. If Health Connect can't remove the record, the message `Couldn't update Health Connect. Try again.` shows and nothing changes.
- In Just me, an unassigned weigh-in's sheet shows `This is me` (owner avatar), `🗑 Delete weigh-in`, then a link row `Someone else uses this scale? Add them`, which opens the Add person dialog. Saving it switches to Two people and runs the backfill. If a hidden second person already exists, the link switches to Two people and runs the backfill without the dialog.

### Delete confirmation

A dialog with the peek sticker above the title `Delete this weigh-in?`, with the body `81.20 kg on Mon 23 Nov at 09:12. If it was sent to Health Connect, it's removed there too. This can't be undone.` and the buttons `Cancel` / `Delete`. Deleting removes the Health Connect record first if it was written; if that fails, the same message shows and the row stays.

### Messages (snackbars)

- A new weigh-in saved while the app is open and assigned to a person: scale sticker plus `Saved 65.70 kg for Alex`, about 3 s. None for unassigned ones; the notice strip appears instead.
- A person's first ever weigh-in, saved while the app is open: the cheer sticker plus `Your first weigh-in!` for the owner, `Sam Lee's first weigh-in!` for others, instead of `Saved …`.
- `Matched N earlier weigh-ins to Sam Lee`
- `Couldn't update Health Connect. Try again.`
- `Saved blob-log-2026-11-26.csv` (notebook sticker) and `Couldn't save the file. Try again.`, from the CSV download.
- `Restored 188 weigh-ins` (notebook sticker), `Nothing to restore. Those weigh-ins are already here.`, `That isn't a Blob-log CSV. Nothing was restored.` and `Couldn't restore the file. Nothing was changed.`, from Restore.

### Setup (first launch)

A single non-cancelable dialog for the phone owner, with the wave sticker, following DESIGN.md. Title `Who uses the scale?`, fields `Name` and `Current weight (kg)`, button `Next`, validation `Enter a weight between 20 and 250 kg.` It creates the owner. Setup doesn't ask about modes.

### Modes: Just me / Two people

- Setting: `Who weighs in?` at the top of Settings → People, saved on the phone (`SharedPreferences` `"settings"`, key `"people_mode"`).
- Default: a new install is Just me. An existing install that already has two people starts as Two people.
- **Just me:** Home has no person chips and no Compare. ⚙ sits at the right end of the pinned headline. Headline label line 1 still shows the owner's name. Assignment (rule 3) considers only the owner; a hidden second person never claims weigh-ins.
- **Two people:** everything above applies as written.
- **Switching:** Just me → Two people with no second person opens the Add person dialog; `Cancel` leaves the mode on Just me. With a hidden second person, they reappear with all their data and the backfill runs for them. Two people → Just me with a second person first asks, in a dialog with the question sticker above the title `Switch to Just me?`: `<name>'s weigh-ins will be held back, and you'll be asked "Whose?" for each one. Their weigh-ins so far are kept.` with `Cancel` / `Switch` (`Cancel` or back changes nothing). Switching keeps the second person and their data but hides them: no tab, no Compare, not considered by assignment. New weigh-ins near their weight are held as "Whose?". If Compare or their tab was open, Home switches to the owner's tab.

- **Capture log:** each saved weigh-in logs one line (`adb logcat -s Bloblog`) with its weight, the mode, each considered person's reference weight and the result, e.g. `saved 81.00 kg · mode DUO · refs Alex 65.70, Sam Lee 81.50 → Sam Lee`.

### Graph rules

- **Ranges** are rolling windows ending now: Day = today since midnight; Week = 7 days; Month = 30 days; 3M = 90 days; Year = 365 days.
- **Dots:** every assigned weigh-in of the person in the range.
- **7-day average line** (all ranges except Day): at each weigh-in time `t`, the mean of that person's weigh-ins in `(t − 7 days, t]`. The averages use weigh-ins from the 7 days before the range start, but only points inside the range are drawn. The line breaks where two consecutive weigh-ins are more than 7 days apart. On Year, dots are drawn smaller (r 2).
- **Y axis:** `lo` = the half-kilo at or below (min − 0.3); `step` = the smallest half-kilo ≥ ((max + 0.3) − lo) / 2, at least 0.5, where min and max cover the dots and the drawn average line; gridlines at lo, lo + step and lo + 2·step, labelled with one decimal, with ` kg` on the top label only. Compare uses the same rule on the changes (all values and 0), with `+`/`−` signs.
- **X axis:** Day, Week, Month and 3M get three labels (start, middle, end). Day: `00:00`, `12:00`, `now`, with `12:00` at local noon's true position and left out before noon or while it would crowd `now` (past 80% of the width). Week, Month, 3M: dates like `27 Oct`. Year gets five month labels, one per quarter plus the end.
- **Press and slide:** the readout snaps to the nearest weigh-in by time (person view) or the nearest day (Compare), with a dashed vertical guide and a ring on the line. The page doesn't scroll while sliding.
- **Goal line** (person view only, not Compare): a dashed `text-muted` line labelled `goal` at its right end. It shows only if the range has weigh-ins and fitting it makes the axis at most twice as tall as without it. A goal already inside the axis leaves the axis as it is.
- **Empty range:** no line, the axis, and the search sticker above the text `No weigh-ins in this range`, centred. On Day, the run sticker above `No weigh-ins yet today` instead.
- **Accessibility:** content description, e.g. `Weight trend, month. 19 weigh-ins from 65.0 to 66.8 kg. 7-day average now 65.58 kg.` For a person with a goal it ends with `Goal 63.00 kg.` Tappable elements are at least 48 dp.

### Snoring

**Home row**, on each person's tab (not Compare), between the graph's legend (and goal line) and History:
- `Snoring` with the button `Record snoring`. Large text puts the button under the title.
- Under them, with `›`: `Last recorded Thu 31 Dec · 14 min` (that person's newest recording, or one with both; the minutes are snoring minutes). With none: `Record a nap or a night to hear if you snore.`
- While recording, on every person's tab: the button is `Stop` and the line `Listening · 23 min` (time since the start).
- `Record snoring` opens the Snoring screen and starts. The rest of the row opens it without starting. The row follows the recording while Home is open, and Home closes interrupted recordings each time it comes to the front.

**Starting**
- Without the microphone permission: a dialog, `Blob-log listens for snores while you sleep. It keeps short clips on this phone and throws the rest away. Make sure anyone sleeping near you is happy with that.`, with `Cancel` / `Continue`, then Android's prompt. If refused: `Blob-log can't listen without the microphone.` with `Cancel` / `Open settings` (the app's system settings).
- In Two people: a dialog `Who's sleeping?` with each name, `Both of us` and `Cancel`. Recording starts on the choice. Just me doesn't ask.
- `Record snoring` from Home, the Quick Settings button or the reminder starts the same way, once the Snoring screen is up, also if the screen was already open (an open dialog is closed first). It does nothing while recording. Reopening the screen from Recents doesn't start. The microphone only starts from the Snoring screen.

**Snoring screen**, titled `Snoring`, with `←`
- Not recording: the button `Record snoring`.
- Recording: `Listening for snores` with `Stop`, then `23 min · 6 min snoring`, then `Leave your phone near the bed, plugged in.`
- Then two rows: `Bedtime reminder` with `Off` or the time (`22:30`), and, on Android 13 and later until the button is added, `Add a Quick Settings button ›` (see below).
- Then the recordings, newest first: `Thu 31 Dec · 14:10 · 1 h 05 min`, then `Alex · Snoring 14 min` (no name in Just me), and, if it applies, `Stopped early at 14:48` or `Stopped after 12 hours.` With none: `Record a nap or a night to hear if you snore.`
- Snoring time is in whole minutes, rounded down: `0 min`, `under 1 min`, `14 min`, and from an hour up `1 h 35 min`. This holds everywhere snoring or blocked time is shown.

**One recording** (tap it)
- `←` and the date and start time. In Two people, the name (or `Both of us`) with `Change`, which opens `Who's sleeping?`.
- `Snoring 14 min`, then whichever apply: `Stopped early at 14:48`, `Stopped after 12 hours.`, `Microphone was blocked for 12 min`, `Clips were deleted to save space.`, `Not enough space to save clips.`, `No snores heard.`
- `Snores (26)` and `Other sounds (8)`, each shown only if it has clips. Each clip is `▶ 14:22` (`■` while playing; the loudest snore adds `loudest`) with `Not a snore` or `That was a snore`. A mark can be tapped again to undo it. It moves nothing and changes no minutes. Headings add `· 2 marked wrong`.
- In a recording with both (Two people only), each snore clip also has chips: each name and `Both`. Tapping the chosen one clears it. The heading adds `· 8 labelled`.
- One clip plays at a time; quiet ones are boosted. A missing file says `This clip isn't on this phone.`
- `🗑 Delete recording` (not while recording) asks `Delete this recording?`, `Its clips are deleted too. This can't be undone.`, `Cancel` / `Delete`.

**Messages**, on the Snoring screen or Home: `Too short to keep.` (a recording under 1 minute) and `Couldn't use the microphone. Try again.`

**Notification** while recording: `Listening for snores`, with `Stop`, in a quiet channel called `Snoring`. Tapping it opens the Snoring screen. If notifications are off, recording still works and is stopped in the app. Android also shows its microphone dot.

**Quick Settings button**, named `Record snoring`
- Tapping it opens the Snoring screen and starts (see Starting). On a locked phone it asks to unlock first.
- While recording it is lit, with `Listening` under the name. Tapping it stops, without unlocking.
- Adding it: on Android 13 and later, `Add a Quick Settings button ›` opens Android's own prompt, and the row goes once the button is added (it comes back if the button is removed). On Android 12 it's added from the Quick Settings edit screen.

**Bedtime reminder**
- Off to begin with. Tapping the row opens a time picker at 22:30. When it's on, a dialog titled `Bedtime reminder` comes first, with `Change time` (the picker starts at the set time), `Turn off` and `Cancel`.
- Setting a time when Android 13 or later hasn't allowed notifications asks for them. If they're refused, or notifications or the `Bedtime reminder` channel are off, the time isn't saved: `Turn on notifications to get a reminder.` If notifications are turned off afterwards, the row still shows the time.
- The notification: `Record tonight?`, `Tap to listen for snores.`, in a channel called `Bedtime reminder`. Tapping it does what the Quick Settings button does. It goes away by itself after 3 hours, when a recording starts, or when the reminder is turned off.
- It comes at about the set time by the phone's current time zone (an ordinary alarm, which may be some minutes late), at most once for each local date. Choosing a different time allows another one the same day.
- One up to an hour late is still shown. Later than that, it's skipped. It isn't shown while recording.
- It is set again after each reminder, on restart, on app update, on a change of clock or time zone, and when Home opens.

### Other screens

**Find your scale** (its own screen)
- Opens by itself once, when the owner is set up, the app is listening and no scale is paired (after the notification question, if that is showing). Back leaves it. Settings → Scale opens it again.
- The scale sticker, the title `Find your scale`, and the body `Step on your scale now. Keep your phone nearby.`
- While scanning: `Looking for your scale…`
- When a locked packet is heard: `Found it — 67.65 kg`, with the button `Use this scale`. A newer locked packet replaces it, so stepping on your own scale replaces a neighbour's.
- `Use this scale` pairs that scale, saves that weigh-in if it isn't already saved (rule 2), and closes the screen.
- After 60 s with nothing found, or straight away if Bluetooth is off or not allowed: the bluetooth sticker, `No scale found. Make sure Bluetooth is on and step on the scale again.`, with the button `Try again`
- It scans only while it is on screen.

**Permissions**, asked in this order, each with a one-line reason shown before the system prompt:
- Bluetooth: `Blob-log listens for your scale in the background.`
- Notifications: `So you can say whose weigh-in it was when it's unclear.`
- Health Connect (weight, write): `Your weight is saved to Health Connect.`
- v0.3 shows no reason text before the Notifications and Health Connect prompts. The Health Connect notice on Home serves as its reason.
- If Health Connect isn't available: `Health Connect isn't available on this phone.`, with no button.
- Privacy screen (opened from Health Connect's permission page): `Blob-log saves your weight from your scale to Health Connect. It doesn't read any Health Connect data, and nothing leaves your phone. If you record your sleep, Blob-log uses the microphone and keeps short clips on this phone. Nothing is recorded unless you start it.`
- Snoring: microphone (`RECORD_AUDIO`, asked at the first recording). `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_MICROPHONE` and `WAKE_LOCK` need no prompt. The bedtime reminder uses the notification permission and an inexact alarm, not an exact-alarm permission. The app has no internet permission.
- If a write fails, or the permission arrives later, unsent readings of the owner are retried each time the app opens.

**Notification** (unassigned reading only)
- Title: `Whose weigh-in?`
- Body: `67.65 kg at 07:42 — tap to choose.`
- Tapping it opens the row sheet.

## Known gaps

1. **Body fat:** resolved (2026-11-25): not available. In a barefoot weigh-in, held for about 9 s after locking, no byte except the clock changed, and bytes 19–21 are the same with nobody on the scale. This is a weight-only scale.
2. **Background scanning reliability:** worked on the owner's phone on 2026-11-24 (app closed, screen locked, one weigh-in captured). Not yet tested after days of idle Doze, a reboot, or Bluetooth being toggled.
3. **Unknown bytes** 9–14, 16 and 19–23. Byte 16 might be the unit (`0x10` = kg?). It hasn't been tested with the scale set to lb.
4. **Close weights:** resolved for this household. The two people are more than 10 kg apart, so the 2 kg rule separates them easily. In Just me, weigh-ins far from the owner's weight are held as "Whose?".
5. **Partner's data** stays on the owner's phone, now viewable in Blob-log as a second person. Getting it to the partner's Apple Health is deferred (PRD D-11).
6. **Two scales or a neighbour's scale:** one scale can be paired. Until then any `AA BB` scale in range is accepted, and a neighbour's weigh-in close to someone's weight would be saved as theirs.
7. **Bluetooth toggled off and on:** the background scan may stop until the next 15-minute check (later under Doze), so a weigh-in in that gap is missed. Untested on the phone.
8. **Android 12+ only** (minSdk 31). Is the owner's phone on Android 12 or later?
9. **Cold-start flash (Dark):** on Android 13+ the system remembers the chosen theme for the starting window. On Android 12 (API 31–32) a Dark or Match phone user sees a white starting window for a moment on a cold start.
10. **Restore:** names, weights, times, tags and notes come back; goals and settings (theme, mode, paired scale) don't. A file without `taken_at` is read in the phone's current time zone, so restoring it in another zone can double weigh-ins that are already here. A file saved again by a spreadsheet is rejected if it changed the date, time or `taken_at` format. That a resent ID replaces the old Health Connect record is untested on the phone.
11. **Snore recording** has never run on a phone. Battery use, snoring heard across a room, and recording with the screen locked are unchecked. So are a whole night, the Quick Settings button and the bedtime reminder.
12. **Noise:** a fan or air conditioning makes the snoring minutes too low.
13. **Breathing:** heavy breathing may count as snoring.
14. **Orphaned clip:** if the app is killed while saving a clip, its file can be left behind until that recording is deleted.
15. **Recordings after a reinstall:** recordings and clips aren't in the CSV, so they don't come back.
16. **Forgotten recording:** a nap that isn't stopped runs for up to 12 hours.
17. **Reminder timing:** battery saving may delay it, and one more than an hour late is dropped. A time-zone change that jumps past bedtime skips that evening.
