# To test on the phone

Everything here passes its automatic tests but hasn't been tried on a real phone. It was merged into `main` on 2026-12-31, before these checks, at the owner's request.

## Before installing
- [x] Download a CSV from the app that's on the phone now, and keep it somewhere outside the app. This is the only way back: once the new version has opened the database, an older version can't. Going back means uninstalling, then installing the older version. The version from before this branch can't restore a CSV.
- [ ] Build on the computer used before, so it installs over the current app: `git checkout main`, `git pull`, then `./gradlew :app:assembleRelease`.

## A. After installing
- [ ] All weigh-ins, people and the theme are still there.
- [ ] Settings → Scale says `Listening` and `Use a different scale ›`. (`Find your scale ›` means it didn't pair by itself.)
- [ ] A normal weigh-in is saved with the app closed, and reaches Health Connect once.

## B. Listening
- [ ] Turn Bluetooth off and on, leave the app closed for 20–30 minutes, then weigh in. It's saved.
- [ ] Restart the phone with Bluetooth off, turn it on, wait up to 30 minutes with the app closed, then weigh in. It's saved.
- [ ] Settings → Scale → `Use a different scale ›`, step on: `Found it — … kg` within 15 seconds. `Use this scale` saves that weigh-in once.
- [ ] After a day, the battery page shows nothing unusual for Blob-log.

## C. Restore
- [ ] Restore the CSV from before installing: `Nothing to restore. Those weigh-ins are already here.`
- [ ] Download a new CSV, delete one weigh-in that's in Health Connect, restore the new file, go back to Home. That weigh-in is in Health Connect once, not twice.

## D. Smaller fixes
- [ ] Tap a `Whose weigh-in?` notification with the app open in the background: Back leaves the app, with no second Home behind it.
- [ ] Largest system font in Just me: the ⚙ button is fully visible.
- [ ] Health Connect → Blob-log → privacy text isn't under the status bar.
- [ ] Google account → backups: delete any old Blob-log copy.

## E. Goal and tags
- [ ] From Home, tap a weigh-in and then a tag: it's on in those two taps, and History shows it after closing the sheet.
- [ ] Largest system font: the sheet scrolls to `Delete weigh-in`, and scrolling back up doesn't close it by accident.
- [ ] Keyboard up, largest font: `+ Add tag`, `✎ Add a note` and editing a person (all three fields) keep the field and `Save` / `Add` reachable.
- [ ] Press and hold a tag: it asks to remove it. With TalkBack, a tag says when it's on, and offers `Remove from list`.
- [ ] With a goal near your weight, the dashed line and `goal` are readable in Colourful, Calm and Dark.

## F. Snore recording

Built after the list above, and never run on a phone. Build from the branch that has it. It upgrades the database (version 5), so download a CSV first: an older version can't open it afterwards.

- [ ] After installing, all weigh-ins, people, tags and the theme are still there.
- [ ] The first `Record snoring` shows the explanation, then Android's microphone prompt. After refusing, `Open settings` opens the app's settings.
- [ ] A nap of at least an hour with the screen locked records to the end. Note the battery drop.
- [ ] At least 9 in 10 snore clips are snores, and no more than 1 of the other sounds is. If not, adjust the 0.3 score and repeat.
- [ ] Snoring minutes look right against a separate recording of one nap, made on another device.
- [ ] One nap with the fan or air conditioning on, and one without. Compare.
- [ ] A call during a nap: the recording says how long the microphone was blocked, and carries on.
- [ ] `Stop` from the notification ends the recording and saves it.
- [ ] Force-stop during a recording, then reopen: it reads `Stopped early at …`.
- [ ] A normal weigh-in is still caught while recording.
- [ ] Clips play and are loud enough to hear.
- [ ] The Home row changes to `Stop` and back without reopening the app.

## G. Whole nights, Quick Settings button and bedtime reminder

Built after section F, and never run on a phone. Build from the branch that has it. The database stays at version 5.

- [ ] A full night with the screen locked records to the end.
- [ ] Its clips come from all parts of the night.
- [ ] Note the battery drop for a night plugged in, and for one not plugged in.
- [ ] `Add a Quick Settings button ›` adds the button, and the row goes away. (On Android 12, add it from the Quick Settings edit screen.)
- [ ] The button starts and stops a recording, also from the lock screen. It is lit with `Listening` while recording.
- [ ] With the Snoring screen already open, tapping the button still starts.
- [ ] The bedtime reminder comes at about the right time, and tapping it starts.
- [ ] The reminder still comes after restarting the phone.

If something fails, note what the screen said, and run `adb logcat -s Bloblog` if a computer is at hand.
