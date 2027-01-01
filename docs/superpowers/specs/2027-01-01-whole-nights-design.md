# Whole nights, a quick start and a bedtime reminder: Design

**Status:** built, to be tested on the phone. The owner approved the outline (quick start, reminder, 12 hours, clips spread across the night) on 2027-01-01; the details here are Claude's choices. Extends [2026-12-31-snore-clips-design.md](2026-12-31-snore-clips-design.md); what isn't mentioned here stays as it is there. Times are made up.

## 1. Why
The owner wants an easy way to record when either person naps or sleeps. Recording stops after 4 hours and the clip limit can be used up early in a night, so only naps work today.

**Not included:** starting by itself (Android doesn't let an app turn on the microphone from the background), splitting the minutes between two people, comparing nights, exporting clips.

**Must not happen:** the microphone coming on without a tap; a reminder that nags, or that comes while already recording.

## 2. Approaches considered
- **One kind of recording, or separate nap and night modes:** one. Nothing to choose at bedtime. The cost is that a forgotten nap runs for up to 12 hours instead of 4.
- **Spreading clips:** thin them out as the night goes on. Saving every clip and choosing at the end needs far more space. Fixed wider gaps would leave naps with few clips.
- **Quick start:** a Quick Settings button. It's reachable from any screen, and a Home Screen widget would need more code for the same tap.
- **Reminder time:** an ordinary alarm, which may come some minutes late. An exact one needs an extra permission.

## 3. Whole nights
- Recording stops by itself after **12 hours** (was 4): `Stopped after 12 hours.`
- At most **120 snore clips** a recording (was 60), about 42 MB with the 10 other sounds.
- **Spread:** clips start at least 30 seconds apart. When a 121st would be kept, the gap doubles (1 minute, 2, 4 and so on) until at least one clip has to go. Clips closer than the new gap to the one kept before them are deleted, and the new gap applies from then on. So a nap keeps them close together, and a night has them from start to end.
- All clips together still stay under 200 MB. That is about 5 full nights; the minutes stay after clips go.
- Snoring time of an hour or more reads `1 h 35 min`.

**Wording**, now that it isn't only naps:

| Was | Now |
|---|---|
| `Who's napping?` | `Who's sleeping?` |
| `Last nap Thu 31 Dec · 14 min` | `Last recorded Thu 31 Dec · 14 min` |
| `Record a nap to hear if you snore.` | `Record a nap or a night to hear if you snore.` |
| `Blob-log listens for snores while you nap. … Make sure anyone napping with you is happy with that.` | `Blob-log listens for snores while you sleep. … Make sure anyone sleeping near you is happy with that.` |
| `🗑 Delete nap`, `Delete this nap?` | `🗑 Delete recording`, `Delete this recording?` |
| Privacy: `If you record a nap, …` | `If you record your sleep, …` |

## 4. Quick Settings button
- Named `Record snoring`. Tapping it opens the Snoring screen and starts, asking `Who's sleeping?` in Two people mode. If the phone is locked, it asks to unlock first.
- While recording it is lit, with `Listening` under the name. Tapping it stops, without unlocking.
- **Adding it:** on Android 13 and later the Snoring screen has a row, `Add a Quick Settings button ›`, which opens Android's own prompt. The row goes away once it's added. On Android 12 it's added from the Quick Settings edit screen.

## 5. Bedtime reminder
- A row on the Snoring screen: `Bedtime reminder` with `Off` or `22:30`. Off to begin with.
- Tapping it opens a time picker, starting at the set time, or 22:30. When it's already on, a dialog comes first: `Change time`, `Turn off`, `Cancel`.
- Every day at about that time, in the phone's current time zone: a notification, `Record tonight?`, with `Tap to listen for snores.` Tapping it does what the Quick Settings button does.
- It isn't shown while recording, and it goes away by itself after 3 hours, or when a recording starts.
- It survives a restart, an app update, and a change of time or time zone.
- If notifications are off, setting a time asks for the permission. If refused, the reminder stays off: `Turn on notifications to get a reminder.`

## 6. Done when
- Tests cover the limits, the thinning, the button's states, and each way the reminder is set again.
- On the phone: a full night with the screen locked records to the end, clips come from all parts of it, and the battery drop is noted, plugged in and not. The button starts and stops, also from the lock screen. The reminder comes at about the right time, including after a restart.
