# Blob-log — PRD

## Why

The owner wants their weigh-ins in Google's health ecosystem without installing another third-party app, on a setup they control. It's the first of a series of small apps for getting fitter, and its database is the base those later apps build on.

## Goals (milestone 1)

- Stepping on the scale is the only thing the owner does. The weight ends up in Health Connect.
- Both household members' readings are kept, correctly attributed, in a database the owner controls.
- Cost: free. No cloud services, no Play Store.

## Non-goals (milestone 1)

Fitbit or Google Health cloud sync, an iPhone app, delivering the partner's data, body fat (unless Known gap 1 resolves), a web app.

## User stories

| ID | Story | Acceptance criteria |
|---|---|---|
| US-1 | As the owner, I set up both people once. | Setup saves two people with name and starting weight. Exactly one is "This is me". Weights outside 20–250 kg are rejected with the spec message. |
| US-2 | As the owner, I pair my scale. | Stepping on the scale during "Find your scale" shows `Found it — <weight> kg` within 15 s (checked on the phone). The scale ID is saved. Other `AA BB` scales are ignored afterwards. `PairingTest`: `autoPairsWhenOneScale`, `noAutoPairWithTwoScales`, `autoPairTriedOnce`, `otherScaleIgnoredWhenPaired`, `anyScaleAcceptedWhenUnpaired`, `filterCarriesScaleId`, `restartStopsFirst`. `FindScaleTest`: `showsLookingThenFound`, `measuringPacketIgnored`, `newerScaleReplacesShown`, `useThisScalePairsAndSaves`, `alreadySavedWeighInNotDoubled`, `timeoutShowsTryAgain`, `bluetoothOffShowsTryAgain`, `opensOnceWhenUnpaired`, `doesNotOpenWhenPaired`. |
| US-3 | As the owner, my weigh-in is saved without opening the app. | With the app closed and the screen off, a weigh-in appears in Readings and Health Connect within 2 minutes. The parser test decodes every final packet in `docs/scale-capture-2026-11-22.txt` as 67.65 kg. |
| US-4 | One weigh-in makes one reading. | Locked packets repeated for 30 s produce exactly one reading (unit test on the dedupe rule). |
| US-5 | Readings are attributed to the right person. | `AssignTest` and `DbTest` (`refsUseSevenDayAverage`, `luggageHeldBack`) cover SPEC rule 3: closest within 2 kg of the 7-day reference with a 2 kg margin assigns; ties, guests, bags and far-off readings stay unassigned. |
| US-6 | I'm asked only when it's unclear. | An unassigned reading posts the spec notification. Assigned readings post nothing. |
| US-7 | I can fix a wrong assignment. | Reassigning to or from the owner adds or removes the Health Connect record. "Delete weigh-in" removes it everywhere (see US-12, US-13). |
| US-8 | The partner's data isn't lost. | Partner readings are stored with raw hex and are never written to Health Connect. |
| US-9 | I open the app and see today's weight and my history. | `HomeTest`: `rangeDefaultsToMonth`, `headlineTextToday`, `headlineTextPastDay`, `emptyPersonShowsPlaceholder`, `historyNewestFirst`, `historyCountExcludesUnassigned`, `notSentMarkerOnlyOwner`, `whoseRowShownOnEveryTab`, `tapTargetsAtLeast48dp`. `NoticeTest` covers the notice strip priority. `TrendTest`: `axisCases`, `axisSingleValue`, `axisWideSpread`, `avg7BreaksAfterGap`, `monthGroupsAcrossYear`. `TrendChartViewTest`: `contentDescriptionPerson`, `emptyRangeDescription`, `scrubReportsNearestIndex`, `plotStartsAfterLabelGutter`. `DbTest`: `readingsForRange`, `historyIncludesUnassigned`, `monthsUseLocalZone`. |
| US-10 | I compare both people on one graph. | `HomeTest`: `compareHidesDay`, `compareSummaryLines`, `compareNoDataLine`. `TrendTest`: `compareBaselineUsesEarlierPoints`, `compareSeriesUsesLocalDays`, `summaryWording`. |
| US-11 | I manage people and appearance in Settings. | `SettingsTest`: `addPersonRunsBackfill`, `addHiddenAtTwo`. `TrendTest.initialsRule`. `DbTest`: `updatePersonPersists`, `personOrder`, `backfillOnlyNewPerson`. |
| US-12 | I can move a weigh-in to someone else from the row sheet. | `RowActionsTest`: `moveAwayFromOwnerRemovesFirst`, `moveToOwnerWrites`, `removeFailureKeepsRow`, `actingOnDeletedReadingIsNoOp`, `sheetAndDialogOpen`. |
| US-13 | I can delete junk safely, and it leaves Health Connect too. | `RowActionsTest`: `deleteUnwrittenSkipsHc`, `deleteWrittenRemovesFirst`, `removeFailureKeepsRow`, `sheetAndDialogOpen`. |
| US-14 | I get short messages about what just happened, and the screen updates live. | `LiveUpdateTest`: `savedBroadcastRefreshesAndShowsSnackbar`, `unassignedBroadcastNoSnackbar`. |
| US-15 | First launch asks for my name and weight. | Behaviour unchanged. Checked on the phone (design spec §10). |
| US-16 | I use the scale alone, or with a second person. | `ModeTest`: `newInstallIsSolo`, `upgradeWithTwoPeopleIsDuo`, `soloAssignIgnoresHiddenPerson`, `soloHidesChipsAndCompare`, `soloFallsBackFromHiddenTab`, `switchToDuoWithoutSecondOpensAdd`, `switchToDuoRestoresAndBackfills`, `someoneElseLinkAddsAndSwitches`. `SettingsTest`: `justMeAsksFirst`, `justMeSwitchConfirmed`. `CaptureTest.captureLogLine`. |
| US-17 | I choose Colourful, Calm or Dark, or let the phone's dark mode decide. | `ThemeTest`: `defaultIsColourful`, `roundTrip`, `tokensPerTheme`. `SettingsTest`: `themeChoiceSaved`, `themeChangeKeepsTabAndRange`, `matchPhoneShowsLightChips`. `ThemeTest`: `matchPhoneFollowsNight`, `fixedChoiceTurnsMatchOff`. |
| US-18 | I can download all weigh-ins as a CSV. | The columns are `date`, `time`, `weight_kg`, `person`, `in_health_connect`, `taken_at`, `scale_id`, `raw_hex`, `health_connect_id`. `CsvExportTest.*` (header and order, unassigned and hidden, name quoting, local time). `SettingsTest.dataRowExists`. |
| US-19 | The blob shows up at empty states and milestones, never for weight changes. | `HomeTest`: `emptyRangeShowsSearchSticker`, `dayWithoutTodayShowsRun`. `RowActionsTest.deleteDialogHasPeek`. `LiveUpdateTest.firstWeighInMessage`. |
| US-20 | My History shows the latest 5 weigh-ins of a month, and I can show the rest. | `HomeTest`: `historyShowsFiveThenMore`, `showMoreRevealsAll`, `fiveRowsNoButton`, `switchingMonthResetsToFive`. |
| US-21 | Blob-log keeps listening without me reopening it. | A 15-minute system job starts the scan again and survives restarts. `BootTest`: `keepJobScheduledOnceAndPersisted`, `keepJobStartsScan`. Toggling Bluetooth is still to be checked on the phone. |
| US-22 | I can see whether Blob-log is listening and when it last caught a weigh-in. | Settings → Scale shows `<status> · <last>`. `PairingTest`: `statusTexts`, `deletedWeighInStillCounts`. `SettingsTest.scaleRowWhenPairedAndNot`. |
| US-23 | I can get my history back after a reinstall. | Restoring a downloaded file adds its weigh-ins and people, all or nothing, and nothing doubles. `CsvRestoreTest`: `roundTrip`, `restoreTwiceAddsNothing`, `oldFormatThenNewFormatAddsNothing`, `oldFormatYesIsNotResent`, `idRowsAreResentUnderSameId`, `ownerFoundByHealthConnectWhenNameDiffers`, `addsSecondPerson`, `thirdNameIsUnassigned`, `namesMatchIgnoringCase`, `bomCrLfAndQuotes`, `rejectsBadHeader`, `rejectsOneBadRow`, `failureLeavesNothing`, `removeWithUnknownIdSkipsHealthConnect`. `SettingsTest`: `restoreDialogTexts`, `restoreCancelChangesNothing`, `restoreConfirmedAdds`, `notABlobLogFile`, `nothingToRestore`, `restoreFailureSaysNothingChanged`. Still to be checked on the phone. |
| US-24 | I set a goal weight and see how far my trend is from it. | `TrendTest`: `goalTexts`, `goalAxisRule`. `TrendChartViewTest`: `goalInDescription`, `goalLineOnlyWhenItFits`. `HomeTest`: `goalLineUnderLegendOnEveryRange`, `goalLineWithoutWeighIns`, `noGoalNoLine`. `SettingsTest`: `goalSavedAndCleared`, `goalOutOfRangeRejected`, `addPersonTakesGoal`, `setupDoesNotAskForGoal`. `DbTest.goalPersistsAndClears`. Still to be checked on the phone. |
| US-25 | I tag a weigh-in with what happened the day before, and add a note. | `TagSectionTest.*`. `HomeTest`: `historyShowsTagsAndNote`, `plainRowHasNoSecondLine`, `historyRefreshesAfterTagging`. `DbTest`: `freshInstallHasSevenTags`, `upgradesV3KeepsEverything`, `upgradesV1ToV4`, `everyUpgradeEndsWithTheSameTables`, `deletedWeighInTakesItsTags`, `tagOnMissingWeighInIsNotKept`, `tagNamesMatchIgnoringCase`, `hiddenTagStaysOnWeighIn`, `addingHiddenTagShowsItAgain`. `CsvExportTest.csvTagsAndNote`. `CsvRestoreTest`: `tagsAndNotesRoundTrip`, `missingTagsAreAdded`, `hiddenTagStaysHidden`, `alreadyHereKeepsItsTags`, `filesWithoutTagsStillRestore`, `failureLeavesNoTags`, `longTagOrNoteRejectsFile`. Still to be checked on the phone. |
| US-26 | I record a nap and see how long I snored. | Short clips of snores and other loud sounds are kept on the phone, never the whole nap. `HomeTest`: `snoringRowOnEachPersonsTab`, `notOnCompare`, `rowShowsThatPersonsLastNap`, `snoringRowBeforeFirstNap`, `snoringRowShowsLastNap`, `recordButtonStarts`, `stopButtonWhileRecording`, `rowFollowsTheRecording`, `snoringRowNotSwipeable`. `SnoreRulesTest.*`, `NapRecorderTest.*`, `ClipStoreTest.*`, `SnoreServiceTest.*`, `ModelFileTest.bundledModelIsTheCheckedOne`. `SnoreActivityTest`: `startAsksThenRecords`, `refusalOffersSettings`, `recordingShowsStopAndMinutes`, `napsNewestFirst`, `staleNapReadsStoppedEarly`. `NapActivityTest`: `showsSnoresAndOtherSounds`, `markCountsAndUndo`, `deleteNapAsksFirst`. `NapDbTest`: `interruptedNapClosed`, `endComesFromHeardTimeNotClock`. `DbTest`: `upgradesV4KeepsEverything`, `everyUpgradeEndsWithTheSameTables`. `PrivacyTest`: `privacyTextCoversMicrophone`, `clipsStayOutOfPhoneTransfer`. Still to be checked on the phone. |
| US-27 | I label who was napping, and who each clip is. | A nap is one person's or both people's, chosen by a person, never by the app. `SnoreActivityTest`: `twoPeopleAskWho`, `bothOfUs`, `cancelWhoRecordsNothing`, `justMeDoesNotAsk`. `NapActivityTest`: `changeWho`, `bothNapLabelsClips`, `labelClearedByTappingAgain`, `onePersonNapHasNoLabels`, `justMeHidesWho`. `NapDbTest`: `napWhoChanges`, `clipLabelledAndCleared`, `clipsStartUnlabelled`. Still to be checked on the phone. |

