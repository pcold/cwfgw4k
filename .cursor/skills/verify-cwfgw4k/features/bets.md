# Late row bets

Late row bets shows the side bets for the selected season.

## Sub-features

- `bets-open` shows the Late Row Bets heading.
- `bets-body` replaces the loading line once the bet data loads.

## How to get to it (user POV)

- Choose **Bets** in the top nav. The path is `/late-row-bets`.
- On a phone, choose **More**, then **Bets**.

## Driving it with verify-cwfgw4k

Preconditions:

- `doctor.sh` prints `doctor ok`.
- Seed has created a league. Otherwise the body says `No leagues configured.`

- **Open bets.** Run `node .cursor/skills/verify-cwfgw4k/scripts/drive.mjs bets`. The script clicks **Bets** in the Main nav and waits for an `h2` whose text is Late Row Bets.
- **Proof.** `/tmp/cwfgw4k-verify/evidence/bets/headings.json` includes Late Row Bets, and `page.txt` does not contain `Failed to load leagues`.

## Gotchas

- The nav label is Bets. The heading is Late Row Bets. The path is `/late-row-bets`.
- Bets is in the More sheet on a phone, not in the tab bar. The script uses the desktop nav.
