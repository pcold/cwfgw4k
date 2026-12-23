# Scoreboard

The scoreboard is the home page. It shows the selected tournament's results for the signed-in view, and it still loads when nobody is signed in.

## Sub-features

- `scoreboard-open` shows the Scoreboard heading at `/` and at `/scoreboard`.
- `scoreboard-tournament` lists a tournament once the season has a schedule.
- `scoreboard-guest` hides Finalize Results and the ESPN import warnings from anyone but an admin.

## How to get to it (user POV)

- Open the site. `/` renders the scoreboard.
- Choose **Scoreboard** in the top nav.
- On a phone, choose the **Scores** tab. That tab goes to `/scoreboard`.

## Driving it with verify-cwfgw4k

Preconditions:

- `doctor.sh` prints `doctor ok`.
- A seeded season has at least one tournament. Otherwise the body says `No tournaments scheduled for this season.`

- **Open the page.** Run `node .cursor/skills/verify-cwfgw4k/scripts/drive.mjs scoreboard`. The script opens `/`, clicks **Scoreboard** in the Main nav, and waits for an `h2` whose text is Scoreboard.
- **Guest finalize.** With no login, the page has no **Finalize Results** button. The script's `page.txt` is the place to check that absence.
- **Proof.** Read `/tmp/cwfgw4k-verify/evidence/scoreboard/page.txt` and `page.png`. The heading Scoreboard is in `headings.json`.

## Gotchas

- The phone tab says Scores. The desktop link and the `h2` say Scoreboard.
- The heading renders while leagues are still loading. `Loading leagues…` under it is not a finished scoreboard.
- `No leagues configured.` means seed did not leave a league. Do not treat the heading alone as a full scoreboard.
- Finalize Results is an admin action. A signed-out proof must not expect that button. An admin sees it only on a tournament that does not finalize itself: one with no ESPN link, or one reset with **Do not finalize automatically again**.
- An admin sees the stored ESPN import warnings of the season's completed tournaments above the scoreboard, newest first, whichever tournament is selected. With no warning to show, the section is absent.
