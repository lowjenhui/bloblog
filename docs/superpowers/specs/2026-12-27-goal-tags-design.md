# Goal weight and tags on weigh-ins: Design

**Status:** approved by the owner, 2026-12-27. Built, to be tested on the phone. Base spec: [SPEC.md](../../../SPEC.md). Look and feel: [DESIGN.md](../../../DESIGN.md). Names and weights below are made up.

## 1. Why
- **Goal:** see how far the trend is from a weight you chose.
- **Tags:** answer "why did my weight jump today?" by recording what happened the day before each weigh-in.

**Goals:** two taps to tag a weigh-in; tags are readable in History without opening anything; the data survives a reinstall through the CSV.

**Not included:** trends per tag (section 5), reminders to tag, tags on days without a weigh-in, renaming tags, goal dates or predictions.

**Must not happen:** praise or blame for weight going up or down (colour, wording or blob); tags, notes or goals reaching Health Connect; a goal squashing the graph flat.

## 2. Approaches considered
- **Tags on each weigh-in or on each day:** each weigh-in (the owner's choice, 2026-12-27). It answers "why today?". Days would suit habits over weeks, but need a calendar of their own.
- **Fixed tags or free text only:** a tag list you can add to, plus a free note. Free text alone can't be counted later.
- **"To go" or "above / below":** above / below. "To go" needs to know whether you're losing or gaining, and is wrong once you pass the goal.
- **Always draw the goal line, or only when it fits:** only when it fits.

## 3. Goal weight

**Setting it:** the add and edit person dialogs get a third field, `Goal (kg, optional)`. Empty means no goal. Otherwise the usual check: `Enter a weight between 20 and 250 kg.` First-launch setup doesn't ask. In Settings the person's line becomes `Started at 66.30 kg · Goal 63.00 kg`.

**On Home:** one line under the graph legend, 12 muted, on every range, for a person with a goal:

```
Goal 63.00 kg · average 2.58 kg above
```

- `average 0.40 kg below` when under it, `average at goal` within 0.05 kg, and only `Goal 63.00 kg` if there are no weigh-ins.
- The average is the 7-day average in the headline. It doesn't change while sliding.

**On the graph:** a dashed `text-muted` line labelled `goal` at its right end. It shows only if fitting it makes the axis at most twice as tall as without it. So with weigh-ins from 65.0 to 66.8, a goal of 63 shows; with weigh-ins from 65.8 to 66.2 it doesn't. The text line shows either way. Compare has no goal.

The graph's spoken description ends with `Goal 63.00 kg.`

## 4. Tags and notes

**Row sheet** (assigned weigh-ins only; an unassigned one is about whose it is):

```
  ⚖  65.70 kg
     Wed 25 Nov · 07:15 · Alex

  What happened the day before?
  [Ate out] [Late dinner] [Alcohol] [Travel]
  [Ill] [Exercise] [Poor sleep] [+ Add tag]

  ✎ Add a note

  Move to
  (SL) Sam Lee
  🗑 Delete weigh-in
```

- Tapping a tag switches it on or off and saves straight away. On = `select` fill, off = `surface-grey`. Chips wrap, each 48 tall to tap. The sheet scrolls if it's taller than the screen.
- **`+ Add tag`:** a dialog with one field, `Tag`, and `Cancel` / `Add`. At most 20 characters, no `;`. Empty: `Enter a tag.` The new tag is switched on for this weigh-in. A name that already exists, in any case, just switches that one on.
- **Removing a tag:** press and hold it, then `Remove "Travel" from the list?` with `Weigh-ins that have it keep it.` and `Cancel` / `Remove`. Adding the same name later brings it back. A removed tag still shows in the sheet of a weigh-in that has it.
- **Note:** `✎ Add a note` opens a dialog with one field and `Cancel` / `Save`, at most 200 characters. Once saved, the row shows the note; saving it empty removes it.
- The tag list is shared by both people. Moving a weigh-in keeps its tags and note. Deleting it deletes them.

**History:** a weigh-in with tags or a note gets a second line, 12 muted, one line with `…` if too long:

```
Wed 25 Nov · 07:15                    65.70 kg
Ate out · Late dinner · birthday at Mum's
```

**CSV:** two more columns at the end, `tags` (separated by `;`) and `note`. Restore brings both back and adds tags missing from the list. Files without them still work. A weigh-in that is already here is left alone, even if its tags differ. The goal isn't in the file, as no settings are.

## 5. Later: trends per tag
Once there are a month or two of tags: `After Ate out: usually 0.40 kg above your average (9 times)`, comparing each tagged weigh-in with the 7-day average before it. Hidden until a tag has 5 uses, and worded as a pattern, not a cause. It gets its own design. Everything it needs is stored by this one.

## 6. Data
Database version 4:
- `person.goal_centi`, nullable.
- `reading.note`, nullable.
- `tag(id, name, hidden)`, names unique ignoring case, filled with the seven tags above, in that order.
- `reading_tag(reading_id, tag_id)`, one row per tag on a weigh-in.

Upgrading keeps everything that's there. No new dependencies or permissions.

## 7. Done when
- Goal: set, changed and cleared in Settings; the text is right above, below, at the goal and with no weigh-ins; the line shows and hides by the rule in section 3.
- Tags: on, off, added, removed from the list and brought back; History shows them; moving keeps them and deleting removes them.
- A CSV made with tags and notes restores them exactly into an empty app; older files still restore.
- A version 3 database upgrades with nothing lost.
- On the phone: the sheet is usable with large text, and tagging takes two taps from Home.
