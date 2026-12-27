# To test on the phone

Everything here passes its automatic tests but hasn't been tried on a real phone. Branch: `claude/tender-ptolemy-ovcmxm`. Don't merge it into `main` until section A to D is ticked.

## Before installing
- [ ] Download a CSV from the app that's on the phone now, and keep it somewhere outside the app.
- [ ] Build on the computer used before, so it installs over the current app: `git fetch`, `git checkout claude/tender-ptolemy-ovcmxm`, `git pull`, then `./gradlew :app:assembleRelease`.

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

If something fails, note what the screen said, and run `adb logcat -s Bloblog` if a computer is at hand.
