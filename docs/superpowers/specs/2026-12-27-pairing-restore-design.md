# Scale pairing, steady listening, last weigh-in caught, CSV restore: Design

Approved by the owner on 2026-12-27. Base spec: [SPEC.md](../../../SPEC.md). Look and feel: [DESIGN.md](../../../DESIGN.md).

**Why:** keep other people's weigh-ins out, notice when capture stops, and be able to get the history back after a reinstall (cloud backup is off, PRD D-18).

**Not included:** pairing several scales, a permanent notification, editing or merging existing weigh-ins from a file, restoring settings.

## Approaches considered
- **Hearing that Bluetooth is back:** a 15-minute check (chosen) or a permanent notification with a service (instant, but always on screen). A closed app isn't told about Bluetooth changes.
- **Restore and Health Connect:** keep each weigh-in's Health Connect ID in the file and send again under the same ID (chosen: right on both the same phone and a new one), or never resend (a new phone would miss them).

## 1. Scale pairing
- The paired scale's ID is saved as `scale_id` in the `settings` preferences. Paired: only that scale's packets count, both in the scan filter and again when a packet arrives. Not paired: any `AA BB` scale counts, as before.
- **Automatic, once:** the first time this version starts listening, if every saved weigh-in has the same scale ID, that scale is paired. This is tried once only.
- **Find your scale** (its own screen; texts as in SPEC.md) opens by itself once, when the owner exists, the app is listening and no scale is paired. Back leaves it. It can be opened again from Settings.
- It shows the newest locked packet it hears, so stepping on your own scale replaces a neighbour's. `Use this scale` pairs it, and saves that weigh-in if it isn't already saved.
- If Bluetooth is off or not allowed, it shows the `No scale found…` text with `Try again` straight away.

## 2. Steady listening
- A system job starts the scan again about every 15 minutes, and survives restarts. Doze can delay it. The faster retry after a boot stays.

## 3. Last weigh-in caught
Settings gets a section **Scale** between Appearance and Data:
- Line: `<status> · <last>`.
  - Status: `Listening`, `Not listening: Bluetooth is off`, `Not listening: Bluetooth isn't allowed`, or `Not listening: reopen Blob-log to try again`.
  - Last: `last weigh-in caught today at 07:42`, `last weigh-in caught Wed 25 Nov at 07:15`, or `no weigh-ins caught yet`. A caught weigh-in counts even if it was deleted later.
- Row: `Use a different scale ›` when paired, `Find your scale ›` when not. It opens Find your scale.

## 4. CSV restore
**File:** the download adds four columns at the end: `taken_at` (milliseconds), `scale_id`, `raw_hex`, `health_connect_id`. Older five-column files can still be restored.

**Row in Settings → Data:** `Restore weigh-ins (CSV)`, caption `Adds weigh-ins from a downloaded file.`

**Flow:** pick a file, then a dialog with the notebook sticker:
- Title `Restore 188 weigh-ins?` (`Restore 1 weigh-in?`)
- Body, one line each, leaving out what doesn't apply: `Alex 150 · Sam Lee 38 · no name 3`; `Sam Lee will be added as the second person.`; `24 more are already here and will be skipped.` (`1 more is already here and will be skipped.`)
- Buttons `Cancel` / `Restore`
- Then the message `Restored 188 weigh-ins`.
- Nothing new: no dialog, only `Nothing to restore. Those weigh-ins are already here.`
- Not a readable Blob-log file: `That isn't a Blob-log CSV. Nothing was restored.` One bad row rejects the whole file.
- Saving fails: `Couldn't restore the file. Nothing was changed.`

**Rules**
- It only adds, all or nothing. It never changes, reassigns or deletes a weigh-in, and posts no notifications.
- **Already here** = a weigh-in with the same weight in the same minute.
- **People**, comparing names without case:
  1. A name that matches a person is that person.
  2. If the owner's name isn't in the file, the name with weigh-ins marked `yes` for Health Connect is the owner (a fresh install may have been set up with a different spelling).
  3. If there is no second person, the remaining name with the most weigh-ins is added as one, with their earliest weight in the file as starting weight, and the app switches to Two people.
  4. Anyone else, or an empty name, is unassigned (`Whose?`).
- **Health Connect:**
  - With a Health Connect ID: the ID is kept and the weigh-in counts as not sent. If it's the owner's, Home sends it as usual; the same ID replaces the old record instead of adding one.
  - Without an ID and marked `yes`: counts as sent and is never sent again. Its record can't be found later, so deleting or moving it leaves the Health Connect copy.
  - Without an ID and marked `no`: gets a new ID and is sent if it's the owner's.
