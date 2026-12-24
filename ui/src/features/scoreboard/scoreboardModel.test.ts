import { describe, expect, it } from 'vitest';
import type {
  EventZone,
  ReportCell,
  ReportTeamColumn,
  ReportTournamentInfo,
  RoundProgress,
  WeeklyReport,
} from '@/shared/api/types';
import { nth } from '@/shared/test/nth';
import { makeLeaderboardEntry, makeWonLostTotals } from '@/shared/test/fixtures';
import {
  formatScoreToPar,
  formatThru,
  hasPlayerOn,
  hasUndraftedPlayer,
  leaderboardRoundLine,
  leaderboardTeamChips,
  leaderboardTeamNames,
  playerNames,
  playingLabel,
  scoreboardPhase,
  scoreboardSubtitle,
  scoreboardTeams,
  thruLine,
} from './scoreboardModel';

function row(overrides: Partial<ReportCell> = {}): ReportCell {
  return {
    round: 1,
    golferName: 'Scottie Scheffler',
    golferId: 'g-1',
    positionStr: 'T1',
    finish: { position: 1, tied: true },
    earnings: 100,
    ownershipPct: 100,
    seasonEarnings: 100,
    seasonTopTens: 1,
    inField: false,
    ...overrides,
  };
}

function teamColumn(overrides: Partial<ReportTeamColumn> = {}): ReportTeamColumn {
  return {
    teamId: 't-1',
    teamName: 'Aces',
    cells: [row()],
    topTenEarnings: 1,
    weeklyTotal: 18,
    previous: 0,
    subtotal: 18,
    topTenCount: 1,
    topTenMoney: 18,
    sideBets: 0,
    totalCash: 18,
    ...overrides,
  };
}

function report(overrides: Partial<WeeklyReport> = {}): WeeklyReport {
  const teams = overrides.teams ?? [];
  return {
    scope: 'tournament',
    tournament: {
      name: 'Sample Open',
      startDate: '2026-03-01',
      endDate: '2026-03-04',
      status: 'completed',
      payoutMultiplier: 1,
      week: '9',
    },
    teams,
    undraftedTopTens: [],
    sideBetRules: null,
    sideBetDetail: [],
    standingsOrder: [],
    live: false,
    liveEligible: false,
    awaitingTeeOff: false,
    finalizable: false,
    liveLeaderboard: [],
    cashTotals: makeWonLostTotals(),
    sideBetTotals: makeWonLostTotals(),
    weeklyTotals: makeWonLostTotals(),
    weeklyStandings: teams.map((team) => team.teamId),
    sideBetStandings: teams.map((team) => team.teamId),
    ...overrides,
  };
}

describe('scoreboardTeams', () => {
  it('uses per-tournament top-10 earnings, not cumulative season earnings', () => {
    const teams = scoreboardTeams(
      report({
        teams: [
          teamColumn({
            teamId: 't-1',
            teamName: 'Aces',
            topTenEarnings: 42,
            topTenMoney: 999,
          }),
        ],
      }),
    );
    expect(nth(teams, 0).topTenEarnings).toBe(42);
  });

  it("lays the teams out in the server's weekly standings, even against their weeklyTotal", () => {
    const teams = scoreboardTeams(
      report({
        teams: [
          teamColumn({ teamId: 't-1', teamName: 'Aces', weeklyTotal: 10 }),
          teamColumn({ teamId: 't-2', teamName: 'Birdies', weeklyTotal: 25 }),
          teamColumn({ teamId: 't-3', teamName: 'Cuts', weeklyTotal: -5 }),
        ],
        weeklyStandings: ['t-3', 't-1', 't-2'],
      }),
    );
    expect(teams.map((t) => t.teamName)).toEqual(['Cuts', 'Aces', 'Birdies']);
  });

  it('includes only rows with positive earnings in golferScores', () => {
    const teams = scoreboardTeams(
      report({
        teams: [
          teamColumn({
            cells: [
              row({ golferName: 'Alpha', earnings: 50 }),
              row({ golferName: 'Beta', earnings: 0 }),
              row({ golferName: 'Gamma', earnings: 12 }),
            ],
          }),
        ],
      }),
    );
    const golfers = nth(teams, 0).golferScores.map((g) => g.golferName);
    expect(golfers).toEqual(['Alpha', 'Gamma']);
  });

  it('leaves a paid cell with no golfer out of golferScores', () => {
    const teams = scoreboardTeams(
      report({ teams: [teamColumn({ cells: [row({ golferName: null, earnings: 50 })] })] }),
    );
    expect(nth(teams, 0).golferScores).toEqual([]);
  });

  it('carries a tied finish through as its position and tie flag', () => {
    const teams = scoreboardTeams(
      report({
        teams: [teamColumn({ cells: [row({ positionStr: 'T5', finish: { position: 5, tied: true } })] })],
      }),
    );
    const golfer = nth(nth(teams, 0).golferScores, 0);
    expect(golfer.position).toBe(5);
    expect(golfer.tied).toBe(true);
  });

  it('carries a solo finish through as not tied', () => {
    const teams = scoreboardTeams(
      report({
        teams: [teamColumn({ cells: [row({ positionStr: '1', finish: { position: 1, tied: false } })] })],
      }),
    );
    const golfer = nth(nth(teams, 0).golferScores, 0);
    expect(golfer.position).toBe(1);
    expect(golfer.tied).toBe(false);
  });
});

