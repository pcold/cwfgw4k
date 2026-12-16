# Team rosters

Team rosters lists each team's drafted players for the selected season.

## Sub-features

- `rosters-open` shows the Team Rosters heading.
- `rosters-list` shows teams after the roster request loads.

## How to get to it (user POV)

- Choose **Rosters** in the top nav. The path is `/rosters`.
- On a phone, choose **More**, then **Rosters**.

## Driving it with verify-cwfgw4k

Preconditions:

- `doctor.sh` prints `doctor ok`.
- Seed has created a league. Otherwise the body says `No leagues configured.`

- **Open rosters.** Run `node .cursor/skills/verify-cwfgw4k/scripts/drive.mjs rosters`. The script clicks **Rosters** in the Main nav and waits for an `h2` whose text is Team Rosters.
- **Proof.** `/tmp/cwfgw4k-verify/evidence/rosters/headings.json` includes Team Rosters, and `page.txt` does not contain `Failed to load leagues`.

## Gotchas

- Rosters is not a phone tab. It is in the More sheet. The script uses the desktop nav at 1280px.
- The heading can show before the roster rows. `Loading leagues…` is not a finished roster list.
