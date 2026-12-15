# Season rules

Season rules shows how a season pays finishers, how the draft works, and that the weekly ledger is zero-sum. The payouts card comes from the API. The draft card does not.

## Sub-features

- `rules-open` opens Season Rules from the main nav.
- `rules-static` shows The Draft and Zero-Sum Scoring without a second request.
- `rules-payouts` shows Weekly Payouts once season rules have loaded.

## How to get to it (user POV)

- On a window at least 1024px wide, choose **Rules** in the top nav.
- On a narrower window, choose **More**, then **Rules** in the sheet titled More.
- Open `http://127.0.0.1:8080/rules` directly. The drive does not use this as its only step. It clicks **Rules**.

## Driving it with verify-cwfgw4k

Preconditions:

- `doctor.sh` prints `doctor ok`.
- Seed has created a season, so Weekly Payouts can render.

- **Open the app.** The home page heading is Scoreboard. The script opens `/` and waits for that `h2`.
- **Open rules.** Choose **Rules**. The script clicks the `Rules` link in `nav[aria-label="Main"]`. The address becomes `/rules`.
- **Static cards.** The Draft and Zero-Sum Scoring headings are on the page.
- **Payouts.** The Weekly Payouts heading is on the page. That heading is absent when season rules did not load.
- **Proof.** `node .cursor/skills/verify-cwfgw4k/scripts/drive.mjs rules` writes `/tmp/cwfgw4k-verify/evidence/rules/page.txt`, `headings.json`, and `page.png`.

## Gotchas

- Below the `lg` breakpoint, Rules is not in the tab bar. It is inside More. The script clicks the desktop nav, so the window is 1280px wide.
- The `h1` is the Castlewood FG wordmark. Season Rules is an `h2`.
- The Draft still renders when the rules request fails. Do not treat that card as proof the season loaded.
- A disabled rules query renders nothing. There is no "Loading season rules" line in that case. Missing Weekly Payouts means the season id never arrived.
- `./gradlew seed` deletes the docker compose volume for this repo. Do not run launch against a database you need to keep.
- The first visit opens a dialog titled Which team is yours? Season Rules stays on the page behind it. `page.txt` contains both. Dismissing the dialog is not required to read the payouts.