describe('fieldGolfers', () => {
  it('lists the cells the server marked in the field, in cell order, paid or not', () => {
    const teams = scoreboardTeams(
      report({
        teams: [
          teamColumn({
            cells: [
              row({ round: 1, golferId: 'g-1', golferName: 'Alpha', inField: true, earnings: 0 }),
              row({ round: 2, golferId: 'g-2', golferName: 'Beta', inField: false, earnings: 0 }),
              row({ round: 3, golferId: 'g-3', golferName: 'Gamma', inField: true, earnings: 12 }),
            ],
          }),
        ],
      }),
    );
    expect(nth(teams, 0).fieldGolfers).toEqual([
      { golferId: 'g-1', golferName: 'Alpha' },
      { golferId: 'g-3', golferName: 'Gamma' },
    ]);
  });

  it('leaves an in-field cell with no golfer out', () => {
    const teams = scoreboardTeams(
      report({ teams: [teamColumn({ cells: [row({ golferId: null, golferName: null, inField: true })] })] }),
    );
    expect(nth(teams, 0).fieldGolfers).toEqual([]);
  });

  it('counts the golfers in the field, none included', () => {
    const teams = scoreboardTeams(
      report({
        teams: [
          teamColumn({
            teamId: 't-1',
            cells: [row({ inField: true }), row({ round: 2, golferId: 'g-2', inField: true })],
          }),
          teamColumn({ teamId: 't-2', cells: [row({ inField: false })] }),
        ],
        weeklyStandings: ['t-1', 't-2'],
      }),
    );
    expect(teams.map(playingLabel)).toEqual(['2 playing', '0 playing']);
  });
});

describe('leaderboard labels', () => {
  const pair = makeLeaderboardEntry({
    players: [
      { name: 'McIlroy', teamNames: [] },
      { name: 'Lowry', teamNames: ['PAYRAY'] },
    ],
  });

  it('prints a lone player by name and a pair slash-joined in player order', () => {
    expect(playerNames(makeLeaderboardEntry({ players: [{ name: 'Solo', teamNames: [] }] }))).toBe('Solo');
    expect(playerNames(pair)).toBe('McIlroy / Lowry');
  });

  it('gives each partner its own chips in player order, an undrafted one an undrafted chip', () => {
    expect(leaderboardTeamChips(pair)).toEqual([
      { kind: 'undrafted', key: 'McIlroy:undrafted' },
      { kind: 'team', key: 'Lowry:PAYRAY', teamName: 'PAYRAY' },
    ]);
  });

  it('gives a golfer split across teams one chip per team', () => {
    const split = makeLeaderboardEntry({ players: [{ name: 'Rahm', teamNames: ['Aces', 'Birdies'] }] });
    expect(leaderboardTeamChips(split)).toEqual([
      { kind: 'team', key: 'Rahm:Aces', teamName: 'Aces' },
      { kind: 'team', key: 'Rahm:Birdies', teamName: 'Birdies' },
    ]);
  });
});