## Decisions

| # | Decision | Reason |
|---|---|---|
| D-1 | Native Kotlin Android app, sideloaded | Health Connect can only be written from an on-device app. openScale's scale code is Kotlin. No Play review needed. |
| D-2 | Health Connect, not the Fitbit or Google Health API | The Fitbit Web API was shut down on 2 Nov 2026. In a personal setup the Google Health API needs re-login every 7 days. The owner only needs Health Connect. |
| D-3 | Own app instead of openScale or Feelfit | The owner wants no extra third-party app, and wants a configurable base for later apps. |
| D-4 | Background capture from the broadcast advertisement | The 2026-11-22 scan showed the scale broadcasts its weight, so no connection is needed. |
| D-5 | Auto-assign by nearest reference weight, ask when unclear | Hands-free in the common case, and never silently wrong when it's close. |
| D-6 | Own SQLite database plus Health Connect | Keeps the partner's data and the raw bytes. Health Connect only holds the owner's data. |
| D-7 | Notify only for unassigned readings | The owner's choice: quiet unless input is needed. |
| D-8 | ~~One screen (Readings list) and no charts~~ Reversed by D-12 | Health Connect and Fitbit already chart weight. |
| D-9 | Views, platform SQLite; Material Components and RecyclerView allowed; no Compose, Room or chart library; LiteRT allowed for the snore recogniser (D-24) | Smallest dependency set for a two-table app. Narrowed from "plain Views" in v0.3: RecyclerView (History, swipe-to-delete) and Material Components (row sheet) are View-based and save several hundred hand-written lines. |
| D-10 | Owner first; the second person is the next milestone, sent to Apple Health | The owner can use it now. The assignment code already handles two people, so adding the second person is a new person row plus an Apple Health export. Guests and far-off readings are held back from Health Connect. |
| D-11 | Second person → Apple Health milestone deferred (2026-11-25) | Owner: "It's not great." Every option was weak. A share button plus an iPhone Shortcut is manual on both phones. A shared Drive file read by a Shortcut is fragile. An own iPhone app needs a $99/yr account (or a reinstall every 7 days), and iOS can't scan for this scale in the background. Second-person readings are still captured and stored as unassigned. |
| D-12 | Charts and history in Blob-log (reverses D-8) | The owner wants to see raw weigh-ins and trends; Fitbit shows only the last few days. The partner's weigh-ins are viewable here while Health Connect keeps only the owner's. Blob-log's database stays the record for later tagging. |
| D-13 | Three themes: Colourful (default), Calm, Dark | Owner's decision, 2026-11-26. Chosen in Settings and applied by the app itself, ignoring the phone's dark mode. Reverses the earlier "light only". |
| D-14 | Modes: Just me (default) / Two people | Owner's decision, 2026-11-26. The app is public, so most people use it alone. Switching back to Just me hides the second person but keeps their data. Setup doesn't ask; the "Whose?" sheet offers "Someone else uses this scale? Add them". |
| D-16 | Appearance can match the phone (Dark in dark mode, Colourful or Calm otherwise) | Owner, 2026-11-29: picked option A, "another option for light (colourful/calm) or dark mode based on system preference". Narrows D-13's "ignoring the phone's dark mode" to the fixed choices. |
| D-17 | Switching to Just me asks first, and each weigh-in logs the mode and reference weights | Owner, 2026-11-29: a second-person weigh-in was held back because the app was in Just me, and nobody remembered switching. One tap switched silently. Picked option A (a confirm dialog) and the log line so the next case can be proven. |
| D-18 | Weigh-ins are left out of Google cloud backup; direct phone-to-phone transfer stays allowed | Audit recommendation, accepted by the owner ("Fix all"), 2026-12-27. Weight is health data, and the app promises nothing goes to the cloud. |
| D-15 | History shows 5 rows, then "Show N more" | Owner, 2026-11-29: "Otherwise there is just a long list of weigh-ins." One tap shows the rest of the month; it resets to 5 on any switch. |
| D-19 | Listening is kept up by a 15-minute check, not a permanent notification | Owner approved the design, 2026-12-27. A closed app isn't told about Bluetooth changes. A service would be instant but always on screen. |
| D-20 | The CSV file keeps each weigh-in's Health Connect ID, and a restore sends it again under that ID | Owner approved the design, 2026-12-27. Right on both the same phone and a new one; never resending would leave a new phone without them. |
| D-21 | Tags go on each weigh-in, not on each day | Owner, 2026-12-27. It answers "why today?". Days would suit habits over weeks, but need a calendar of their own. |
| D-22 | The goal says "above" or "below", not "to go" | Design approved by the owner, 2026-12-27. "To go" needs to know whether you're losing or gaining, and is wrong once you pass the goal. |
| D-23 | Listen live and save only snore clips, not the whole nap | Owner's choice, 2026-12-31. A nap is about 22 MB at most instead of about 115 MB an hour, and other household sounds aren't all kept. A missed snore is gone, so a few other loud sounds are kept too. Naps are labelled with who was napping, added by the owner the same day. |
| D-24 | YAMNet run by LiteRT, not MediaPipe | Size: about 4.5 MB of runtime against about 21 MB before compression, for the same model and the same scores. MediaPipe also brings a Google reporting library that asks for internet access. |
| D-25 | The project stays free: no paid services to build or run it | Owner, 2026-12-31. Cloud services are avoided because of their cost; working offline isn't a requirement in itself. |

## Backlog

1. Deliver the partner's readings to their Apple Health. Deferred (D-11): revisit if a less manual route appears.
2. ~~Body fat~~: dropped. The scale broadcasts weight only (SPEC Known gap 1, 2026-11-25).
3. ~~Trend chart~~: done in v0.3 (D-12).
4. Later fitness apps reading the Blob-log database or Health Connect.
5. Trends per tag, once there are a month or two of tags (design 2026-12-27 §5). Tagging itself is done (US-25).
6. ~~Goal weights~~: done (US-24).
7. ~~Restore weigh-ins from a CSV~~: done (US-23). With cloud backup off (D-18), it is the way back after a reinstall.
8. Test whether two people's snores can be told apart: train on some recordings, check on others, and go on only if at least 85% of clear single-person snores are right. Needs a way to get clips off the phone.
9. Nights with both people, then comparing nights.
