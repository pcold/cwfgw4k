---
name: verify-cwfgw4k
description: Drive the Castlewood FG web UI in a browser and save proof that a page works. Use when a change needs a run of the local app, not only unit tests.
---

# Verify Castlewood FG

Drive the React UI that `./gradlew run` serves at `http://127.0.0.1:8080`.
The JSON API is under `/api/v1`.
One Postgres listens on port 5432 and one app listens on port 8080.
Do not start a second copy.

The feature map is `features/README.md`.
A proof that opens one page is incomplete for a change that touches a different page in that map.

## Launch

From the repository root:

```sh
.cursor/skills/verify-cwfgw4k/scripts/launch.sh
```

The script requires JDK 25 (`java -version` prints 25) and `docker`.
It copies `dev.properties.example` to `dev.properties` when that file is missing.
It fills an empty `AUTH_SESSION_SECRET`, `AUTH_ADMIN_USERNAME`, and `AUTH_ADMIN_PASSWORD`.
It does not print those values.
`./gradlew seed` runs `docker compose down -v` and starts Postgres again.
That deletes the compose project's database volume.
`./gradlew run` stays in the background.
Ready means `GET /api/v1/health` returns `"status":"ok"` and `"database":"connected"`.
The script waits up to 15 minutes for that response.
A process that merely listens is not ready.

Logs go to `/tmp/cwfgw4k-verify/run.log`.
The app pid is `/tmp/cwfgw4k-verify/app.pid`.

## Doctor

```sh
.cursor/skills/verify-cwfgw4k/scripts/doctor.sh
```

Run this first when a page looks wrong.
It checks that the recorded pid is alive.
It checks that `/api/v1/health` reports `status` `ok`, `service` `cwfgw`, and `database` `connected`.
It does not change the app.

## Drive

```sh
node .cursor/skills/verify-cwfgw4k/scripts/drive.mjs rules
```

`rules` is the journey to run for a first proof.
The same script accepts `scoreboard`, `standings`, `rosters`, and `bets`.
It opens `http://127.0.0.1:8080/` in headless Chrome at 1280 by 900.
It clicks the named link in the nav whose accessible name is `Main`.
It waits until the page heading and the listed section headings are in the document.
It does not call test-only endpoints or set React state.

Set `VERIFY_BASE_URL` when the app is not on `http://127.0.0.1:8080`.
Set `CHROME` when the binary is not `google-chrome`.

## Evidence

The script writes under `/tmp/cwfgw4k-verify/evidence/<feature>/`:

- `before.txt` is the scoreboard text before the click.
- `page.txt` is the text after the click.
- `headings.json` lists `h2` and `h3` text and the URL.
- `page.png` is a screenshot of that page.
- `health.txt` is the health response at the end of the drive.

A passing rules run has `h2` text `Season Rules`.
It also has `h3` text `The Draft`, `Zero-Sum Scoring`, and `Weekly Payouts`.
`Weekly Payouts` is rendered from season rules on `/api/v1`.
`The Draft` is static, so it alone does not prove the season loaded.

## Cleanup

```sh
.cursor/skills/verify-cwfgw4k/scripts/cleanup.sh
```

This kills the app pid and the Chrome pid recorded under `/tmp/cwfgw4k-verify`.
It runs `docker compose down` when this launch started compose.
It deletes `dev.properties` only when this launch created that file.
It does not delete `/tmp/cwfgw4k-verify/evidence`.
After cleanup, `page.txt` and `page.png` must still be there.

Run cleanup after a failed launch too.
A half-started Gradle process should not keep port 8080.

## Helpers

| Script | Command |
| --- | --- |
| Launch | `.cursor/skills/verify-cwfgw4k/scripts/launch.sh` |
| Doctor | `.cursor/skills/verify-cwfgw4k/scripts/doctor.sh` |
| Drive | `node .cursor/skills/verify-cwfgw4k/scripts/drive.mjs <feature>` |
| Cleanup | `.cursor/skills/verify-cwfgw4k/scripts/cleanup.sh` |

Keep the map current with `/maintain-verification-skill` when pages or nav labels change.