describe('leaderboard team filter', () => {
  const pair = makeLeaderboardEntry({
    players: [
      { name: 'McIlroy', teamNames: ['ROSEH2O'] },
      { name: 'Lowry', teamNames: ['PAYRAY', 'Aces'] },
    ],
  });
  const undrafted = makeLeaderboardEntry({ players: [{ name: 'Scheffler', teamNames: [] }] });

  it('lists each team on the leaderboard once, alphabetically', () => {
    const again = makeLeaderboardEntry({ players: [{ name: 'Rahm', teamNames: ['Aces'] }] });
    expect(leaderboardTeamNames([pair, undrafted, again])).toEqual(['Aces', 'PAYRAY', 'ROSEH2O']);
  });

  it('matches a row to a team that rosters either partner', () => {
    expect(hasPlayerOn(pair, 'PAYRAY')).toBe(true);
    expect(hasPlayerOn(pair, 'ROSEH2O')).toBe(true);
    expect(hasPlayerOn(pair, 'Birdies')).toBe(false);
  });

  it('matches a team by its whole name, however the name is spelled', () => {
    const awkward = makeLeaderboardEntry({ players: [{ name: 'Rahm', teamNames: ['undrafted / Aces'] }] });
    expect(hasPlayerOn(awkward, 'Aces')).toBe(false);
    expect(hasUndraftedPlayer(awkward)).toBe(false);
    expect(leaderboardTeamNames([awkward])).toEqual(['undrafted / Aces']);
  });

  it('counts a row undrafted when any partner has no team', () => {
    const half = makeLeaderboardEntry({
      players: [
        { name: 'McIlroy', teamNames: [] },
        { name: 'Lowry', teamNames: ['PAYRAY'] },
      ],
    });
    expect(hasUndraftedPlayer(half)).toBe(true);
    expect(hasUndraftedPlayer(undrafted)).toBe(true);
    expect(hasUndraftedPlayer(pair)).toBe(false);
  });
});

describe('formatScoreToPar', () => {
  it('formats null as em dash', () => {
    expect(formatScoreToPar(null)).toBe('—');
  });
  it('formats zero as E', () => {
    expect(formatScoreToPar(0)).toBe('E');
  });
  it('prefixes positive values with +', () => {
    expect(formatScoreToPar(5)).toBe('+5');
  });
  it('passes negative values through', () => {
    expect(formatScoreToPar(-7)).toBe('-7');
  });
});

describe('leaderboardRoundLine', () => {
  it('is null for a competitor yet to tee off, with no rounds and no total', () => {
    expect(leaderboardRoundLine(makeLeaderboardEntry({ roundScores: [], totalStrokes: null }))).toBeNull();
  });
  it('lists the rounds played so far, in order, then the total', () => {
    expect(leaderboardRoundLine(makeLeaderboardEntry({ roundScores: [68, 70], totalStrokes: 138 }))).toBe(
      'R1 68 · R2 70 · Tot 138',
    );
  });
  it('lists all four rounds and the total', () => {
    expect(leaderboardRoundLine(makeLeaderboardEntry({ roundScores: [64, 68, 70, 66], totalStrokes: 268 }))).toBe(
      'R1 64 · R2 68 · R3 70 · R4 66 · Tot 268',
    );
  });
  it('leaves Tot off when the server sent no total', () => {
    expect(leaderboardRoundLine(makeLeaderboardEntry({ roundScores: [71], totalStrokes: null }))).toBe('R1 71');
  });
});

