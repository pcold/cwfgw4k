import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { screen, waitFor, waitForElementToBeRemoved, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { useQuery } from '@tanstack/react-query';
import { api } from '@/shared/api/client';
import { queryKeys } from '@/shared/api/queryKeys';
import OpenQuery from '@/shared/test/OpenQuery';
import { nth } from '@/shared/test/nth';
import { pageTitleRow } from '@/shared/test/pageTitleRow';
import { renderWithProviders } from '@/shared/test/renderWithProviders';
import { makeLeaderboardEntry, makeRoundScorecard, makeWonLostTotals } from '@/shared/test/fixtures';
import type {
  EspnImportWarnings,
  FinalizedTournament,
  Golfer,
  League,
  RosterTeam,
  Season,
  Tournament,
  WeeklyReport,
} from '@/shared/api/types';
import { useAuth } from '@/features/auth/AuthContext';
import { TAP_TARGET_CLASS } from '@/shared/components/formControls';
import ScoreboardPage from './ScoreboardPage';

const leaguesMock = vi.fn<typeof api.leagues>();
const seasonsMock = vi.fn<typeof api.seasons>();
const seasonReportMock = vi.fn<typeof api.seasonReport>();
const tournamentsMock = vi.fn<typeof api.tournaments>();
const currentTournamentMock = vi.fn<typeof api.currentTournament>();
const tournamentReportMock = vi.fn<typeof api.tournamentReport>();
const scorecardsMock = vi.fn<typeof api.scorecards>();
const authMeMock = vi.fn<typeof api.authMe>();
const finalizeMock = vi.fn<typeof api.finalizeTournament>();
const importWarningsMock = vi.fn<typeof api.importWarnings>();
const competitorsMock = vi.fn<typeof api.tournamentCompetitors>();
const golfersMock = vi.fn<typeof api.golfers>();
const playerRankingsMock = vi.fn<typeof api.playerRankings>();
const golferHistoryMock = vi.fn<typeof api.golferHistory>();
const otherTournamentReportMock = vi.fn();
const rankingsMock = vi.fn();
const dataHealthMock = vi.fn();
const rostersMock = vi.fn<typeof api.rosters>();

vi.mock('@/shared/api/client', () => ({
  api: {
    leagues: () => leaguesMock(),
    seasons: (id: string) => seasonsMock(id),
    seasonReport: (id: string) => seasonReportMock(id),
    rankings: vi.fn(),
    rosters: (id: string) => rostersMock(id),
    tournaments: (id: string) => tournamentsMock(id),
    currentTournament: (id: string) => currentTournamentMock(id),
    tournamentReport: (seasonId: string, tournamentId: string, live: boolean) =>
      tournamentReportMock(seasonId, tournamentId, live),
    scorecards: (seasonId: string, tournamentId: string, scorecardKey: string, live: boolean) =>
      scorecardsMock(seasonId, tournamentId, scorecardKey, live),
    authMe: () => authMeMock(),
    logout: () => Promise.resolve(),
    finalizeTournament: (id: string) => finalizeMock(id),
    importWarnings: (id: string) => importWarningsMock(id),
    tournamentCompetitors: (id: string) => competitorsMock(id),
    golfers: () => golfersMock(),
    playerRankings: (seasonId: string, live: boolean, throughTournamentId?: string) =>
      playerRankingsMock(seasonId, live, throughTournamentId),
    golferHistory: (seasonId: string, golferId: string) => golferHistoryMock(seasonId, golferId),
  },
  ApiError: class ApiError extends Error {},
}));

const league: League = { id: 'lg-1', name: 'Test League', createdAt: '2026-01-01T00:00:00Z' };
const season: Season = {
  id: 'sn-1',
  leagueId: 'lg-1',
  name: 'Season 1',
  seasonYear: 2026,
  seasonNumber: 1,
  tieFloor: 1,
  sideBetAmount: 15,
  maxTeams: 13,
  createdAt: '2026-01-01T00:00:00Z',
  updatedAt: '2026-01-01T00:00:00Z',
};
const completedTournament: Tournament = {
  id: 'tn-completed',
  pgaTournamentId: null,
  name: 'Sample Open',
  seasonId: 'sn-1',
  startDate: '2026-03-01',
  endDate: '2026-03-04',
  courseName: null,
  status: 'completed',
  purseAmount: null,
  payoutMultiplier: 1,
  week: '9',
  isTeamEvent: false,
  createdAt: '2026-01-01T00:00:00Z',
};
const activeTournament: Tournament = {
  ...completedTournament,
  id: 'tn-active',
  name: 'Current Open',
  status: 'in_progress',
  week: '10',
};

const MY_TEAM_KEY = 'cwfg.myTeam';
const newestRoster: RosterTeam[] = [
  { teamId: 'team-1', teamNumber: 1, teamName: 'Aces', picks: [] },
  { teamId: 'team-2', teamNumber: 2, teamName: 'Birdies', picks: [] },
];

function buildReport(name: string): WeeklyReport {
  return {
    scope: 'tournament',
    tournament: {
      name,
      startDate: '2026-03-01',
      endDate: '2026-03-04',
      status: 'completed',
      payoutMultiplier: 1,
      week: '9',
    },
    teams: [
      {
        teamId: 'team-1',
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
      },
    ],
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
    weeklyStandings: ['team-1'],
    sideBetStandings: ['team-1'],
  };
}

function golfer(id: string, firstName: string, lastName: string): Golfer {
  return {
    id,
    pgaPlayerId: null,
    firstName,
    lastName,
    country: null,
    worldRanking: null,
    updatedAt: '2026-01-01T00:00:00Z',
  };
}

const twinWarnings: EspnImportWarnings = {
  tournamentId: 'tn-active',
  tournamentName: 'Current Open',
  rosteredSurnameTwins: [
    {
      created: golfer('g-new', 'Rasmus', 'Hojgaard'),
      rostered: [golfer('g-rostered', 'Nicolai', 'Højgaard')],
    },
  ],
  createdGolfers: [],
  unmatchedCompetitors: [],
  contestedCompetitors: [],
  surnameMatchedPartners: [],
};

const cleanWarnings: EspnImportWarnings = { ...twinWarnings, rosteredSurnameTwins: [] };

function finalizedWith(importWarnings: EspnImportWarnings[]): FinalizedTournament {
  return { tournament: activeTournament, importWarnings };
}

// Copies the key and fetcher WeeklyReportPage and LateRowBetsPage use on "All Tournaments". A key
// that drifts from theirs leaves the finalize test passing against a query no page holds.
function OpenSeasonReport() {
  useQuery({
    queryKey: queryKeys.report.detail('sn-1', '', false),
    queryFn: () => api.seasonReport('sn-1'),
  });
  return null;
}

// As OpenSeasonReport: the key and fetcher of PlayerRankingsPage on "All Tournaments", and of
// GolferHistoryModal.
function OpenPlayerRankings() {
  useQuery({
    queryKey: queryKeys.playerRankings.detail('sn-1', null, false),
    queryFn: () => api.playerRankings('sn-1', false, undefined),
  });
  return null;
}

function OpenGolferHistory() {
  useQuery({
    queryKey: queryKeys.golferHistory.detail('sn-1', 'g-1'),
    queryFn: () => api.golferHistory('sn-1', 'g-1'),
  });
  return null;
}

function LogOutButton() {
  const { logout } = useAuth();
  return <button onClick={() => void logout()}>Log out</button>;
}

describe('ScoreboardPage', () => {
  beforeEach(() => {
    leaguesMock.mockReset();
    seasonsMock.mockReset();
    seasonReportMock.mockReset();
    tournamentsMock.mockReset();
    currentTournamentMock.mockReset();
    tournamentReportMock.mockReset();
    scorecardsMock.mockReset();
    authMeMock.mockReset();
    finalizeMock.mockReset();
    importWarningsMock.mockReset();
    importWarningsMock.mockResolvedValue([]);
    competitorsMock.mockReset();
    golfersMock.mockReset();
    playerRankingsMock.mockReset();
    golferHistoryMock.mockReset();
    otherTournamentReportMock.mockReset();
    rankingsMock.mockReset();
    dataHealthMock.mockReset();
    authMeMock.mockResolvedValue(null);
    competitorsMock.mockResolvedValue({
      tournamentId: 'tn-active',
      isFinalized: false,
      competitors: [],
    });
    golfersMock.mockResolvedValue([]);
    rostersMock.mockResolvedValue(newestRoster);
    window.localStorage.clear();
  });

  afterEach(() => {
    window.localStorage.clear();
  });

  it('auto-selects an active tournament over a completed one', async () => {
    leaguesMock.mockResolvedValue([league]);
    seasonsMock.mockResolvedValue([season]);
    tournamentsMock.mockResolvedValue([activeTournament, completedTournament]);
    currentTournamentMock.mockResolvedValue({ type: 'unfinalized', tournamentId: 'tn-active' });
    tournamentReportMock.mockImplementation((_s, id) =>
      Promise.resolve(
        id === 'tn-active' ? { ...buildReport('Current Open'), liveEligible: true } : buildReport('Sample Open'),
      ),
    );

    renderWithProviders(<ScoreboardPage />, { withAuthProvider: true, withMyTeamProvider: true });

    expect(await screen.findByText('Current Open · Week 9')).toBeInTheDocument();
    expect(pageTitleRow(await screen.findByRole('button', { name: 'Wk 10 · Current Open' }))).toContainElement(
      screen.getByRole('heading', { name: 'Scoreboard' }),
    );
    expect(screen.getByLabelText('Tournament').closest('.hidden')).toHaveClass('sm:block');
    await waitFor(() => {
      expect(tournamentReportMock).toHaveBeenCalledWith('sn-1', 'tn-active', true);
    });
  });

  it("switches tournament from the phone's sheet, which stays open on the pick", async () => {
    leaguesMock.mockResolvedValue([league]);
    seasonsMock.mockResolvedValue([season]);
    tournamentsMock.mockResolvedValue([activeTournament, completedTournament]);
    currentTournamentMock.mockResolvedValue({ type: 'unfinalized', tournamentId: 'tn-active' });
    tournamentReportMock.mockImplementation((_s, id) =>
      Promise.resolve(id === 'tn-active' ? buildReport('Current Open') : buildReport('Sample Open')),
    );

    const user = userEvent.setup();
    renderWithProviders(<ScoreboardPage />, { withAuthProvider: true, withMyTeamProvider: true });

    await user.click(await screen.findByRole('button', { name: 'Wk 10 · Current Open' }));
    const sheet = screen.getByRole('dialog', { name: 'League, season and tournament' });
    await user.selectOptions(within(sheet).getByRole('combobox', { name: 'Tournament' }), 'tn-completed');

    expect(await screen.findByRole('button', { name: 'Wk 9 · Sample Open' })).toBeInTheDocument();
    expect(tournamentReportMock).toHaveBeenCalledWith('sn-1', 'tn-completed', expect.anything());
    expect(screen.getByRole('dialog', { name: 'League, season and tournament' })).toBeInTheDocument();
  });

  it('defaults to the most recent tournament when every event is completed', async () => {
    const earlier = { ...completedTournament, id: 'tn-early', name: 'Early Open', week: '1' };
    const latest = { ...completedTournament, id: 'tn-latest', name: 'Latest Open', week: '20' };
    leaguesMock.mockResolvedValue([league]);
    seasonsMock.mockResolvedValue([season]);
    tournamentsMock.mockResolvedValue([earlier, latest]);
    currentTournamentMock.mockResolvedValue({ type: 'season_finalized', tournamentId: 'tn-latest' });
    tournamentReportMock.mockImplementation((_s, id) =>
      Promise.resolve(buildReport(id === 'tn-latest' ? 'Latest Open' : 'Early Open')),
    );

    renderWithProviders(<ScoreboardPage />, { withAuthProvider: true, withMyTeamProvider: true });

    expect(await screen.findByText('Latest Open · Week 9')).toBeInTheDocument();
    await waitFor(() => {
      // Every tournament is completed → live overlay is suppressed.
      expect(tournamentReportMock).toHaveBeenCalledWith('sn-1', 'tn-latest', false);
    });
  });

  it('opens on the tournament the server names, not the first unfinalized one in the list', async () => {
    const nextWeek: Tournament = {
      ...activeTournament,
      id: 'tn-active-b',
      name: 'Next Week Open',
      week: '11',
    };
    leaguesMock.mockResolvedValue([league]);
    seasonsMock.mockResolvedValue([season]);
    tournamentsMock.mockResolvedValue([activeTournament, nextWeek]);
    currentTournamentMock.mockResolvedValue({ type: 'unfinalized', tournamentId: 'tn-active-b' });
    tournamentReportMock.mockImplementation((_s, id) =>
      Promise.resolve(
        id === 'tn-active-b' ? { ...buildReport('Next Week Open'), liveEligible: true } : buildReport('Current Open'),
      ),
    );

    renderWithProviders(<ScoreboardPage />, { withAuthProvider: true, withMyTeamProvider: true });

    expect(await screen.findByText('Next Week Open · Week 9')).toBeInTheDocument();
    expect(screen.getByLabelText<HTMLSelectElement>(/Tournament/i).value).toBe('tn-active-b');
    expect(tournamentReportMock).toHaveBeenCalledWith('sn-1', 'tn-active-b', true);
    expect(tournamentReportMock).not.toHaveBeenCalledWith('sn-1', 'tn-active', expect.anything());
  });

  it('shows the error, and fetches nothing, when the server cannot name the current tournament', async () => {
    leaguesMock.mockResolvedValue([league]);
    seasonsMock.mockResolvedValue([season]);
    tournamentsMock.mockResolvedValue([activeTournament]);
    currentTournamentMock.mockRejectedValue(new Error('down'));

    renderWithProviders(<ScoreboardPage />, { withAuthProvider: true, withMyTeamProvider: true });

    expect(await screen.findByText(/Failed to load current tournament/i)).toBeInTheDocument();
    expect(tournamentReportMock).not.toHaveBeenCalled();
  });

  it('fetches no report while the server has not yet named the current tournament', async () => {
    leaguesMock.mockResolvedValue([league]);
    seasonsMock.mockResolvedValue([season]);
    tournamentsMock.mockResolvedValue([activeTournament]);
    currentTournamentMock.mockReturnValue(new Promise(() => {}));

    renderWithProviders(<ScoreboardPage />, { withAuthProvider: true, withMyTeamProvider: true });

    expect(await screen.findByText(/Loading current tournament/i)).toBeInTheDocument();
    expect(tournamentReportMock).not.toHaveBeenCalled();
  });

  it('selects nothing, and fetches nothing, when the answer names a tournament the list lacks', async () => {
    const answer = { release: (): void => {} };
    leaguesMock.mockResolvedValue([league]);
    seasonsMock.mockResolvedValue([season]);
    tournamentsMock.mockResolvedValue([activeTournament]);
    currentTournamentMock.mockReturnValue(
      new Promise((resolve) => {
        answer.release = () => resolve({ type: 'unfinalized', tournamentId: 'tn-not-listed' });
      }),
    );

    renderWithProviders(<ScoreboardPage />, { withAuthProvider: true, withMyTeamProvider: true });

    const loading = await screen.findByText(/Loading current tournament/i);
    answer.release();
    await waitForElementToBeRemoved(loading);
    expect(screen.queryByLabelText(/Tournament/i)).not.toBeInTheDocument();
    expect(tournamentReportMock).not.toHaveBeenCalled();
  });

  it('refetches the report when the user picks a different tournament', async () => {
    leaguesMock.mockResolvedValue([league]);
    seasonsMock.mockResolvedValue([season]);
    tournamentsMock.mockResolvedValue([activeTournament, completedTournament]);
    currentTournamentMock.mockResolvedValue({ type: 'unfinalized', tournamentId: 'tn-active' });
    tournamentReportMock.mockImplementation((_s, id) =>
      Promise.resolve(buildReport(id === 'tn-active' ? 'Current Open' : 'Sample Open')),
    );

    const user = userEvent.setup();
    renderWithProviders(<ScoreboardPage />, { withAuthProvider: true, withMyTeamProvider: true });

    await screen.findByText('Current Open · Week 9');
    const select = screen.getByLabelText(/Tournament/i);
    await user.selectOptions(select, 'tn-completed');

    expect(await screen.findByText('Sample Open · Week 9')).toBeInTheDocument();
    // The user switched to a completed tournament → live overlay is suppressed.
    expect(tournamentReportMock).toHaveBeenCalledWith('sn-1', 'tn-completed', false);
  });

  it('keeps the live overlay for a second tournament in the same week the server calls eligible', async () => {
    const truist: Tournament = { ...activeTournament, week: '10a' };
    const oneFlight: Tournament = {
      ...activeTournament,
      id: 'tn-active-b',
      name: 'Opposite Field Open',
      week: '10b',
    };
    leaguesMock.mockResolvedValue([league]);
    seasonsMock.mockResolvedValue([season]);
    tournamentsMock.mockResolvedValue([truist, oneFlight]);
    currentTournamentMock.mockResolvedValue({ type: 'unfinalized', tournamentId: 'tn-active' });
    tournamentReportMock.mockImplementation((_s, id) =>
      Promise.resolve({
        ...buildReport(id === 'tn-active' ? 'Current Open' : 'Opposite Field Open'),
        liveEligible: true,
      }),
    );

    const user = userEvent.setup();
    renderWithProviders(<ScoreboardPage />, { withAuthProvider: true, withMyTeamProvider: true });

    await screen.findByText('Current Open · Week 9');
    await waitFor(() => {
      expect(tournamentReportMock).toHaveBeenCalledWith('sn-1', 'tn-active', true);
    });

    const select = screen.getByLabelText(/Tournament/i);
    await user.selectOptions(select, 'tn-active-b');

    expect(await screen.findByText('Opposite Field Open · Week 9')).toBeInTheDocument();
    await waitFor(() => {
      expect(tournamentReportMock).toHaveBeenCalledWith('sn-1', 'tn-active-b', true);
    });
    expect(screen.getByRole('checkbox', { name: /Live overlay/i })).toBeInTheDocument();
  });

  it('follows the server on live eligibility, not the week or the current tournament', async () => {
    const nextWeek: Tournament = {
      ...activeTournament,
      id: 'tn-next',
      name: 'Next Week Open',
      status: 'upcoming',
      week: '11',
    };
    leaguesMock.mockResolvedValue([league]);
    seasonsMock.mockResolvedValue([season]);
    tournamentsMock.mockResolvedValue([activeTournament, nextWeek]);
    currentTournamentMock.mockResolvedValue({ type: 'unfinalized', tournamentId: 'tn-active' });
    tournamentReportMock.mockImplementation((_s, id) =>
      Promise.resolve(
        id === 'tn-next' ? { ...buildReport('Next Week Open'), liveEligible: true } : buildReport('Current Open'),
      ),
    );

    const user = userEvent.setup();
    renderWithProviders(<ScoreboardPage />, { withAuthProvider: true, withMyTeamProvider: true });

    await screen.findByText('Current Open · Week 9');
    expect(screen.queryByRole('checkbox', { name: /Live overlay/i })).not.toBeInTheDocument();
    expect(tournamentReportMock).not.toHaveBeenCalledWith('sn-1', 'tn-active', true);

    await user.selectOptions(screen.getByLabelText(/Tournament/i), 'tn-next');

    expect(await screen.findByText('Next Week Open · Week 9')).toBeInTheDocument();
    expect(screen.getByRole('checkbox', { name: /Live overlay/i })).toBeChecked();
    expect(tournamentReportMock).toHaveBeenCalledWith('sn-1', 'tn-next', true);
  });

  it('shows an empty state when the season has no tournaments', async () => {
    leaguesMock.mockResolvedValue([league]);
    seasonsMock.mockResolvedValue([season]);
    tournamentsMock.mockResolvedValue([]);
    currentTournamentMock.mockResolvedValue({ type: 'no_tournaments' });

    renderWithProviders(<ScoreboardPage />, { withAuthProvider: true, withMyTeamProvider: true });
    expect(await screen.findByText(/No tournaments scheduled for this season/i)).toBeInTheDocument();
  });

  it('shows the Finalize Results button for an admin viewing an in-progress tournament', async () => {
    authMeMock.mockResolvedValue({
      id: 'u-1',
      username: 'admin',
      role: 'admin',
      createdAt: '2026-01-01T00:00:00Z',
    });
    leaguesMock.mockResolvedValue([league]);
    seasonsMock.mockResolvedValue([season]);
    tournamentsMock.mockResolvedValue([activeTournament]);
    currentTournamentMock.mockResolvedValue({ type: 'unfinalized', tournamentId: 'tn-active' });
    tournamentReportMock.mockResolvedValue({
      ...buildReport('Current Open'),
      tournament: {
        name: 'Current Open',
        startDate: '2026-03-01',
        endDate: '2026-03-04',
        status: 'in_progress',
        payoutMultiplier: 1,
        week: '10',
      },
      finalizable: true,
    });
    finalizeMock.mockResolvedValue(finalizedWith([]));

    const user = userEvent.setup();
    renderWithProviders(<ScoreboardPage />, { withAuthProvider: true, withMyTeamProvider: true });

    const button = await screen.findByRole('button', { name: /Finalize Results/i });
    expect(button).toHaveClass(TAP_TARGET_CLASS);
    await user.click(button);
    await waitFor(() => {
      expect(finalizeMock).toHaveBeenCalledWith('tn-active');
    });
  });

  it('keeps both admin actions on the in-progress banner beside the error when finalizing fails', async () => {
    authMeMock.mockResolvedValue({
      id: 'u-1',
      username: 'admin',
      role: 'admin',
      createdAt: '2026-01-01T00:00:00Z',
    });
    leaguesMock.mockResolvedValue([league]);
    seasonsMock.mockResolvedValue([season]);
    tournamentsMock.mockResolvedValue([activeTournament]);
    currentTournamentMock.mockResolvedValue({ type: 'unfinalized', tournamentId: 'tn-active' });
    tournamentReportMock.mockResolvedValue({
      ...buildReport('Current Open'),
      tournament: { ...buildReport('Current Open').tournament, status: 'in_progress' },
      finalizable: true,
    });
    finalizeMock.mockRejectedValue(new Error('ESPN is unreachable'));

    const user = userEvent.setup();
    renderWithProviders(<ScoreboardPage />, { withAuthProvider: true, withMyTeamProvider: true });

    expect(await screen.findByText(/Tournament in progress/i)).toBeInTheDocument();
    await user.click(await screen.findByRole('button', { name: /Finalize Results/i }));

    expect(await screen.findByRole('alert')).toHaveTextContent('ESPN is unreachable');
    expect(screen.getByRole('button', { name: /Manage player links/i })).toBeInTheDocument();
    expect(screen.getByRole('button', { name: /Finalize Results/i })).toBeEnabled();
  });

  it.each([
    ['the warnings the server returned', [twinWarnings], /Possible duplicate of a rostered golfer/],
    ['that the import raised none', [cleanWarnings], /No ESPN import warnings from finalizing Current Open/],
  ])('shows %s after an admin finalizes a tournament', async (_outcome, importWarnings, shown) => {
    authMeMock.mockResolvedValue({
      id: 'u-1',
      username: 'admin',
      role: 'admin',
      createdAt: '2026-01-01T00:00:00Z',
    });
    leaguesMock.mockResolvedValue([league]);
    seasonsMock.mockResolvedValue([season]);
    tournamentsMock.mockResolvedValue([activeTournament]);
    currentTournamentMock.mockResolvedValue({ type: 'unfinalized', tournamentId: 'tn-active' });
    tournamentReportMock.mockResolvedValue({
      ...buildReport('Current Open'),
      tournament: { ...buildReport('Current Open').tournament, status: 'in_progress' },
      finalizable: true,
    });
    finalizeMock.mockResolvedValue(finalizedWith(importWarnings));

    const user = userEvent.setup();
    renderWithProviders(<ScoreboardPage />, { withAuthProvider: true, withMyTeamProvider: true });

    expect(screen.queryByText(shown)).not.toBeInTheDocument();
    await user.click(await screen.findByRole('button', { name: /Finalize Results/i }));
    expect(await screen.findByText(shown)).toBeInTheDocument();
  });

  it('stays on the finalized tournament with its warnings when the current one moves on', async () => {
    authMeMock.mockResolvedValue({
      id: 'u-1',
      username: 'admin',
      role: 'admin',
      createdAt: '2026-01-01T00:00:00Z',
    });
    leaguesMock.mockResolvedValue([league]);
    seasonsMock.mockResolvedValue([season]);
    const nextWeek: Tournament = { ...activeTournament, id: 'tn-next', name: 'Next Week Open' };
    tournamentsMock.mockResolvedValue([activeTournament, nextWeek]);
    currentTournamentMock
      .mockResolvedValueOnce({ type: 'unfinalized', tournamentId: 'tn-active' })
      .mockResolvedValue({ type: 'unfinalized', tournamentId: 'tn-next' });
    tournamentReportMock.mockResolvedValue({
      ...buildReport('Current Open'),
      tournament: { ...buildReport('Current Open').tournament, status: 'in_progress' },
      finalizable: true,
    });
    finalizeMock.mockResolvedValue(finalizedWith([twinWarnings]));

    const user = userEvent.setup();
    renderWithProviders(<ScoreboardPage />, { withAuthProvider: true, withMyTeamProvider: true });

    await user.click(await screen.findByRole('button', { name: /Finalize Results/i }));
    expect(await screen.findByRole('alert')).toHaveTextContent(/Possible duplicate of a rostered golfer/);
    await waitFor(() => {
      expect(currentTournamentMock).toHaveBeenCalledTimes(2);
    });
    expect(screen.getByLabelText('Tournament')).toHaveValue('tn-active');
    expect(screen.getByRole('alert')).toHaveTextContent(/Possible duplicate of a rostered golfer/);

    await user.selectOptions(screen.getByLabelText('Tournament'), 'tn-next');
    expect(screen.queryByText(/Possible duplicate of a rostered golfer/)).not.toBeInTheDocument();
  });

  describe('the stored import warnings', () => {
    const storedWarnings: EspnImportWarnings = {
      ...twinWarnings,
      tournamentId: 'tn-completed',
      tournamentName: 'Sample Open',
    };

    function mockSignedIn(role: 'admin' | 'user'): void {
      authMeMock.mockResolvedValue({ id: 'u-1', username: 'someone', role, createdAt: '2026-01-01T00:00:00Z' });
      leaguesMock.mockResolvedValue([league]);
      seasonsMock.mockResolvedValue([season]);
      tournamentsMock.mockResolvedValue([completedTournament, activeTournament]);
      currentTournamentMock.mockResolvedValue({ type: 'unfinalized', tournamentId: 'tn-active' });
      tournamentReportMock.mockResolvedValue({ ...buildReport('Current Open'), finalizable: true });
    }

    it('shows an admin the raised ones of a finalized tournament while the next one is selected', async () => {
      mockSignedIn('admin');
      importWarningsMock.mockResolvedValue([storedWarnings, { ...cleanWarnings, tournamentName: 'Clean Open' }]);

      renderWithProviders(<ScoreboardPage />, { withAuthProvider: true, withMyTeamProvider: true });

      const region = await screen.findByRole('region', { name: 'ESPN import warnings' });
      expect(within(region).getByRole('heading')).toHaveTextContent('ESPN import warnings: Sample Open');
      expect(screen.getByLabelText('Tournament')).toHaveValue('tn-active');
      expect(importWarningsMock).toHaveBeenCalledWith('sn-1');
    });

    it('shows an admin nothing when every stored import was clean', async () => {
      mockSignedIn('admin');
      importWarningsMock.mockResolvedValue([cleanWarnings]);

      renderWithProviders(<ScoreboardPage />, { withAuthProvider: true, withMyTeamProvider: true });

      await screen.findByText('Current Open · Week 9');
      await waitFor(() => {
        expect(importWarningsMock).toHaveBeenCalledTimes(1);
      });
      await waitFor(() => {
        expect(screen.queryByText(/ESPN import warnings/)).not.toBeInTheDocument();
      });
      expect(screen.queryByRole('region', { name: 'ESPN import warnings' })).not.toBeInTheDocument();
    });

    it('never asks for them for a signed-in user who is not an admin', async () => {
      mockSignedIn('user');

      renderWithProviders(<ScoreboardPage />, { withAuthProvider: true, withMyTeamProvider: true });

      await screen.findByText('Current Open · Week 9');
      expect(importWarningsMock).not.toHaveBeenCalled();
      expect(screen.queryByText(/ESPN import warnings/)).not.toBeInTheDocument();
    });

    it("hides them once the admin's session ends", async () => {
      mockSignedIn('admin');
      importWarningsMock.mockResolvedValue([storedWarnings]);

      renderWithProviders(
        <>
          <ScoreboardPage />
          <LogOutButton />
        </>,
        { withAuthProvider: true, withMyTeamProvider: true },
      );
      await screen.findByRole('region', { name: 'ESPN import warnings' });
      await userEvent.setup().click(screen.getByRole('button', { name: 'Log out' }));

      await waitFor(() => {
        expect(screen.queryByRole('region', { name: 'ESPN import warnings' })).not.toBeInTheDocument();
      });
    });

    it("hides a manual finalize's own warnings too once the admin's session ends", async () => {
      mockSignedIn('admin');
      finalizeMock.mockResolvedValue(finalizedWith([twinWarnings]));

      const user = userEvent.setup();
      renderWithProviders(
        <>
          <ScoreboardPage />
          <LogOutButton />
        </>,
        { withAuthProvider: true, withMyTeamProvider: true },
      );
      await user.click(await screen.findByRole('button', { name: /Finalize Results/i }));
      await screen.findByRole('region', { name: 'ESPN import warnings' });
      await user.click(screen.getByRole('button', { name: 'Log out' }));

      await waitFor(() => {
        expect(screen.queryByRole('region', { name: 'ESPN import warnings' })).not.toBeInTheDocument();
      });
    });

    it('gives way to the warnings of a manual finalize, and returns on another tournament', async () => {
      mockSignedIn('admin');
      importWarningsMock.mockResolvedValue([storedWarnings]);
      finalizeMock.mockResolvedValue(finalizedWith([twinWarnings]));

      const user = userEvent.setup();
      renderWithProviders(<ScoreboardPage />, { withAuthProvider: true, withMyTeamProvider: true });

      await screen.findByRole('heading', { name: 'ESPN import warnings: Sample Open' });
      await user.click(screen.getByRole('button', { name: /Finalize Results/i }));

      expect(await screen.findByRole('heading', { name: 'ESPN import warnings: Current Open' })).toBeInTheDocument();
      expect(screen.queryByRole('heading', { name: 'ESPN import warnings: Sample Open' })).not.toBeInTheDocument();

      await user.selectOptions(screen.getByLabelText('Tournament'), 'tn-completed');
      expect(await screen.findByRole('heading', { name: 'ESPN import warnings: Sample Open' })).toBeInTheDocument();
      expect(screen.queryByRole('heading', { name: 'ESPN import warnings: Current Open' })).not.toBeInTheDocument();
    });

    it('leaves the scoreboard up, with the error above it, when they fail to load', async () => {
      mockSignedIn('admin');
      importWarningsMock.mockRejectedValue(new Error('boom'));

      renderWithProviders(<ScoreboardPage />, { withAuthProvider: true, withMyTeamProvider: true });

      expect(await screen.findByText('Failed to load ESPN import warnings: Error: boom')).toBeInTheDocument();
      expect(await screen.findByRole('list', { name: 'Weekly results' })).toBeInTheDocument();
    });
  });

  it('asks the server for the current tournament again after an admin finalizes one', async () => {
    authMeMock.mockResolvedValue({
      id: 'u-1',
      username: 'admin',
      role: 'admin',
      createdAt: '2026-01-01T00:00:00Z',
    });
    leaguesMock.mockResolvedValue([league]);
    seasonsMock.mockResolvedValue([season]);
    tournamentsMock.mockResolvedValue([activeTournament]);
    currentTournamentMock.mockResolvedValue({ type: 'unfinalized', tournamentId: 'tn-active' });
    tournamentReportMock.mockResolvedValue({
      ...buildReport('Current Open'),
      tournament: { ...buildReport('Current Open').tournament, status: 'in_progress' },
      finalizable: true,
    });
    finalizeMock.mockResolvedValue(finalizedWith([]));

    const user = userEvent.setup();
    renderWithProviders(<ScoreboardPage />, { withAuthProvider: true, withMyTeamProvider: true });

    const button = await screen.findByRole('button', { name: /Finalize Results/i });
    expect(currentTournamentMock).toHaveBeenCalledTimes(1);
    await user.click(button);

    await waitFor(() => {
      expect(currentTournamentMock).toHaveBeenCalledTimes(2);
    });
  });

  it('refetches an open season report after an admin finalizes a tournament', async () => {
    authMeMock.mockResolvedValue({
      id: 'u-1',
      username: 'admin',
      role: 'admin',
      createdAt: '2026-01-01T00:00:00Z',
    });
    leaguesMock.mockResolvedValue([league]);
    seasonsMock.mockResolvedValue([season]);
    tournamentsMock.mockResolvedValue([activeTournament]);
    currentTournamentMock.mockResolvedValue({ type: 'unfinalized', tournamentId: 'tn-active' });
    tournamentReportMock.mockResolvedValue({
      ...buildReport('Current Open'),
      tournament: {
        name: 'Current Open',
        startDate: '2026-03-01',
        endDate: '2026-03-04',
        status: 'in_progress',
        payoutMultiplier: 1,
        week: '10',
      },
      finalizable: true,
    });
    seasonReportMock.mockResolvedValue({
      ...buildReport('All Tournaments'),
      scope: 'season',
    });
    finalizeMock.mockResolvedValue(finalizedWith([]));

    const user = userEvent.setup();
    renderWithProviders(
      <>
        <ScoreboardPage />
        <OpenSeasonReport />
      </>,
      { withAuthProvider: true, withMyTeamProvider: true },
    );

    const button = await screen.findByRole('button', { name: /Finalize Results/i });
    await waitFor(() => {
      expect(seasonReportMock).toHaveBeenCalledTimes(1);
    });
    await user.click(button);

    await waitFor(() => {
      expect(seasonReportMock).toHaveBeenCalledTimes(2);
    });
    expect(seasonReportMock).toHaveBeenLastCalledWith('sn-1');
  });

  it.each([
    ['open player rankings', <OpenPlayerRankings key="player-rankings" />, playerRankingsMock],
    ['an open golfer history', <OpenGolferHistory key="golfer-history" />, golferHistoryMock],
    // Another tournament's, because the body resolves readMock to {} and the page cannot render
    // that as its own report.
    [
      'the scoreboard report of another tournament',
      <OpenQuery
        key="other-tournament-report"
        queryKey={queryKeys.report.detail('sn-1', 'tn-completed', false)}
        fetcher={otherTournamentReportMock}
      />,
      otherTournamentReportMock,
    ],
    [
      'open rankings',
      <OpenQuery
        key="rankings"
        queryKey={queryKeys.rankings.detail('sn-1', false, 'tn-active')}
        fetcher={rankingsMock}
      />,
      rankingsMock,
    ],
    [
      'an open data health check',
      <OpenQuery key="data-health" queryKey={queryKeys.dataHealth.root} fetcher={dataHealthMock} />,
      dataHealthMock,
    ],
  ])('refetches %s after an admin finalizes a tournament', async (_page, openQuery, readMock) => {
    authMeMock.mockResolvedValue({
      id: 'u-1',
      username: 'admin',
      role: 'admin',
      createdAt: '2026-01-01T00:00:00Z',
    });
    leaguesMock.mockResolvedValue([league]);
    seasonsMock.mockResolvedValue([season]);
    tournamentsMock.mockResolvedValue([activeTournament]);
    currentTournamentMock.mockResolvedValue({ type: 'unfinalized', tournamentId: 'tn-active' });
    tournamentReportMock.mockResolvedValue({
      ...buildReport('Current Open'),
      tournament: {
        name: 'Current Open',
        startDate: '2026-03-01',
        endDate: '2026-03-04',
        status: 'in_progress',
        payoutMultiplier: 1,
        week: '10',
      },
      finalizable: true,
    });
    readMock.mockResolvedValue({});
    finalizeMock.mockResolvedValue(finalizedWith([]));

    const user = userEvent.setup();
    renderWithProviders(
      <>
        <ScoreboardPage />
        {openQuery}
      </>,
      { withAuthProvider: true, withMyTeamProvider: true },
    );

    const button = await screen.findByRole('button', { name: /Finalize Results/i });
    await waitFor(() => {
      expect(readMock).toHaveBeenCalledTimes(1);
    });
    await user.click(button);

    await waitFor(() => {
      expect(readMock).toHaveBeenCalledTimes(2);
    });
  });

  it('hides the Finalize Results button for unauthenticated users', async () => {
    leaguesMock.mockResolvedValue([league]);
    seasonsMock.mockResolvedValue([season]);
    tournamentsMock.mockResolvedValue([activeTournament]);
    currentTournamentMock.mockResolvedValue({ type: 'unfinalized', tournamentId: 'tn-active' });
    tournamentReportMock.mockResolvedValue({
      ...buildReport('Current Open'),
      tournament: {
        name: 'Current Open',
        startDate: '2026-03-01',
        endDate: '2026-03-04',
        status: 'in_progress',
        payoutMultiplier: 1,
        week: '10',
      },
      finalizable: true,
    });

    renderWithProviders(<ScoreboardPage />, { withAuthProvider: true, withMyTeamProvider: true });

    await screen.findByText('Current Open · Week 10');
    expect(screen.queryByRole('button', { name: /Finalize Results/i })).not.toBeInTheDocument();
  });

  it('hides the Finalize Results button for completed tournaments even when admin', async () => {
    authMeMock.mockResolvedValue({
      id: 'u-1',
      username: 'admin',
      role: 'admin',
      createdAt: '2026-01-01T00:00:00Z',
    });
    leaguesMock.mockResolvedValue([league]);
    seasonsMock.mockResolvedValue([season]);
    tournamentsMock.mockResolvedValue([completedTournament]);
    currentTournamentMock.mockResolvedValue({ type: 'season_finalized', tournamentId: 'tn-completed' });
    tournamentReportMock.mockResolvedValue(buildReport('Sample Open'));

    renderWithProviders(<ScoreboardPage />, { withAuthProvider: true, withMyTeamProvider: true });

    await screen.findByText('Sample Open · Week 9');
    expect(screen.queryByRole('button', { name: /Finalize Results/i })).not.toBeInTheDocument();
  });

  it('marks a completed tournament FINAL in the title row', async () => {
    leaguesMock.mockResolvedValue([league]);
    seasonsMock.mockResolvedValue([season]);
    tournamentsMock.mockResolvedValue([completedTournament]);
    currentTournamentMock.mockResolvedValue({ type: 'season_finalized', tournamentId: 'tn-completed' });
    tournamentReportMock.mockResolvedValue(buildReport('Sample Open'));

    renderWithProviders(<ScoreboardPage />, { withAuthProvider: true, withMyTeamProvider: true });

    const subtitle = await screen.findByText('Sample Open · Week 9');
    expect(within(pageTitleRow(subtitle)).getByText('Final')).toHaveClass('bg-chrome');
  });

  it('marks the tournament LIVE, not final, when the server overlaid ESPN', async () => {
    leaguesMock.mockResolvedValue([league]);
    seasonsMock.mockResolvedValue([season]);
    tournamentsMock.mockResolvedValue([activeTournament]);
    currentTournamentMock.mockResolvedValue({ type: 'unfinalized', tournamentId: 'tn-active' });
    tournamentReportMock.mockResolvedValue({ ...buildReport('Current Open'), live: true, liveEligible: true });

    renderWithProviders(<ScoreboardPage />, { withAuthProvider: true, withMyTeamProvider: true });

    const subtitle = await screen.findByText('Current Open · Week 9');
    expect(within(pageTitleRow(subtitle)).getByText('Live')).toHaveClass('bg-primary');
    expect(screen.queryByText('Final')).not.toBeInTheDocument();
  });

  it.each([
    { event: 'a finalized', tournament: completedTournament, live: false },
    { event: 'a live', tournament: activeTournament, live: true },
  ])("opens a row's scorecard on $event tournament, read as its report was", async ({ tournament, live }) => {
    leaguesMock.mockResolvedValue([league]);
    seasonsMock.mockResolvedValue([season]);
    tournamentsMock.mockResolvedValue([tournament]);
    currentTournamentMock.mockResolvedValue({ type: 'unfinalized', tournamentId: tournament.id });
    tournamentReportMock.mockResolvedValue({
      ...buildReport(tournament.name),
      live,
      liveEligible: live,
      liveLeaderboard: [makeLeaderboardEntry({ players: [{ name: 'Tiger', teamNames: [] }], scorecardKey: 'g-1' })],
    });
    scorecardsMock.mockResolvedValue([makeRoundScorecard(1, [3, 4])]);

    renderWithProviders(<ScoreboardPage />, { withAuthProvider: true, withMyTeamProvider: true });
    if (live) await screen.findByText('Live');
    await userEvent.click(nth(await screen.findAllByRole('button', { name: 'Tiger' }), 0));

    expect(await screen.findAllByRole('table', { name: 'Round 1, front nine' })).toHaveLength(2);
    expect(scorecardsMock.mock.calls).toEqual([['sn-1', tournament.id, 'g-1', live]]);
  });

  describe("the visitor's own team", () => {
    function twoTeams(awaitingTeeOff: boolean): WeeklyReport {
      const report = buildReport('Current Open');
      const [aces] = report.teams;
      if (!aces) throw new Error('the report has no team');
      return {
        ...report,
        tournament: { ...report.tournament, status: 'in_progress' },
        teams: [aces, { ...aces, teamId: 'team-2', teamName: 'Birdies' }],
        weeklyStandings: ['team-1', 'team-2'],
        awaitingTeeOff,
      };
    }

    async function renderScoreboard(awaitingTeeOff: boolean): Promise<void> {
      leaguesMock.mockResolvedValue([league]);
      seasonsMock.mockResolvedValue([season]);
      tournamentsMock.mockResolvedValue([activeTournament]);
      currentTournamentMock.mockResolvedValue({ type: 'unfinalized', tournamentId: 'tn-active' });
      tournamentReportMock.mockResolvedValue(twoTeams(awaitingTeeOff));
      renderWithProviders(<ScoreboardPage />, { withAuthProvider: true, withMyTeamProvider: true });
      await screen.findByRole('list', { name: 'Weekly results' });
    }

    function teamRow(teamName: string): HTMLElement {
      const found = within(nth(screen.getAllByRole('table'), 0))
        .getByText(teamName)
        .closest('tr');
      if (!found) throw new Error(`no table row for ${teamName}`);
      return found;
    }

    it.each([
      ['live', false],
      ['before tee-off', true],
    ])('tags the saved team on its card and its row, and no other, %s', async (_phase, awaitingTeeOff) => {
      window.localStorage.setItem(MY_TEAM_KEY, '{"kind":"team","teamName":"BIRDIES"}');
      await renderScoreboard(awaitingTeeOff);

      expect(within(teamRow('Birdies')).getByText('your team')).toBeInTheDocument();
      expect(within(screen.getByRole('list', { name: 'Weekly results' })).getByText('your team')).toBeInTheDocument();
      expect(screen.getAllByText('your team')).toHaveLength(2);
    });

    it.each([
      ['browsing', '{"kind":"browsing"}'],
      ['never asked', null],
    ])('tags nothing when %s', async (_choice, stored) => {
      if (stored !== null) window.localStorage.setItem(MY_TEAM_KEY, stored);
      await renderScoreboard(false);

      expect(teamRow('Birdies')).toBeInTheDocument();
      expect(screen.queryByText('your team')).toBeNull();
    });
  });

  it('shows an error message when the report fails to load', async () => {
    leaguesMock.mockResolvedValue([league]);
    seasonsMock.mockResolvedValue([season]);
    tournamentsMock.mockResolvedValue([completedTournament]);
    currentTournamentMock.mockResolvedValue({ type: 'season_finalized', tournamentId: 'tn-completed' });
    tournamentReportMock.mockRejectedValue(new Error('boom'));

    renderWithProviders(<ScoreboardPage />, { withAuthProvider: true, withMyTeamProvider: true });
    expect(await screen.findByText(/Failed to load scoreboard/i)).toBeInTheDocument();
  });

  it('shows the Manage player links button for an admin and opens the panel on click', async () => {
    authMeMock.mockResolvedValue({
      id: 'u-1',
      username: 'admin',
      role: 'admin',
      createdAt: '2026-01-01T00:00:00Z',
    });
    leaguesMock.mockResolvedValue([league]);
    seasonsMock.mockResolvedValue([season]);
    tournamentsMock.mockResolvedValue([activeTournament]);
    currentTournamentMock.mockResolvedValue({ type: 'unfinalized', tournamentId: 'tn-active' });
    tournamentReportMock.mockResolvedValue({
      ...buildReport('Current Open'),
      tournament: {
        name: 'Current Open',
        startDate: '2026-03-01',
        endDate: '2026-03-04',
        status: 'in_progress',
        payoutMultiplier: 1,
        week: '10',
      },
    });

    const user = userEvent.setup();
    renderWithProviders(<ScoreboardPage />, { withAuthProvider: true, withMyTeamProvider: true });

    const button = await screen.findByRole('button', { name: /Manage player links/i });
    expect(button).toHaveClass(TAP_TARGET_CLASS);
    await user.click(button);

    expect(await screen.findByRole('dialog', { name: /Manage player links/i })).toBeInTheDocument();
    await waitFor(() => {
      expect(competitorsMock).toHaveBeenCalledWith('tn-active');
    });
  });

  it('shows an admin Manage player links but not Finalize Results while awaiting tee-off', async () => {
    authMeMock.mockResolvedValue({
      id: 'u-1',
      username: 'admin',
      role: 'admin',
      createdAt: '2026-01-01T00:00:00Z',
    });
    leaguesMock.mockResolvedValue([league]);
    seasonsMock.mockResolvedValue([season]);
    tournamentsMock.mockResolvedValue([activeTournament]);
    currentTournamentMock.mockResolvedValue({ type: 'unfinalized', tournamentId: 'tn-active' });
    tournamentReportMock.mockResolvedValue({
      ...buildReport('Current Open'),
      tournament: {
        name: 'Current Open',
        startDate: '2026-03-01',
        endDate: '2026-03-04',
        status: 'in_progress',
        payoutMultiplier: 1,
        week: '10',
      },
      awaitingTeeOff: true,
    });

    renderWithProviders(<ScoreboardPage />, { withAuthProvider: true, withMyTeamProvider: true });

    expect(await screen.findByRole('button', { name: /Manage player links/i })).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /Finalize Results/i })).not.toBeInTheDocument();
  });

  it('follows the server on finalizable, not an in-progress status past tee-off', async () => {
    authMeMock.mockResolvedValue({
      id: 'u-1',
      username: 'admin',
      role: 'admin',
      createdAt: '2026-01-01T00:00:00Z',
    });
    leaguesMock.mockResolvedValue([league]);
    seasonsMock.mockResolvedValue([season]);
    tournamentsMock.mockResolvedValue([activeTournament]);
    currentTournamentMock.mockResolvedValue({ type: 'unfinalized', tournamentId: 'tn-active' });
    tournamentReportMock.mockResolvedValue({
      ...buildReport('Current Open'),
      tournament: {
        name: 'Current Open',
        startDate: '2026-03-01',
        endDate: '2026-03-04',
        status: 'in_progress',
        payoutMultiplier: 1,
        week: '10',
      },
      awaitingTeeOff: false,
      finalizable: false,
    });

    renderWithProviders(<ScoreboardPage />, { withAuthProvider: true, withMyTeamProvider: true });

    expect(await screen.findByRole('button', { name: /Manage player links/i })).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /Finalize Results/i })).not.toBeInTheDocument();
  });

  it('shows an admin Manage player links on a finalized tournament', async () => {
    authMeMock.mockResolvedValue({
      id: 'u-1',
      username: 'admin',
      role: 'admin',
      createdAt: '2026-01-01T00:00:00Z',
    });
    leaguesMock.mockResolvedValue([league]);
    seasonsMock.mockResolvedValue([season]);
    tournamentsMock.mockResolvedValue([completedTournament]);
    currentTournamentMock.mockResolvedValue({ type: 'season_finalized', tournamentId: 'tn-completed' });
    tournamentReportMock.mockResolvedValue(buildReport('Sample Open'));

    renderWithProviders(<ScoreboardPage />, { withAuthProvider: true, withMyTeamProvider: true });

    expect(await screen.findByRole('button', { name: /Manage player links/i })).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /Finalize Results/i })).not.toBeInTheDocument();
  });

  it('hides the Manage player links button for a logged-in non-admin', async () => {
    authMeMock.mockResolvedValue({
      id: 'u-2',
      username: 'reg',
      role: 'user',
      createdAt: '2026-01-01T00:00:00Z',
    });
    leaguesMock.mockResolvedValue([league]);
    seasonsMock.mockResolvedValue([season]);
    tournamentsMock.mockResolvedValue([activeTournament]);
    currentTournamentMock.mockResolvedValue({ type: 'unfinalized', tournamentId: 'tn-active' });
    tournamentReportMock.mockResolvedValue({
      ...buildReport('Current Open'),
      tournament: {
        name: 'Current Open',
        startDate: '2026-03-01',
        endDate: '2026-03-04',
        status: 'in_progress',
        payoutMultiplier: 1,
        week: '10',
      },
    });

    renderWithProviders(<ScoreboardPage />, { withAuthProvider: true, withMyTeamProvider: true });
    await screen.findByText('Current Open · Week 10');

    expect(screen.queryByRole('button', { name: /Manage player links/i })).not.toBeInTheDocument();
  });
});
