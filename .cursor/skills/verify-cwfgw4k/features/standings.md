# Team standings

Team standings ranks teams for the selected season. The order comes from the API.

## Sub-features

- `standings-open` shows the Team Standings heading.
- `standings-table` lists teams after the season rankings load.

## How to get to it (user POV)

- Choose **Standings** in the top nav. The path is `/rankings`.
- On a phone, choose the **Standings** tab.

## Driving it with verify-cwfgw4k

Preconditions:

- `doctor.sh` prints `doctor ok`.
- Seed has created a league. Otherwise the body says `No leagues configured.`

- **Open standings.** Run `node .cursor/skills/verify-cwfgw4k/scripts/drive.mjs standings`. The script clicks **Standings** in the Main nav and waits for an `h2` whose text is Team Standings.
- **Proof.** `/tmp/cwfgw4k-verify/evidence/standings/page.txt` contains Team Standings and does not contain `Failed to load leagues`.

## Gotchas

- The nav label is Standings. The heading is Team Standings. The path is `/rankings`.
- `Loading leagues…` means the rankings request has not started. Wait for it to clear.