describe('scoreboardPhase', () => {
  const inProgress = { ...report().tournament, status: 'in_progress' } as const;
  const unplaced = makeLeaderboardEntry({ position: null, scoreToPar: null });

  it('is finalized for a completed tournament, whatever the server says of tee-off', () => {
    expect(scoreboardPhase(report({ awaitingTeeOff: true }))).toBe('finalized');
  });
  it('is pre-start when the server says it is awaiting tee-off, with or without a field', () => {
    const awaiting = { tournament: inProgress, awaitingTeeOff: true };
    expect(scoreboardPhase(report(awaiting))).toBe('preStart');
    expect(scoreboardPhase(report({ ...awaiting, liveLeaderboard: [unplaced] }))).toBe('preStart');
  });
  it('is live unless the server says it is awaiting tee-off, even with nobody placed', () => {
    expect(scoreboardPhase(report({ tournament: inProgress, liveLeaderboard: [unplaced, unplaced] }))).toBe('live');
  });
});

describe('scoreboardSubtitle', () => {
  const tournament: ReportTournamentInfo = {
    name: 'Sample Open',
    startDate: '2026-03-01',
    endDate: '2026-03-04',
    status: 'completed',
    payoutMultiplier: 1,
    week: '9',
  };

  it('names the tournament and its week', () => {
    expect(scoreboardSubtitle(tournament)).toBe('Sample Open · Week 9');
  });
  it('adds the payout multiplier when it is not one', () => {
    expect(scoreboardSubtitle({ ...tournament, payoutMultiplier: 2 })).toBe('Sample Open · Week 9 · 2x payouts');
  });
  it('names a payout multiplier below one, since it changes the money as much as one above', () => {
    expect(scoreboardSubtitle({ ...tournament, payoutMultiplier: 0.5 })).toBe('Sample Open · Week 9 · 0.5x payouts');
  });
  it('leaves out a missing name and marks a missing week', () => {
    expect(scoreboardSubtitle({ ...tournament, name: null, week: null })).toBe('Week ?');
  });
});

describe('formatThru', () => {
  function teeTimeAt(teeTime: string, zone: EventZone): string {
    return formatThru({ type: 'not_started', teeTime, zone });
  }

  it("prints a tee time in the event's own zone, under that zone's short label", () => {
    expect(teeTimeAt('2026-02-12T16:42:00Z', 'America/Los_Angeles')).toMatch(/^8:42\sAM PT$/);
    expect(teeTimeAt('2026-03-12T11:10:00Z', 'America/New_York')).toMatch(/^7:10\sAM ET$/);
    expect(teeTimeAt('2026-07-16T05:35:00Z', 'Europe/London')).toMatch(/^6:35\sAM BST$/);
    expect(teeTimeAt('2026-10-08T00:15:00Z', 'Asia/Tokyo')).toMatch(/^9:15\sAM JST$/);
  });

  it('keeps the label through daylight saving where the US moves its clocks, and the hour where Phoenix does not', () => {
    expect(teeTimeAt('2026-06-18T14:42:00Z', 'America/Los_Angeles')).toMatch(/^7:42\sAM PT$/);
    expect(teeTimeAt('2026-06-18T14:42:00Z', 'America/Phoenix')).toMatch(/^7:42\sAM MST$/);
  });

  it('prints the holes played during a round, F after it, and a dash with no round to read', () => {
    expect(formatThru({ type: 'playing', holesPlayed: 7 })).toBe('7');
    expect(formatThru({ type: 'finished' })).toBe('F');
    expect(formatThru(null)).toBe('—');
  });

  it('shows a dash for a state a newer server sends that this build does not know', () => {
    const finished: RoundProgress = { type: 'finished' };
    const fromNewerServer: RoundProgress = Object.assign(finished, { type: 'suspended' });

    expect(formatThru(fromNewerServer)).toBe('—');
  });
});

describe('thruLine', () => {
  it('says what a count is, leaves a tee time and F alone, and is absent with no round to read', () => {
    expect(thruLine({ type: 'playing', holesPlayed: 7 })).toBe('Thru 7');
    expect(thruLine({ type: 'finished' })).toBe('F');
    expect(thruLine({ type: 'not_started', teeTime: '2026-02-12T16:42:00Z', zone: 'America/Los_Angeles' })).toMatch(
      /^8:42\sAM PT$/,
    );
    expect(thruLine(null)).toBeNull();
  });
});
