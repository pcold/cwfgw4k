# Castlewood FG verification map

Read this index, then follow the feature file for the page you need to prove. Launch, doctor, drive, and cleanup are in `../SKILL.md`.

## Baseline preconditions

- One app at `http://127.0.0.1:8080`, started by `../scripts/launch.sh` from this repository.
- Postgres from that same launch, on port 5432, after `./gradlew seed`.
- `../scripts/doctor.sh` prints `doctor ok` before a drive.
- Do not drive an app you did not start. Port 8080 and port 5432 are shared by the whole machine.

## Driving conventions

- Start from the seeded app unless the feature file says otherwise.
- Click links in `nav[aria-label="Main"]` at a 1280px window. The visible label is the accessible name.
- Run `node ../scripts/drive.mjs <feature>`.
- Leave files under `/tmp/cwfgw4k-verify/evidence` in place when you clean up.

## Proof and skip reporting

- Save the page text from before the click and after it.
- A UI proof includes `page.txt`, `headings.json`, and `page.png`.
- `health.txt` records `/api/v1/health` beside the screenshot.
- Name the feature id in the command you ran.
- If a heading the feature file requires is missing, keep `failed.txt` and say which precondition failed. Do not call a different page a pass for this one.

## Features

- [Season rules](./rules.md) is the first journey. It opens Rules and checks the static draft card and the payouts card from the API.
- [Scoreboard](./scoreboard.md) is the home page.
- [Team standings](./standings.md) opens from Standings.
- [Team rosters](./rosters.md) opens from Rosters.
- [Late row bets](./bets.md) opens from Bets.
