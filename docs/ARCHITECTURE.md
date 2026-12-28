# CWFGW4K Architecture

A fantasy PGA Tour league tracker for one league, the Castlewood group. Each season the teams hold their draft
outside the app. An admin then uploads the rosters and the tournament schedule. A tournament linked to ESPN
finalizes itself once it is over. The app turns the results into payouts, the weekly zero-sum ledger, the late-row
side bets and the season standings. It overlays ESPN's live leaderboard while a tournament is in play.

This document is the architectural reference: the domain, the persistence rules, the tournament lifecycle,
the payout rules and the HTTP surface. It does not cover the code-style contract (see
[`.claude/CLAUDE.md`](../.claude/CLAUDE.md), [`src/CLAUDE.md`](../src/CLAUDE.md), [`ui/CLAUDE.md`](../ui/CLAUDE.md))
or local setup (see [`DEV.md`](DEV.md)). Per-field wire shapes live in the Kotlin DTOs, not here.

Every rule below names the code that implements it and, where one exists, the spec that pins it. When this
document and the code disagree, the code is right and this document has a bug.

---

## Table of Contents

1. [Stack](#1-stack)
2. [Domain Map](#2-domain-map)
3. [Conventions](#3-conventions)
4. [Persistence](#4-persistence)
5. [Transactional Invariants](#5-transactional-invariants)
6. [State Machines](#6-state-machines)
7. [Scoring and Payouts](#7-scoring-and-payouts)
8. [ESPN Integration](#8-espn-integration)
9. [HTTP API Surface](#9-http-api-surface)
10. [Package Layout](#10-package-layout)
11. [Deployment](#11-deployment)
12. [Open Questions](#12-open-questions)

---

## 1. Stack

| Layer | Choice |
|---|---|
| Language | Kotlin 2.4 (language version 2.3) on JVM 25 |
| HTTP | Ktor 3.6 server on Netty; Ktor CIO client for ESPN |
| JSON | kotlinx.serialization |
| Database | PostgreSQL; jOOQ 3.21 for queries, Flyway 13 for migrations, HikariCP for pooling |
| Caching | Postgres `UNLOGGED` table for responses; Caffeine in-process for ESPN |
| Auth | Signed session cookie, bcrypt password hashes |
| Logging | logback + kotlin-logging, one `key=value` line per event |
| Tests | Kotest (including property tests), Testcontainers Postgres |
| Lint and coverage | ktlint, detekt with the repo's own `detekt-rules` subproject, Kover |
| UI | React 19, React Router 8, TanStack Query 5, Tailwind 4, TypeScript 6, Vite 8, Vitest |
| Build | Gradle; the node-gradle plugin builds the UI into the fat jar |
| Runtime | One fat jar (`cwfgw4k-all.jar`) in a Temurin 25 JRE image on Cloud Run |

Versions are pinned in [`gradle/libs.versions.toml`](../gradle/libs.versions.toml) and `ui/package.json`.

`db/schema.sql` is a generated dump of the migrated schema (`./gradlew updateSchemaDump`). `check` fails when
it drifts from the migrations, so the file is a reliable map of the current tables.

## 2. Domain Map

```
League
 └─ Season (year, number, rules)
     ├─ Rules: payout per place, tie floor, side-bet rounds, side-bet amount
     ├─ Tournament (dates, payout multiplier, status, ESPN event id, team-event flag)
     │   ├─ TournamentResult (golfer, position, score to par, round scores, pair key)
     │   └─ PlayerOverride (ESPN competitor -> golfer)
     ├─ Team (owner, name)
     │   └─ RosterEntry (golfer, draft round, ownership %)
     └─ FantasyScore (team x tournament x golfer: position, ties, base payout, share)
Golfer (global; ESPN/PGA player id)
User (username, role admin | user)
```

- **League.** One row in practice. Seasons hang off it.
- **Season.** Identified by `season_year` and `season_number` (when the create request names none, the next free
  number, from `SeasonRepository.nextSeasonNumber`). Owns its rules: the payout table and the side-bet rounds live
  in the side tables `season_rule_payouts` and `season_rule_side_bet_rounds`; the tie floor and side-bet amount are
  columns. `max_teams` is stored and returned (as `maxTeams`) but nothing enforces it; the team count is whatever the
  roster upload creates.
- **Tournament.** A season's schedule entry. `pga_tournament_id` is the ESPN event id once linked.
  `payout_multiplier` (default 1) scales every payout for that event. `is_team_event` marks two-player events
  such as the Zurich Classic. `week` is the display label from the schedule upload.
- **Team and roster.** Teams belong to one season. A roster entry puts a golfer on a team with a `draft_round`
  and an `ownership_pct`; two teams can each own a share of one golfer. A team holds at most one pick per round.
- **Golfer.** Global across seasons, unique by `pga_player_id`. A golfer imported from an ESPN team entry
  has no PGA id when ESPN did not [identify the partner](#team-partners).
- **Side bets.** Not stored. Derived in the report from the fantasy scores of each team's pick in the season's
  side-bet rounds.
- **Reports.** Not stored. The weekly report, standings, player rankings and golfer and league history are assembled
  from persisted scores on each request, then cached (see [Response cache](#response-cache)).

## 3. Conventions

### URL prefix and auth

Every API route sits under `/api/v1` (`App.kt`). Anything else serves the bundled UI: `/`, `/assets/{file}`,
`/static/{file}`, the app icons and web manifest at the root by name (`ROOT_FILES`, one per file in `ui/public/`),
then a fallback that returns `index.html` for client routes. An unmatched path whose first
segment is `api` answers 404, never the UI shell (`http/StaticRoutes.kt`).

Auth is a session cookie, `cwfgw_session`: HttpOnly, SameSite=Lax, Secure unless
`AUTH_COOKIE_SECURE=false` (local http), HMAC-signed with
`AUTH_SESSION_SECRET`, holding only the user id. The user is re-read on every request, so a role change or
deletion takes effect at once (`users/SessionAuth.kt`). Every data write, and the admin-only reads,
call `requireAdmin` (`users/AdminGate.kt`): 401 with no session, 403 for a signed-in non-admin, plus a WARN
`cwfgw4k.forbidden`.

Failed logins are throttled per submitted username and per client address (`users/LoginThrottle.kt`). Once
`LOGIN_THROTTLE_MAX_FAILURES` (5) have failed inside `LOGIN_THROTTLE_WINDOW_SECONDS` (900), the next attempt
gets 429 before its password is checked. Counts live in memory, per instance. A bad value refuses boot.

An admin account is seeded at boot from `AUTH_ADMIN_USERNAME` / `AUTH_ADMIN_PASSWORD` only when the users
table is empty. Setting one without the other, or a blank `AUTH_SESSION_SECRET`, refuses boot
(`config/ConfigViolation.kt`).

### Error responses

Domain code throws a `DomainError`; `http/ErrorHandling.kt` maps it to a status and a `{"error": "..."}` body.

| Error | Status |
|---|---|
| `Validation`, malformed body or parameter | 400 |
| `Unauthorized` | 401 |
| `Forbidden` | 403 |
| `NotFound` | 404 |
| unsupported content type | 415 |
| `Conflict` | 409; also a create that lost a unique-key race |
| `Refused` | 409, body `{"refusal": "<code>", "error": "..."}` |
| Postgres lock timeout (`55P03`) | 409 "another change is being saved here; try again", plus WARN `cwfgw4k.db.lock_timeout` |
| `Unprocessable` | 422 |
| `TooManyRequests` | 429 with `Retry-After`; raised by the login throttle |
| `BadGateway` (ESPN unreachable) | 502 |
| anything else | 500 |

A `Refused` carries a stable code the UI branches on: `tournament_out_of_order`, `tournament_start_date_changed`,
`tournament_not_linked`, `tournament_finalized`, `golfer_tombstoned`.

### JSON, IDs and parameters

- `appJson` (`http/AppJson.kt`) writes each key as its Kotlin property name, ignores unknown keys, and encodes
  defaults.
- Sealed types serialize with a `type` discriminator.
- IDs are value classes (`SeasonId`, `TournamentId`, ...). A path id that is not a UUID answers 400
  "invalid season id" and the like.
- Typed optional query parameters go through `optionalQueryParam` (`http/QueryParams.kt`): absent means
  absent, and a value that fails to parse answers 400 rather than being ignored. Free text such as the golfer
  `search` is read directly, and a blank value counts as absent.
- League money (payouts, rules, scores) is `BigDecimal` end to end, stored as `NUMERIC`. ESPN's purse and
  earnings figures are whole dollars in `bigint`.
- Tournament status is `upcoming`, `in_progress` or `completed` on the wire and in the database.

### Logging and compression

Each request logs one line, `cwfgw4k.request method= route= status= duration_ms=`. The route is normalized so
it groups: UUID segments become `:id`, numeric segments `:n`, a scorecard key `:key`, and anything under
`/assets/` collapses to `/assets/*` (`http/RequestLogging.kt`). Other structured lines share the `cwfgw4k.<area>` prefix
(`cwfgw4k.db.pool`, `cwfgw4k.cache`, `cwfgw4k.espn`).

Responses outside `/api` that are `text/*`, JavaScript or SVG are gzip/deflate-compressed above 1 KiB. API
responses are never compressed: they reflect request input next to the session cookie, which is the BREACH
precondition (`http/Compression.kt`).

## 4. Persistence

### Schema overview

Tables in schema `cwfgw4k`, as dumped in `db/schema.sql`:

| Table | Holds | Notable constraints |
|---|---|---|
| `leagues` | the league | |
| `seasons` | year, number, tie floor, side-bet amount | defaults: `tie_floor` 1, `side_bet_amount` 15, `max_teams` 10 |
| `season_rule_payouts` | payout per place | unique `(season_id, position)` |
| `season_rule_side_bet_rounds` | side-bet rounds | unique `(season_id, round)`; `round` within 1–8, the draft's rounds |
| `tournaments` | schedule, status, multiplier | `pga_tournament_id` unique; `status` one of `upcoming`, `in_progress`, `completed`, default `upcoming`; `payout_multiplier` `NUMERIC(6,4)` default 1 |
| `tournament_results` | one row per golfer per tournament, with the hole-by-hole scorecards ESPN sent | unique `(tournament_id, golfer_id)`; `scorecards` a JSONB array, default empty |
| `tournament_player_overrides` | ESPN competitor -> golfer | PK `(tournament_id, espn_competitor_id)`; a trigger refuses any link write naming a tombstoned golfer |
| `teams` | a season's teams | unique `(season_id, team_name)` |
| `team_rosters` | golfer on a team | unique `(team_id, golfer_id, acquired_at)` and `(team_id, draft_round)`; `draft_round` within 1–8, the draft's rounds; `ownership_pct` `NUMERIC(5,2)` above 0 and at most 100, default 100 |
| `golfers` | golfers; a tombstoned row (`tombstoned_at` set) keeps its history but no name match finds it | `pga_player_id` unique; `merged_into` -> `golfers`, only on a tombstone and never itself |
| `fantasy_scores` | a team's payout for a golfer in a tournament | unique `(season_id, team_id, tournament_id, golfer_id)` |
| `users` | accounts | `role` one of `admin`, `user`, default `user` |
| `cache`, `cache_generation` | response cache | `cache` is `UNLOGGED` |

Deleting a season cascades to its teams, rosters, tournaments, results and scores. Flyway migrates at boot.

### Transactor

`db/Transactor.kt` is the only way to a connection. It has three entry points, and the choice is a statement
about the block:

- **`read`** runs the block in one `REPEATABLE READ READ ONLY` transaction: every query sees one snapshot.
  Every report gather is one `read`, so a report never mixes two finalizes.
- **`update`** runs the block in one read-write transaction at the default isolation. It commits on return and
  rolls back on any throw. It sets `lock_timeout` to 5 s, longer than Postgres's 1 s `deadlock_timeout`, so a
  deadlock is detected before a waiter gives up; a timeout surfaces as the 409 above.
- **`get`** runs the block on one connection in auto-commit: no snapshot, and writes are not atomic. It exists
  for single-statement lookups.

Blocks are plain (non-suspending) functions. They run on `Dispatchers.IO.limitedParallelism(maxPoolSize)`,
so coroutines queue for a pool slot instead of parking threads inside Hikari. A block that takes 3 s or
more, queue wait included, logs WARN `cwfgw4k.db.slow_tx kind=<read|get|update>`. The Postgres driver bounds
connection setup at 10 s and a single read at 30 s, so a stuck socket fails fast instead of hanging until
Cloud Run's timeout (`db/Database.kt`). Pool occupancy logs every 30 s as `cwfgw4k.db.pool`.

Cloud Run throttles CPU between requests, and a connection opened then can stall its TLS handshake to Cloud SQL.
So nothing opens one off a request: the pool keeps no idle floor, closes a connection idle for 30 s, and sends
no keepalive pings, and a borrow validates a connection idle for over 500 ms. Pinned by `PoolConfigSpec`.

### WriteTransactionContext

Only `update` provides a `WriteTransactionContext` (`db/TransactionContext.kt`). Every repository write, and
every read that takes a row lock, declares it as a context parameter. Calling a write from inside `read` or
`get` is therefore a compile error, not a runtime surprise.

### Response cache

The report routes cache their responses in the `cache` table (`cache/RequestCache.kt`):

- The key is the deploy revision (`K_REVISION`) plus the request URI, so a deploy starts cold.
- Entries live `CACHE_DEFAULT_TTL_SECONDS` (300). A read skips an expired row, and an `/api/v1` request deletes them
  before its handler at most once per `CACHE_SWEEP_INTERVAL_SECONDS` (300), so an idle instance never sweeps
  (`cache/CacheSweep.kt`, pinned by `CacheSweepSpec` and `CacheSweepTrafficSpec`).
- Fills are single-flight per key: concurrent misses share one loader. A loader that fails stores nothing.
- Bodies are stored as `text`, so a hit answers the exact bytes its miss did (pinned by `CacheRepositorySpec`).
- `cache_generation` is a counter bumped on every clear. A fill that started before a clear and finishes after
  it stores nothing, so a stale report cannot outlive the write that invalidated it.

Pinned by `RequestCacheSpec`.

Invalidation is coarse on purpose. Any non-GET/HEAD/OPTIONS request under `/api/v1` by an admin clears the
whole cache, whether it succeeded or failed (`cache/ResponseCacheInvalidation.kt`). A failed clear logs WARN
`cwfgw4k.cache event=uncleared`. Pinned by `ResponseCacheInvalidationSpec`. An auto-finalize clears it too,
pinned by `AutoFinalizerSpec`.

Report routes skip the cache only when the request asks for `live=true` and the season has a live candidate
(see [Live overlay](#live-overlay)); otherwise the live and non-live forms are both cached. The season report, and
rankings and player rankings without a `through`, are never live, so they are served from the cache whatever `live`
says.

## 5. Transactional Invariants

Each of these runs in exactly one `tx.update`, so it lands whole or not at all:

- **Season create** writes the season row, its side-bet rounds (rounds 5–8 when the request carries no rules), and
  its payouts when the request carries rules (`SeasonRepository.kt`). A season created without rules reads back the
  defaults.
- **Finalize** checks ordering, imports ESPN results and computes every fantasy score. A scoring failure throws and
  rolls back the import with it (`TournamentOpsServiceFinalizeRollbackSpec`). The ESPN fetch happens *before* the
  transaction, so no connection is held across the network call.
- **Reset** checks no later tournament is completed, deletes the tournament's scores and results, and sets it
  back to `upcoming`.
- **Season clean-results** wipes every score and result in the season and returns every tournament to
  `upcoming`.
- **Roster confirm** creates every team, golfer and roster entry in the upload together (`AdminService.kt`).
- **Schedule confirm** creates every tournament the operator kept together. An entry already linked to the same
  ESPN event is skipped, so re-running the confirm is safe (`AdminServiceScheduleImportSpec`).
- **Player-override write** re-checks the tournament's link and status inside the same transaction as the
  write, so it cannot race a finalize (`TournamentLinkService.kt`).

A create that loses a race on a unique key gets a typed outcome, not a 500. `Transactor.updateOrOutraced`
(`db/OutracedWrites.kt`) turns a 23505 on the one constraint it names into a typed error and rethrows anything
else: 409 from roster and schedule confirm, a log line in the boot admin seed. The finalize
import creates golfers with `ON CONFLICT DO NOTHING` instead, since a 23505 would abort the finalize; its backfill,
an UPDATE, rolls back to a savepoint on that 23505 (`writeOrOutraced`).

## 6. State Machines

### Tournament status

```
            finalize (ESPN says completed)
 upcoming ───────────────────────────────▶ completed
    ▲                                          │
    └──────────── reset / clean-results ───────┘

 in_progress: settable only through PUT /tournaments/{id}
```

`tournaments/TournamentStatus.kt` defines the three values. No application code moves a tournament to
`in_progress`; only an admin's `PUT` sets it, and nothing requires it. "Is it live?" is decided by dates, not
by this status (see [Live overlay](#live-overlay)). For display, `GET /tournaments` reports an `upcoming` week
whose start date has arrived in US Eastern time as `in_progress`; the stored status, which every gate reads, is
unchanged.

**Finalize** (`TournamentOpsService.finalizeAndReport`):

1. Read the tournament. Fetch ESPN's scoreboard for its start date, outside any transaction. ESPN unreachable
   answers 502.
2. In one `update`, re-read the tournament under its season's lock and then its own, so a finalize or reset of
   any tournament in the season waits, and one deleted during the fetch answers 404. Refuse `tournament_finalized`
   if it is already `completed` (reset it first), `tournament_start_date_changed` if its start date moved during
   the fetch, and `tournament_out_of_order` if an earlier tournament in the season is still `upcoming` or
   `in_progress`.
3. Import results. A linked tournament imports only its own ESPN event (a no-op if the scoreboard lacks it). An
   unlinked one locks each tournament that a completed event on that scoreboard matches by ESPN id, then imports
   only into those in its own season that are not `completed` and that no `upcoming` or `in_progress` tournament
   precedes. The unlinked tournament itself stays unfinalized (step 4), so a match starting after it is skipped
   too. Every skip logs a WARN `cwfgw4k.finalize event=match-skipped`.
4. The tournament becomes `completed` only if ESPN marks the event completed; the import also syncs
   `is_team_event` (`EspnService.syncTournamentFromEventIn`).
5. Compute and upsert fantasy scores ([§7](#7-scoring-and-payouts)): first for each match an unlinked finalize
   imported into, since the import completed it and its own finalize would now refuse; then for the tournament
   itself, which no import writes results into when it is unlinked. Scoring takes no further season or tournament
   lock, and an error scoring any of them rolls back the whole finalize. Step 3's gates leave every match on the
   unlinked tournament's start date, and no tournament's scores read another's, so the order among them is free.
6. Answer `FinalizedTournament`: the tournament plus `importWarnings`, one
   `EspnImportWarnings` per tournament step 3 imported into, so `[]` means nothing was imported. A created golfer
   whose surname matches a rostered one, under the matcher's own `surnameKey`, is reported apart from other created
   golfers unless every such namesake has its own result in that event, since its results may belong to the pick.
   `surnameMatchedPartners` names the [team partners](#team-partners) ESPN did not identify and no manual link covers.

**Auto-finalize** (`tournaments/AutoFinalizer.kt`) runs the same steps when a live read sees ESPN report a linked
tournament completed and none earlier in the season is unfinalized. Under the lock it also refuses a tournament
that ESPN has not completed, or that is left to an admin: an unlinked one, or one reset with `auto_finalize=false`.
It runs beside the response, so it never delays or fails the page: a failure logs a WARN
`cwfgw4k.finalize event=auto-failed` or `event=auto-refused`, and the next live view asks again. Cloud Run
throttles the CPU between requests, so a finalize may only complete during a later one. Pinned by
`AutoFinalizeLiveReadSpec`, `AutoFinalizerSpec` and `LiveOverlayFinalizeRequestSpec`.

Every finalize stores its `importWarnings` on the tournaments they name, until a reset or clean-results.

**Reset** refuses when a later tournament in the season is completed, so results are always unwound newest
first. **Season clean-results** resets the whole season at once. Both take the same season lock first, as does an
admin `PUT` that changes a tournament's status or start date, so none of them lands between a finalize's order
check and its commit.

Pinned by `TournamentOpsServiceSpec`, `TournamentOpsServiceFinalizeRollbackSpec`,
`TournamentOpsServiceUnlinkedScoringSpec`, `TournamentOpsServiceResetSpec`, `TournamentFinalizeRaceSpec`,
`TournamentSiblingRaceSpec`, `TournamentSeasonLockRaceSpec` and `TournamentFinalizeImportWarningsSpec`.

## 7. Scoring and Payouts

Payouts are the app's most important behavior. The arithmetic is in `scoring/PayoutTable.kt`, a pure object
pinned by example and property tests in `PayoutTableSpec`. `scoring/ScoringService.kt` applies it per roster
entry inside finalize and persists `fantasy_scores`.

All amounts are dollars as `BigDecimal`. Payout divisions (tie averages, team-event halves, ownership shares)
round `HALF_UP` to four decimal places; a side-bet pool split rounds to cents.

### Rules and their defaults

A season's rules (`SeasonRules`, `seasons/SeasonModels.kt`) default to:

| Rule | Default |
|---|---|
| Payout by place, 1st–10th | $18, $12, $10, $8, $7, $6, $5, $4, $3, $2 |
| Tie floor | $1 |
| Side-bet rounds | 5, 6, 7, 8 |
| Side-bet amount | $15 |

The payout table's length is the number of paying places. An admin sets the rules when creating a season;
`GET /seasons/default-rules` returns these defaults to prefill the form.

### Per-golfer payout

1. **Place is the golfer's real finish across the whole field.** A rostered golfer finishing outside the paying
   places, or without a position, earns nothing (`ScoringService.scoreGolferForTeam`; `ScoringServiceSpec`
   "payout zone only"). An undrafted golfer still occupies his place, and his payout goes to no team.
2. **Ties average the places they span.** `numTied` golfers at position *p* share the mean of places
   *p* … *p*+`numTied`−1, counting places past the table as $0. T4 with three tied averages ($8+$7+$6)/3 = $7
   (`PayoutTable.tieSplitPayout`; spec: ties, tail tie).
3. **The tournament multiplier scales payouts and the floor.** Base payout and floor are both multiplied by the
   tournament's `payout_multiplier` (spec: multiplier; `ScoringServiceSpec` multiplier). By league convention
   an admin sets 2 on the four majors, The Players Championship and the Tour Championship; no code knows which
   events those are.
4. **Team events count pairs, not golfers.** ESPN lists both partners at the pair's position, so tied units are
   `numTied / 2` (at least 1), and each partner gets half the pair's payout (`PayoutTable.tiedUnits`; spec:
   team event cases).
5. **Shared ownership splits the payout.** A golfer owned by several teams pays each its `ownership_pct` of the
   base, rounded `HALF_UP` to four places, except the smallest stake, which takes what is left. The shares sum
   exactly to the base even when the percentages do not total 100, which nothing enforces. A golfer with a single
   owner pays that team the full base, whatever its percentage (`PayoutTable.splitOwnership`; spec:
   `splitOwnership` cases and property).
6. **The floor.** Any positive amount below `tie_floor × multiplier` is raised to it: a tie average, a team
   partner's half, or an ownership share. Zero stays zero. The floor is a guarantee, not a redistribution, so a
   floored split can pay out more than the base (spec: tail-tie floor, 4 × 25% of $2, floor on both owners).

### Weekly ledger

Each team's `topTens` is the sum of its golfers' payouts for the tournament. The league is zero-sum: every
team pays every other team's winnings, so

`weekly +/- = topTens × numTeams − totalPot`

where `totalPot` is all teams' payouts summed. Finalize computes this (`ScoringService.buildWeeklyResult`;
`ScoringServiceSpec` zero-sum example), but the ledger the report shows is recomputed from persisted scores
(`WeeklyReportService.buildReportTeamColumn`). There `topTens` sums the eight draft-round cells, one pick per
round, while `totalPot` sums every score, so the two agree only while each team has exactly one pick in each of
rounds 1–8. Roster confirm refuses any other roster (`AdminService.findRosterProblems`;
`AdminServiceConfirmRosterRoundsSpec`). The weekly report's standings order ranks teams by season total with sequential
ranks, equal totals still distinct (`ReportHelpersSpec`). The rankings response's `standings` place them competition
style instead, equal totals sharing a position (1, 2, 2, 4; `TeamStandingSpec`).

### Late-row side bets

For each side-bet round, every team's pick from that draft round races for the season
(`reports/ReportHelpers.kt`, `WeeklyReportService.buildSideBetPerRound`; `ReportHelpersSpec`,
`WeeklyReportServiceSpec`):

- A pick's score is the sum of its fantasy-score payouts over completed tournaments (through the selected
  tournament on a weekly report, up to `through` on rankings), plus the live tournaments in a live report. A
  team with two picks in one round races with only one of them.
- While every pick in the round is at $0 the bet has no outcome.
- The pick(s) at the maximum win; everyone else loses. Each loser pays the side-bet amount, so the pool is
  `amount × (numTeams − winners)`.
- Winners split the pool evenly; when it does not divide to the cent, the last winner by team id takes the
  remainder.
- Each round's entries, and the report's `sideBetStandings`, rank best first. A tie keeps the report's team
  order (team number, then name), as `weeklyStandings` does.
- A side-bet amount of 0, or an empty round list, turns the bets off for the season. A season created without
  rules gets rounds 5–8 written as rows; no rows reads back as no rounds.

### League history

`reports/LeagueHistory.kt` (`LeagueHistoryRoutesSpec`) sums the standings' own totals over a league's finished
seasons: those with every tournament completed, and at least one. The champion is the team with the most total cash;
a tie shares the title, and a season nobody won money in has none. Owners are matched by the exact `owner_name`, so a
name spelled two ways is two owners.

### Report assembly

Reports (`reports/WeeklyReportService.kt`) read persisted `fantasy_scores` of completed tournaments only, and
gather them in one `tx.read`; a live request on one tournament, or on rankings through one, adds the route's
live-candidate check, and its `tx.read` also reads the overlay's context, so the overlay folds onto the report's own
snapshot. The weekly grid shows eight draft rounds per team, and every golfer who finished in a fixed top
10 (independent of the payout table's length), drafted or not. Golfer history recomputes each finish's payout from
`tournament_results` at full ownership, which is what the golfer earned rather than what any one team took.

## 8. ESPN Integration

### Client and cache

`espn/EspnClient.kt` calls ESPN's public scoreboard and calendar at
`site.web.api.espn.com/apis/site/v2/sports/golf/pga/scoreboard`; `site.api.espn.com` answers this app with 403.
`CachingEspnClient` wraps it in a per-JVM Caffeine cache: entries live `ESPN_SCOREBOARD_CACHE_TTL_SECONDS` (60),
up to `ESPN_SCOREBOARD_CACHE_MAX_SIZE` (256). Concurrent misses share one request, and a failed request is
evicted rather than cached (`CachingEspnClientSpec`). Each load logs
`cwfgw4k.espn event=hit|miss|error endpoint=scoreboard|calendar`; a caller that joins an in-flight load logs
nothing.

### Parsing

- **Team entries.** A competitor with `type == "team"`, or a `/` in its name, becomes one row per partner,
  sharing a `pairKey` of `team:<id>`. The scoreboard names a team by its surnames alone, so each row then goes
  through [Team partners](#team-partners).
- **Positions.** Competitors are sorted by score to par, then ESPN's order. Equal scores share a position, and
  the next position skips past them, counting a pair as one. Once the event is completed a tie for the lead is
  broken by ESPN's order (the playoff result): the winner takes sole 1st and every other playoff entrant shares
  2nd, so a four-way playoff is 1, T2, T2, T2 and the next finisher is 5th. Ties below the lead stay shared. A competitor with no score sorts
  last, each in its own position.

Pinned by `EspnClientSpec`.

### Team partners

`espn/EspnPartnerLookup.kt` gives each partner row the athlete id and full name ESPN uses in individual events, from
ESPN's leaderboard at `site.web.api.espn.com/apis/site/v2/sports/golf/leaderboard?event=<id>`. One request returns
every team's roster. It runs inside the scoreboard load, so finalize, the live preview, the link editor and the athlete
pool read the same rows. Only the partners come from the leaderboard; scores, positions and status stay the
scoreboard's.

- **Cache.** An event's partners are cached in the JVM for a day, so a partner replaced before play is picked up. A
  team that ESPN adds or renames is looked up on the next scoreboard load.
- **Stale names.** The roster outranks the team name. ESPN reuses team ids, and in 2025 its scoreboard still showed an
  earlier pairing's name on 14 of the 80 teams, while the rosters matched the published results.
- **Failure.** The lookup never fails the scoreboard load, and gives up on an event after 3 seconds. A
  team it could not identify keeps the partners last known for it, or else its surname rows, which match by surname as
  before. The leaderboard is not asked again for 5 minutes, so a finalize in that time can still use surname rows after
  ESPN recovers. It says so in `surnameMatchedPartners`.
- **Manual links.** A partner's link is stored under its slot, `team:<id>:<n>`, in the order of the team's name,
  whether or not ESPN identified the partner. The roster is put in that order by surname. Two partners who share a
  surname keep the roster's order, and trade places when a link names the golfer the other slot matches by id or
  full name.
- **Mixed fields.** When only some teams were identified, a bare surname can't match a golfer the event already names
  elsewhere by id, full name or link.

Each lookup logs `cwfgw4k.espn event=partner-lookup teams=N missing=N duration_ms=N`, where `missing` counts the teams
that answer did not identify. Pinned by `EspnPartnerLookupSpec` and `EspnPartnerMatchingSpec`.

### Golfer matching

Import, finalize, the link editor and the live preview resolve each competitor to a golfer in this order
(`EspnService.kt`): a manual player override for the tournament; the ESPN player id; a unique normalized full-name
match; a unique surname match. A [team partner](#team-partners) ESPN did not identify has a surname alone, so it skips
the id and full-name steps, and a surname tie goes to the rostered golfer among the candidates.
A full-named competitor's name match is
credited only to an id-less row: a row holding another id is a namesake, so the competitor gets a golfer of its own
and the import logs `cwfgw4k.espn event=namesake-id-mismatch`. When several rows share the full name, the one id-less
golfer rostered this season is credited; with none, matching falls through to the surname; with several, or when two
competitors claim one id-less row under different ESPN ids, the competitor is scored to nobody and the import logs
`cwfgw4k.espn event=namesake-withheld` rather than create a twin. A full-named competitor's surname match is a guess:
it yields an id-less row any other competitor of the import credits, backfills or contests under another ESPN id, so
the guesser is a namesake and gets a golfer of its own, and two ids guessing one row are withheld; this holds across
an import's events, in any order. Across the events of one import, two competitors
still matching one id-less row under different ids are withheld the same way; one withheld in its own event is
credited the row another event wrote its id onto, and adds no id to that contest. One id ESPN lists twice, in one
event or two, is one athlete and no contest. The link editor and the live preview settle an unfinalized
tournament's event with the same-day events an unlinked finalize would import beside it (each linked to another
unfinalized tournament of the season starting that day), through the same function finalize uses; with no unlinked
unfinalized tournament that day, each linked one finalizes alone, and so is settled alone. Only import and
finalize write:
they backfill the competitor's ESPN id onto an id-less row its full name matched (never one credited by override,
by surname or to a partner ESPN did not identify) and create a golfer for a competitor that matches nothing.
Every event of an import is matched
first, then all their backfills and creates go through `findOrCreateAll` (`golfers/PgaPlayerIdClaim.kt`), one write
per ESPN id in ESPN-id order, which a roster confirm writes through too. Before the first write it locks, in
golfer-id order, each backfilled row as its UPDATE will and each existing row the caller's result or roster rows
will reference, so neither those key-share locks nor two ids' backfills of one row can deadlock an import against a
confirm. A backfill that meets an uncommitted insert of its id waits for it, and on its commit falls back to that
holder under a savepoint (`writeOrOutraced` in `db/OutracedWrites.kt`) instead of failing on the 23505. Names are
compared normalized for case, accents and hyphens, on the "first last"
concatenation rather than the stored columns; the surname is its last word, kept whole if hyphenated and past a
"Jr"/"III" suffix (`golfers/GolferMatching.kt`, which roster upload shares). A new golfer's name is split at its
last space, and a single word is stored as the last name. Overrides are managed per tournament through the tournament-link routes and are refused once the
tournament is finalized, or when they name a tombstone. An admin's create-and-link shares that split but refuses a
single word, as its form always did.

### Live overlay

A tournament is a **live candidate** when it is not completed and its start date is no later than three days after
today in `America/New_York`, so an unfinalized tournament that started earlier stays a candidate
(`tournaments/TournamentPredicates.kt`; `TournamentPredicatesSpec`). The window shows the field and tee times from
the Monday before a Thursday start.

When a report is requested with `live=true`, `reports/LiveOverlayService.kt` fetches each candidate's
leaderboard, scores it with the same payout rules, and overlays the result on the persisted report. The read writes
nothing, but asks for an [auto-finalize](#tournament-status) of a finished event. A candidate previews only the
ESPN event whose id is its `pga_tournament_id`, the rule finalize
imports by (`findLinkedEvent` in `espn/EspnService.kt`), so an unlinked or stale-id tournament previews nothing
until it is linked. The preview pays a team event by ESPN's flag, which finalize's import writes over the row.
It matches the event's competitors beside its same-day siblings (see [Golfer matching](#golfer-matching)), so a
guess a sibling's full name claims is paid to nobody, as an unlinked finalize importing both scores it.
Only competitors with a round score recorded are placed, tied and paid; the rest have no projected finish and
are listed after them with no position or score. An event nobody has teed off pays nothing and leaves `live` unset,
but the weekly report still shows its field as the leaderboard and sets `awaitingTeeOff`, even before ESPN lists
a field; the UI shows the pre-start phase on that flag alone. Finalize imports the whole field either way.
Before tee-off and while live, each team cell sets `inField` when the selected event credits its golfer and ESPN
lists him active or unknown; a cut, withdrawn or disqualified one drops out. The mark carries no money, so the
UI lists who is playing before anyone is paid. A prior tournament's preview never marks a cell, and a persisted
report leaves every cell unmarked.
Only a view of one tournament is overlaid: its weekly report, or rankings and player rankings `through` it.
Rankings gain a column per live candidate up to that tournament; player rankings fold in the live payouts. The
All Tournaments rollups (the season report, and rankings without a `through`) count finalized results alone and
never ask ESPN (CWF-215). A completed tournament selected in the weekly report is never overlaid.
Each of the three responses carries `liveEligible`, whether a `live=true` request for that selection would
overlay, decided by the same candidate check the overlay runs; the UI offers its live toggle on that flag alone.
While the overlay is on, the UI refetches it every minute in a visible tab (`useLiveOverlayQuery`), matching the
scoreboard cache's TTL. Late Row Bets reads the weekly report through the same hook. When a refetch reorders rows,
they glide to their new place; a new selection, filter or round redraws them instead, and reduced motion moves them
without gliding.
`live` is true only when an overlay contributed; an ESPN outage, an event nobody has teed off, or a selection with
no candidate leaves it unset (`false` on player rankings).

**Fallback.** If ESPN does not answer, answers non-200, or answers 200 with a body that does not parse, the
overlay logs a WARN and skips that candidate, so a full outage returns the persisted report unchanged
(`LiveReportEspnOutageSpec`, `CompletedTournamentLiveGuardSpec`). The client reports an unparseable 200 as its
own failure, `MalformedBody`, and never caches it (`EspnClientSpec`). A route that needs the scoreboard answers it
with a 502 as it does an outage (`EspnOutageRoutesSpec`). Finalize is one: it refuses before opening its write
transaction, so nothing is imported (`TournamentOpsServiceSpec`).

## 9. HTTP API Surface

Paths are relative to `/api/v1` unless they start with `/debug`. **Public** needs no session; **Session**
needs any signed-in user; **Admin** needs the admin role (401 without a session, 403 without the role).
Request and response shapes are the `@Serializable` types in each package's `*Routes.kt` and `*Models.kt`.

| Method | Path | Purpose | Auth |
|---|---|---|---|
| POST | `/auth/login` | Check credentials, set the session cookie, return the user; throttled (429) | Public |
| POST | `/auth/logout` | Clear the session cookie (204) | Public |
| GET | `/auth/me` | The signed-in user | Session |
| GET | `/health` | Database probe: 200 ok or 500 degraded | Public |
| GET | `/leagues` | List leagues | Public |
| POST | `/leagues` | Create a league | Admin |
| GET | `/golfers` | List golfers an admin may link (tombstones left out), optional `search` | Public |
| GET | `/seasons` | List seasons, optional `league_id`, `year` | Public |
| GET | `/seasons/{id}/rules` | A season's rules | Public |
| GET | `/seasons/default-rules` | Default rules to prefill season create | Admin |
| POST | `/seasons` | Create a season and its rules | Admin |
| DELETE | `/seasons/{id}` | Delete a season and everything under it | Admin |
| POST | `/seasons/{id}/clean-results` | Wipe the season's results and scores, reset its tournaments | Admin |
| GET | `/seasons/{id}/rosters` | Teams with their rosters | Public |
| GET | `/tournaments` | List tournaments, optional `season_id`; a started, unfinalized week reads `in_progress` | Public |
| GET | `/tournaments/current` | The tournament a season's pages open on: earliest unfinalized, else latest; `season_id` required | Public |
| GET | `/tournaments/resettable` | The completed tournaments reset accepts: none completed after them; `season_id` required | Admin |
| GET | `/tournaments/import-warnings` | The stored import warnings of the season's completed tournaments, newest first; `season_id` required | Admin |
| PUT | `/tournaments/{id}` | Edit a tournament (name, dates, multiplier, status, ...) | Admin |
| POST | `/tournaments/{id}/finalize` | Import ESPN results and compute scores | Admin |
| POST | `/tournaments/{id}/reset` | Delete results and scores, back to upcoming; `auto_finalize=false` leaves finalizing to an admin | Admin |
| POST | `/admin/seasons/{id}/upload/preview` | Match a schedule against ESPN's calendar; writes nothing | Admin |
| POST | `/admin/seasons/{id}/upload/confirm` | Create the previewed tournaments | Admin |
| POST | `/admin/roster/preview` | Parse a plain-text roster and match golfers; writes nothing | Admin |
| POST | `/admin/roster/confirm` | Create the season's teams and rosters | Admin |
| GET | `/admin/data-health` | Golfer rows that score wrongly: rostered twins, rostered without an ESPN id, blank first names | Admin |
| GET | `/admin/tournaments/{id}/competitors` | ESPN competitors for a linked tournament, to pick overrides from | Admin |
| POST | `/admin/tournaments/{id}/player-overrides` | Pin an ESPN competitor to a golfer | Admin |
| POST | `/admin/tournaments/{id}/player-overrides/new-golfer` | Create a golfer from a full name and pin the competitor to it, in one transaction | Admin |
| DELETE | `/admin/tournaments/{id}/player-overrides/{espnCompetitorId}` | Remove an override | Admin |
| GET | `/seasons/{id}/report` | Season weekly report, finalized results only | Public |
| GET | `/seasons/{id}/report/{tournamentId}` | Weekly report for one tournament, optional `live` | Public |
| GET | `/seasons/{id}/report/{tournamentId}/scorecards/{scorecardKey}` | One leaderboard row's hole-by-hole scorecards, `live` as the report was read | Public |
| GET | `/seasons/{id}/rankings` | Team standings by tournament, optional `through`, `live` with `through` | Public |
| GET | `/seasons/{id}/player-rankings` | Golfer earnings across the season, optional `through`, `live` with `through` | Public |
| GET | `/seasons/{id}/golfer/{golferId}/history` | One golfer's finishes and earnings in the season | Public |
| GET | `/leagues/{leagueId}/history` | Finished seasons' final standings and champions, and each owner's all-time money | Public |
| GET | `/debug/threads` | JVM thread dump; mounted only when `DEBUG_ENDPOINTS_ENABLED` | Public |

The table is generated from the `get`/`post`/`put`/`delete` calls in `src/main/**/*Routes.kt` (36 under
`/api/v1`, plus `/debug/threads`). A route change updates this table in the same PR.

## 10. Package Layout

```
src/main/kotlin/com/cwfgw/
├─ Main.kt, App.kt, AppServices.kt   boot, plugin install, route wiring, service construction
├─ config/          typed config from application.yaml; boot refuses on violations
├─ db/              Transactor, transaction contexts, Hikari/Flyway setup
├─ http/            JSON, error mapping, query params, request logging, compression, static UI
├─ result/          Result type for expected failures
├─ serialization/   shared serializers (BigDecimal, dates, UUID)
├─ cache/           response cache, invalidation, per-request expiry sweep
├─ users/           auth routes, session, admin gate, admin seeding
├─ leagues/  seasons/  golfers/  teams/  tournaments/   domain CRUD and season/tournament ops
├─ tournamentLinks/ ESPN competitor list and player overrides
├─ espn/            ESPN client, cache, parsing, import
├─ scoring/         payout math and finalize-time scoring
├─ reports/         report assembly, live overlay, report routes
├─ admin/           schedule and roster upload flows
├─ datahealth/      admin read of golfer rows that score wrongly
├─ health/  logging/  debug/   probes, logging setup, thread dump
└─ seed/            dev-only data seeder, its own entry point (`SeedMain`)
```

Each domain package follows one shape: `*Models.kt` (types and DTOs), `*Repository.kt` (jOOQ),
`*Service.kt` (rules and transactions), `*Routes.kt` (HTTP). Services open transactions; repositories take a
transaction context and never open one. Ops on a season or tournament live beside them in `*OpsService.kt`.

Each package's services are built by its `*Support.from(...)` (`SeasonsSupport`, `EspnSupport`, ...), and
`AppServices.from` composes them all. `Main.buildServices` (also used by `SeedMain`) and the route-spec
`ApiFixture` both call `AppServices.from`, passing only leaves: repositories, the ESPN client, one transactor (the
fixture may give the report services a second), the health probe, and the cache, throttle and auth settings.
Neither constructs a service, so a new dependency is wired once.

`src/main/resources/db/migration` holds the Flyway migrations. `detekt-rules/` is the repo's custom detekt
rule set. The UI lives in `ui/src`, with one folder per screen under `features/` (`admin`, `auth`,
`history`, `lateRowBets`, `leagues`, `myTeam`, `playerRankings`, `rankings`, `rosters`, `rules`, `scoreboard`,
`weeklyReport`) and shared code in `shared/`.

## 11. Deployment

- **Gate.** `.github/workflows/check.yml` runs `./gradlew check --rerun-tasks` on pull requests and pushes to
  `main`, through the reusable Gradle workflow in `pcold/actions`. `main` requires the `gradle check` job, which
  passes only if that run and the scripts' own tests did. It skips the Gradle run, still reporting success, for a
  pull request whose every changed file is a `.md`, and for a push to `main` whose exact tree an earlier run passed
  the gate on, with that tree at its head.
- **Secret scan.** `.github/workflows/secret-scan.yml` runs on pull requests. It fails if gitleaks finds a
  credential in git history reachable from the pull request, including a credential added and then removed in
  that pull request. It is not a required status check.
- **Dependency review.** `.github/workflows/dependency-review.yml` runs on pull requests. It fails when the diff
  introduces a dependency, of any scope, with a known vulnerability rated moderate or higher. It is not a
  required status check; `main` still requires only `gradle check`.
- **Deploy.** `.github/workflows/deploy.yml` starts when Check succeeds on a push to `main`, or by manual
  dispatch with a sha. The job runs in the `production` environment, which holds it for a required reviewer's
  approval. It authenticates with Workload Identity Federation, builds the fat jar, pushes the image to
  Artifact Registry in `us-west1` tagged with the sha and `latest`, deploys Cloud Run service `cwfgw4k`, and
  curls `/api/v1/health`. A started deploy always finishes; a newer run replaces one still waiting in the queue.
- **Runtime.** Cloud Run, 1 GiB and 2 CPU, 20 concurrent requests per instance, 0 to 6 instances, 90 s
  request timeout. The JVM heap is capped at 512 MiB in the image.
- **Database.** Cloud SQL Postgres instance `cwfgw4k-prod`, reached through the Cloud SQL socket factory.
  Each instance runs a pool of up to 15, so 6 instances stay under the instance's 100 connections, and an
  idle instance's pool empties to 0 (see [Transactor](#transactor)).
- **Secrets.** `DB_PASSWORD`, `AUTH_SESSION_SECRET` and `AUTH_ADMIN_PASSWORD` come from Secret Manager.
- **Setup.** `deploy/setup.sh` and `deploy/setup-github-deploy.sh` record the one-time GCP and GitHub setup.

## 12. Open Questions

- **A team with no pick in a side-bet round (CWF-83).** The persisted report and rankings leave such a team out of
  that round's race, yet the pool counts it among the losers, so the round pays out a stake nobody paid. The
  live overlay instead races it at $0 and charges it, so the two views disagree.
