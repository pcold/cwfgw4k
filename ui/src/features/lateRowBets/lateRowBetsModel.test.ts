import { describe, expect, it } from 'vitest';
import type { ReportTeamColumn, WeeklyReport } from '@/shared/api/types';
import { makeWonLostTotals } from '@/shared/test/fixtures';
import { lateRowBetTeamTotals } from './lateRowBetsModel';

function team(overrides: Partial<ReportTeamColumn> = {}): ReportTeamColumn {
  return {
    teamId: 't-1',
    teamName: 'Aces',
    cells: [],
    topTenEarnings: 0,
    weeklyTotal: 0,
    previous: 0,
    subtotal: 0,
    topTenCount: 0,
    topTenMoney: 0,
    sideBets: 0,
    totalCash: 0,
    ...overrides,
  };
}

function baseReport(): WeeklyReport {
  return {
    scope: 'season',
    tournament: {
      name: null,
      startDate: null,
      endDate: null,
      status: null,
      payoutMultiplier: 1,
      week: null,
    },
    teams: [],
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
    weeklyStandings: [],
    sideBetStandings: [],
  };
}

describe('lateRowBetTeamTotals', () => {
  const teams = [
    team({ teamId: 't-1', teamName: 'Aces', sideBets: -30 }),
    team({ teamId: 't-2', teamName: 'Birdies', sideBets: 60 }),
    team({ teamId: 't-3', teamName: 'Eagles', sideBets: 0 }),
  ];

  it("lays the totals out in the server's side-bet standings", () => {
    const report: WeeklyReport = { ...baseReport(), teams, sideBetStandings: ['t-2', 't-3', 't-1'] };
    expect(lateRowBetTeamTotals(report)).toEqual([
      { teamId: 't-2', teamName: 'Birdies', sideBets: 60 },
      { teamId: 't-3', teamName: 'Eagles', sideBets: 0 },
      { teamId: 't-1', teamName: 'Aces', sideBets: -30 },
    ]);
  });

  it('keeps the standings order it is sent, even against their sideBets', () => {
    const report: WeeklyReport = { ...baseReport(), teams, sideBetStandings: ['t-1', 't-3', 't-2'] };
    expect(lateRowBetTeamTotals(report).map((t) => t.teamName)).toEqual(['Aces', 'Eagles', 'Birdies']);
  });

  it('skips a standings id the teams list does not carry', () => {
    const report: WeeklyReport = { ...baseReport(), teams, sideBetStandings: ['t-2', 't-9', 't-3', 't-1'] };
    expect(lateRowBetTeamTotals(report).map((t) => t.teamId)).toEqual(['t-2', 't-3', 't-1']);
  });
});
