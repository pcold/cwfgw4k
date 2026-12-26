import { useState, type ReactNode } from 'react';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { screen, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import type { api } from '@/shared/api/client';
import type {
  ReportCell,
  ReportTeamColumn,
  ReportTournamentInfo,
  RoundScorecard,
  WeeklyReport,
} from '@/shared/api/types';
import { nth } from '@/shared/test/nth';
import { makeLeaderboardEntry, makeRoundScorecard, makeWonLostTotals } from '@/shared/test/fixtures';
import { TAP_TARGET_CLASS } from '@/shared/components/formControls';
import { expectSharedColumnHeads } from '@/shared/test/columnHeads';
import { renderWithProviders } from '@/shared/test/renderWithProviders';
import { elapseFrames, freezeMotionClock, isGliding, stackByTreeIndex } from '@/shared/test/glide';
import type { ScorecardSource } from './RowScorecard';
import ScoreboardView from './ScoreboardView';

const scorecardsMock = vi.fn<typeof api.scorecards>();

vi.mock('@/shared/api/client', () => ({
  api: {
    scorecards: (seasonId: string, tournamentId: string, scorecardKey: string, live: boolean) =>
      scorecardsMock(seasonId, tournamentId, scorecardKey, live),
  },
  ApiError: class ApiError extends Error {},
}));

const SELECTION_KEY = 'selection';
const SCORECARD_SOURCE: ScorecardSource = {
  seasonId: 'sn-1',
  tournamentId: 'tn-1',
  live: false,
  reportUpdatedAt: 1,
};

function row(overrides: Partial<ReportCell> = {}): ReportCell {
  return {
    round: 1,
    golferName: 'Scottie Scheffler',
    golferId: 'g-1',
    positionStr: 'T1',
    finish: { position: 1, tied: true },
    earnings: 50,
    ownershipPct: 100,
    seasonEarnings: 50,
    seasonTopTens: 1,
    inField: false,
    ...overrides,
  };
}

function team(overrides: Partial<ReportTeamColumn> = {}): ReportTeamColumn {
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

const tiger = makeLeaderboardEntry({
  position: 3,
  scoreToPar: -8,
  players: [{ name: 'Tiger', teamNames: ['Aces'] }],
});
const rory = makeLeaderboardEntry({
  position: 5,
  scoreToPar: -6,
  players: [{ name: 'Rory', teamNames: ['Birdies'] }],
});
const phil = makeLeaderboardEntry({ position: 5, players: [{ name: 'Phil', teamNames: [] }] });
const mcIlroyAndLowry = makeLeaderboardEntry({
  scoreToPar: -28,
  players: [
    { name: 'McIlroy', teamNames: [] },
    { name: 'Lowry', teamNames: ['PAYRAY'] },
  ],
});

const roundUnderWay = [
  makeLeaderboardEntry({
    position: 1,
    players: [{ name: 'Finished', teamNames: [] }],
    currentRound: { type: 'finished' },
  }),
  makeLeaderboardEntry({
    position: 2,
    players: [{ name: 'Playing', teamNames: [] }],
    currentRound: { type: 'playing', holesPlayed: 7 },
  }),
  makeLeaderboardEntry({
    position: null,
    players: [{ name: 'Late Wave', teamNames: [] }],
    currentRound: { type: 'not_started', teeTime: '2026-02-12T16:42:00Z', zone: 'America/Los_Angeles' },
  }),
  makeLeaderboardEntry({
    position: null,
    players: [{ name: 'No Tee Time', teamNames: [] }],
    currentRound: null,
  }),
];

const NO_PROVIDERS = { withLeagueSeasonProvider: false };

function report(overrides: Partial<WeeklyReport> = {}): WeeklyReport {
  const teams = overrides.teams ?? [team({ teamId: 't-1', teamName: 'Aces', weeklyTotal: 25 })];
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
    weeklyStandings: teams.map((column) => column.teamId),
    sideBetStandings: teams.map((column) => column.teamId),
    ...overrides,
  };
}

function teamTable(): HTMLElement {
  return nth(screen.getAllByRole('table'), 0);
}

function phoneCards(): HTMLElement[] {
  return within(screen.getByRole('list', { name: 'Weekly results' })).getAllByRole('listitem');
}

function phoneCard(teamName: string): HTMLElement {
  const card = within(screen.getByRole('list', { name: 'Weekly results' }))
    .getByText(teamName)
    .closest('li');
  if (!card) throw new Error(`no phone card for ${teamName}`);
  return card;
}

function phoneDetailLine(teamName: string): HTMLElement {
  const line = within(phoneCard(teamName)).getByText(teamName).nextElementSibling;
  if (!(line instanceof HTMLElement)) throw new Error(`no detail line for ${teamName}`);
  return line;
}

function teamCell(teamName: string): HTMLElement {
  const cell = within(teamTable()).getByText(teamName).closest('td');
  if (!cell) throw new Error(`no team cell for ${teamName}`);
  return cell;
}

function golferLine(teamName: string): HTMLElement {
  const line = teamCell(teamName).children[1];
  if (!(line instanceof HTMLElement)) throw new Error(`no golfer line for ${teamName}`);
  return line;
}

function teamChips(leaderboardRow: HTMLElement): Element[] {
  const chips = nth(within(leaderboardRow).getAllByRole('cell'), 2).firstElementChild;
  return chips ? Array.from(chips.children) : [];
}

function leaderboardTable(): HTMLElement {
  return screen.getByRole('table', { name: 'Leaderboard' });
}

function leaderboardTableNames(): (string | null | undefined)[] {
  return within(leaderboardTable())
    .getAllByRole('row')
    .slice(1)
    .map((tableRow) => within(tableRow).getAllByRole('cell')[1]?.textContent);
}

function phoneLeaderboard(): HTMLElement {
  return screen.getByRole('list', { name: 'Leaderboard' });
}

// The list's own items only, not those of a scorecard's legend.
function phoneLeaderboardRows(): HTMLElement[] {
  return Array.from(phoneLeaderboard().children).filter((item) => item instanceof HTMLElement);
}

interface PhoneLeaderboardRow {
  position: Element | undefined;
  name: Element | null | undefined;
  chips: Element[];
  roundLine: Element | undefined;
  score: Element | undefined;
  thru: Element | undefined;
}

function phoneLeaderboardRow(item: HTMLElement): PhoneLeaderboardRow {
  const [position, middle, right] = Array.from(item.firstElementChild?.children ?? []);
  const [chips, roundLine] = Array.from(middle?.children[1]?.children ?? []);
  const [score, thru] = Array.from(right?.children ?? []);
  return {
    position,
    name: middle?.firstElementChild,
    chips: chips ? Array.from(chips.children) : [],
    roundLine,
    score,
    thru,
  };
}

function phoneTeamFilter(): HTMLElement {
  return screen.getByRole('combobox', { name: 'Team' });
}

interface RefetchingProps {
  first: WeeklyReport;
  second: WeeklyReport;
  /** Unset, the second report is a refetch of the first's selection. */
  secondSelectionKey?: string;
}

/** The leaderboard's filter outlives a refetch, so a team it names can drop out of the rows. */
function Refetching({ first, second, secondSelectionKey = SELECTION_KEY }: RefetchingProps): ReactNode {
  const [current, setCurrent] = useState({
    report: first,
    selectionKey: SELECTION_KEY,
    scorecardSource: SCORECARD_SOURCE,
  });
  return (
    <>
      <button
        type="button"
        onClick={() =>
          setCurrent({
            report: second,
            selectionKey: secondSelectionKey,
            scorecardSource: { ...SCORECARD_SOURCE, reportUpdatedAt: SCORECARD_SOURCE.reportUpdatedAt + 1 },
          })
        }
      >
        Refetch
      </button>
      <ScoreboardView
        selectionKey={current.selectionKey}
        scorecardSource={current.scorecardSource}
        myTeamName={null}
        report={current.report}
      />
    </>
  );
}

const WITH_MOTION = { ...NO_PROVIDERS, withMotionProvider: true };

async function renderRefetching(props: RefetchingProps): Promise<void> {
  stackByTreeIndex();
  freezeMotionClock();
  renderWithProviders(<Refetching {...props} />, WITH_MOTION);
  await elapseFrames();
}

async function refetch(): Promise<void> {
  await userEvent.click(screen.getByRole('button', { name: 'Refetch' }));
  await elapseFrames();
}

function closest(element: HTMLElement, selector: string): HTMLElement {
  const match = element.closest<HTMLElement>(selector);
  if (!match) throw new Error(`no ${selector} around ${element.textContent}`);
  return match;
}

describe('ScoreboardView', () => {
  it('shows the "Results finalized" banner for completed tournaments', () => {
    renderWithProviders(
      <ScoreboardView
        selectionKey={SELECTION_KEY}
        scorecardSource={SCORECARD_SOURCE}
        myTeamName={null}
        report={report()}
      />,
      NO_PROVIDERS,
    );
    expect(screen.getByText(/Results finalized/i)).toBeInTheDocument();
  });

  it('shows the in-progress banner for non-completed tournaments', () => {
    renderWithProviders(
      <ScoreboardView
        selectionKey={SELECTION_KEY}
        scorecardSource={SCORECARD_SOURCE}
        myTeamName={null}
        report={report({
          tournament: { ...report().tournament, status: 'in_progress' },
        })}
      />,
      NO_PROVIDERS,
    );
    expect(screen.getByText(/Tournament in progress/i)).toBeInTheDocument();
  });

  it('says play has not started in a neutral banner, still holding the slot, while awaiting tee-off', () => {
    renderWithProviders(
      <ScoreboardView
        selectionKey={SELECTION_KEY}
        scorecardSource={SCORECARD_SOURCE}
        myTeamName={null}
        report={report({
          tournament: { ...report().tournament, status: 'in_progress' },
          awaitingTeeOff: true,
        })}
        finalizeSlot={<button type="button">Manage player links</button>}
      />,
      NO_PROVIDERS,
    );
    const banner = screen.getByText("Play hasn't started — no scores yet");
    expect(banner.parentElement).not.toHaveClass('bg-semantic-warning-tint/40');
    expect(screen.queryByText(/Tournament in progress/i)).not.toBeInTheDocument();
    expect(screen.getByRole('button', { name: /Manage player links/i })).toBeInTheDocument();
  });

  it('renders a finalize slot inside the in-progress banner when provided', () => {
    renderWithProviders(
      <ScoreboardView
        selectionKey={SELECTION_KEY}
        scorecardSource={SCORECARD_SOURCE}
        myTeamName={null}
        report={report({
          tournament: { ...report().tournament, status: 'in_progress' },
        })}
        finalizeSlot={<button type="button">Finalize Results</button>}
      />,
      NO_PROVIDERS,
    );
    expect(screen.getByRole('button', { name: /Finalize Results/i })).toBeInTheDocument();
  });

  it('renders the slot it is given on a finalized tournament, leaving what it holds to the page', () => {
    renderWithProviders(
      <ScoreboardView
        selectionKey={SELECTION_KEY}
        scorecardSource={SCORECARD_SOURCE}
        myTeamName={null}
        report={report()}
        finalizeSlot={<button type="button">Manage player links</button>}
      />,
      NO_PROVIDERS,
    );
    expect(screen.getByText(/Results finalized/i)).toBeInTheDocument();
    expect(screen.getByRole('button', { name: /Manage player links/i })).toBeInTheDocument();
  });

  it("numbers the team rows in the server's weekly standings, even against their weekly totals", () => {
    renderWithProviders(
      <ScoreboardView
        selectionKey={SELECTION_KEY}
        scorecardSource={SCORECARD_SOURCE}
        myTeamName={null}
        report={report({
          teams: [
            team({ teamId: 't-1', teamName: 'Aces', weeklyTotal: 10, cells: [] }),
            team({ teamId: 't-2', teamName: 'Birdies', weeklyTotal: 30, cells: [] }),
            team({ teamId: 't-3', teamName: 'Cuts', weeklyTotal: -5, cells: [] }),
          ],
          weeklyStandings: ['t-3', 't-1', 't-2'],
        })}
      />,
      NO_PROVIDERS,
    );
    const teamRows = within(screen.getByRole('table')).getAllByRole('row').slice(1);
    const placings = teamRows.map((r) =>
      within(r)
        .getAllByRole('cell')
        .slice(0, 2)
        .map((c) => c.textContent),
    );
    expect(placings).toEqual([
      ['1', 'Cuts'],
      ['2', 'Aces'],
      ['3', 'Birdies'],
    ]);
  });

  it('renders the leaderboard the server sent, rostered and undrafted alike', () => {
    renderWithProviders(
      <ScoreboardView
        selectionKey={SELECTION_KEY}
        scorecardSource={SCORECARD_SOURCE}
        myTeamName={null}
        report={report({ liveLeaderboard: [tiger, phil] })}
      />,
      NO_PROVIDERS,
    );
    expect(screen.getByRole('heading', { name: /Leaderboard/i })).toBeInTheDocument();
    const leaderboard = leaderboardTable();
    const rows = within(leaderboard).getAllByRole('row').slice(1);
    expect(
      rows.map((r) =>
        within(r)
          .getAllByRole('cell')
          .slice(0, 4)
          .map((c) => c.textContent),
      ),
    ).toEqual([
      ['3', 'Tiger', 'Aces', '-8'],
      ['5', 'Phil', 'Undrafted', 'E'],
    ]);
  });

  it("keeps the server's leaderboard order rather than sorting by position", () => {
    renderWithProviders(
      <ScoreboardView
        selectionKey={SELECTION_KEY}
        scorecardSource={SCORECARD_SOURCE}
        myTeamName={null}
        report={report({ liveLeaderboard: [phil, tiger] })}
      />,
      NO_PROVIDERS,
    );
    const leaderboard = leaderboardTable();
    const rows = within(leaderboard).getAllByRole('row').slice(1);
    expect(rows.map((r) => within(r).getAllByRole('cell')[1]?.textContent)).toEqual(['Phil', 'Tiger']);
  });

  it('prints a dash for the position and score of a slot yet to tee off', () => {
    const lateWave = makeLeaderboardEntry({ position: null, scoreToPar: null });
    renderWithProviders(
      <ScoreboardView
        selectionKey={SELECTION_KEY}
        scorecardSource={SCORECARD_SOURCE}
        myTeamName={null}
        report={report({ liveLeaderboard: [lateWave] })}
      />,
      NO_PROVIDERS,
    );
    const leaderboard = leaderboardTable();
    const cells = within(nth(within(leaderboard).getAllByRole('row'), 1)).getAllByRole('cell');
    expect([nth(cells, 0), nth(cells, 3)].map((c) => c.textContent)).toEqual(['—', '—']);
  });

  it('prints round scores and the stroke total, and a dash for a round not yet played', () => {
    const leader = makeLeaderboardEntry({ scoreToPar: null, roundScores: [64, 68], totalStrokes: 132 });
    renderWithProviders(
      <ScoreboardView
        selectionKey={SELECTION_KEY}
        scorecardSource={SCORECARD_SOURCE}
        myTeamName={null}
        report={report({ liveLeaderboard: [leader] })}
      />,
      NO_PROVIDERS,
    );
    const leaderboard = leaderboardTable();
    const cells = within(nth(within(leaderboard).getAllByRole('row'), 1)).getAllByRole('cell');
    expect(cells.slice(3).map((c) => c.textContent)).toEqual(['—', '64', '68', '—', '—', '132']);
  });

  it('shows the won, lost and net the server totalled, not a sum of the team rows', () => {
    renderWithProviders(
      <ScoreboardView
        selectionKey={SELECTION_KEY}
        scorecardSource={SCORECARD_SOURCE}
        myTeamName={null}
        report={report({
          teams: [team({ weeklyTotal: 25 })],
          weeklyTotals: { won: 55, lost: -66, net: -11 },
        })}
      />,
      NO_PROVIDERS,
    );
    expect(screen.getByText('Won').parentElement).toHaveTextContent('+$55.00');
    expect(screen.getByText('Lost').parentElement).toHaveTextContent('\u2212$66.00');
    expect(screen.getByText('Net').parentElement).toHaveTextContent('\u2212$11.00');
  });

  it('makes rostered golfer names clickable when onGolferClick is provided', async () => {
    const onGolferClick = vi.fn();
    const user = userEvent.setup();
    renderWithProviders(
      <ScoreboardView
        selectionKey={SELECTION_KEY}
        scorecardSource={SCORECARD_SOURCE}
        myTeamName={null}
        report={report({
          teams: [
            team({
              teamName: 'Aces',
              cells: [row({ golferId: 'g-42', golferName: 'TeamGolfer' })],
            }),
          ],
        })}
        onGolferClick={onGolferClick}
      />,
      NO_PROVIDERS,
    );
    await user.click(within(teamTable()).getByRole('button', { name: 'TeamGolfer' }));
    expect(onGolferClick).toHaveBeenCalledWith('g-42');
  });

  it('gives each golfer name the tap-target height, however many share the cell', () => {
    renderWithProviders(
      <ScoreboardView
        selectionKey={SELECTION_KEY}
        scorecardSource={SCORECARD_SOURCE}
        myTeamName={null}
        report={report({
          teams: [
            team({
              cells: [
                row({ golferId: 'g-1', golferName: 'FirstGolfer' }),
                row({ round: 2, golferId: 'g-2', golferName: 'SecondGolfer' }),
              ],
            }),
          ],
        })}
        onGolferClick={vi.fn()}
      />,
      NO_PROVIDERS,
    );

    expect(within(teamTable()).getByRole('button', { name: 'FirstGolfer' })).toHaveClass(TAP_TARGET_CLASS);
    expect(within(teamTable()).getByRole('button', { name: 'SecondGolfer' })).toHaveClass(TAP_TARGET_CLASS);
  });

  it('renders golfer names as plain text when no onGolferClick is provided', () => {
    renderWithProviders(
      <ScoreboardView
        selectionKey={SELECTION_KEY}
        scorecardSource={SCORECARD_SOURCE}
        myTeamName={null}
        report={report({
          teams: [
            team({
              cells: [row({ golferId: 'g-1', golferName: 'PlainGolfer' })],
            }),
          ],
        })}
      />,
      NO_PROVIDERS,
    );
    expect(screen.queryByRole('button', { name: 'PlainGolfer' })).not.toBeInTheDocument();
    expect(within(teamTable()).getByText('PlainGolfer')).toBeInTheDocument();
  });

  it('hides the leaderboard section when the server sent no rows, whatever the cells hold', () => {
    renderWithProviders(
      <ScoreboardView
        selectionKey={SELECTION_KEY}
        scorecardSource={SCORECARD_SOURCE}
        myTeamName={null}
        report={report({ liveLeaderboard: [] })}
      />,
      NO_PROVIDERS,
    );
    expect(screen.queryByRole('heading', { name: /Leaderboard/i })).not.toBeInTheDocument();
    expect(screen.getByRole('table').closest('.grid')).toBeNull();
  });

  it('filters the leaderboard to rostered golfers on the selected team', async () => {
    const user = userEvent.setup();
    renderWithProviders(
      <ScoreboardView
        selectionKey={SELECTION_KEY}
        scorecardSource={SCORECARD_SOURCE}
        myTeamName={null}
        report={report({ liveLeaderboard: [tiger, rory, phil] })}
      />,
      NO_PROVIDERS,
    );

    await user.selectOptions(screen.getByLabelText(/Filter leaderboard by team/i), 'Aces');

    const leaderboard = leaderboardTable();
    const rows = within(leaderboard).getAllByRole('row').slice(1);
    expect(rows).toHaveLength(1);
    expect(within(nth(rows, 0)).getByText('Tiger')).toBeInTheDocument();
  });

  it('offers Undrafted on the leaderboard filter when undrafted golfers are present', async () => {
    const user = userEvent.setup();
    renderWithProviders(
      <ScoreboardView
        selectionKey={SELECTION_KEY}
        scorecardSource={SCORECARD_SOURCE}
        myTeamName={null}
        report={report({ liveLeaderboard: [tiger, phil] })}
      />,
      NO_PROVIDERS,
    );

    await user.selectOptions(screen.getByLabelText(/Filter leaderboard by team/i), 'Undrafted');

    const leaderboard = leaderboardTable();
    const rows = within(leaderboard).getAllByRole('row').slice(1);
    expect(rows).toHaveLength(1);
    expect(within(nth(rows, 0)).getByText('Phil')).toBeInTheDocument();
  });

  it('offers no Undrafted option when every leaderboard player is rostered', () => {
    renderWithProviders(
      <ScoreboardView
        selectionKey={SELECTION_KEY}
        scorecardSource={SCORECARD_SOURCE}
        myTeamName={null}
        report={report({ liveLeaderboard: [tiger, rory] })}
      />,
      NO_PROVIDERS,
    );
    const options = within(screen.getByLabelText(/Filter leaderboard by team/i)).getAllByRole('option');
    expect(options.map((o) => o.textContent)).toEqual(['Team', 'Aces', 'Birdies']);
  });

  it('omits the T prefix on a solo position in the golfer line', () => {
    renderWithProviders(
      <ScoreboardView
        selectionKey={SELECTION_KEY}
        scorecardSource={SCORECARD_SOURCE}
        myTeamName={null}
        report={report({
          teams: [
            team({
              teamName: 'Aces',
              cells: [
                row({
                  golferId: 'g-1',
                  golferName: 'FITZPATRICK',
                  positionStr: '1',
                  finish: { position: 1, tied: false },
                  earnings: 18,
                }),
              ],
            }),
          ],
        })}
      />,
      NO_PROVIDERS,
    );

    expect(golferLine('Aces')).toHaveTextContent(/^FITZPATRICK 1 \+\$18\.00$/);
  });

  it("prints a tied golfer's T, a split one's share, and a dot between golfers in the golfer line", () => {
    renderWithProviders(
      <ScoreboardView
        selectionKey={SELECTION_KEY}
        scorecardSource={SCORECARD_SOURCE}
        myTeamName={null}
        report={report({
          teams: [
            team({
              teamName: 'Aces',
              cells: [
                row({
                  golferId: 'g-1',
                  golferName: 'MORIKAWA',
                  positionStr: 'T4',
                  finish: { position: 4, tied: true },
                  earnings: 7,
                  ownershipPct: 50,
                }),
                row({
                  round: 2,
                  golferId: 'g-2',
                  golferName: 'SCHAUFFELE',
                  positionStr: '9',
                  finish: { position: 9, tied: false },
                  earnings: 2.5,
                }),
              ],
            }),
          ],
        })}
        onGolferClick={vi.fn()}
      />,
      NO_PROVIDERS,
    );

    const line = golferLine('Aces');
    expect(line).toHaveTextContent(/^MORIKAWA T4 \+\$7\.00 \(50%\) · SCHAUFFELE 9 \+\$2\.50$/);
    expect(line).toHaveClass('text-ink-muted');
    expect(within(line).getByRole('button', { name: 'MORIKAWA' })).toHaveClass(TAP_TARGET_CLASS);
  });

  it('sets the golfer line in the team cell, under the team name', () => {
    renderWithProviders(
      <ScoreboardView
        selectionKey={SELECTION_KEY}
        scorecardSource={SCORECARD_SOURCE}
        myTeamName={null}
        report={report()}
        onGolferClick={vi.fn()}
      />,
      NO_PROVIDERS,
    );

    const name = within(teamTable()).getByText('Aces');
    expect(name).toHaveClass('font-display', 'font-bold', 'text-lg', 'uppercase', 'text-ink');
    expect(name.nextElementSibling).toBe(golferLine('Aces'));
    expect(within(teamCell('Aces')).getByRole('button', { name: 'Scottie Scheffler' })).toBeInTheDocument();
  });

  it('gives a team no golfer line when no golfer of its was paid', () => {
    renderWithProviders(
      <ScoreboardView
        selectionKey={SELECTION_KEY}
        scorecardSource={SCORECARD_SOURCE}
        myTeamName={null}
        report={report({ teams: [team({ cells: [] })] })}
      />,
      NO_PROVIDERS,
    );

    const cell = teamCell('Aces');
    expect(cell.children).toHaveLength(1);
    expect(cell).toHaveTextContent(/^Aces$/);
  });

  it('shows the whole leaderboard again when the filter is set back to Team', async () => {
    const user = userEvent.setup();
    renderWithProviders(
      <ScoreboardView
        selectionKey={SELECTION_KEY}
        scorecardSource={SCORECARD_SOURCE}
        myTeamName={null}
        report={report({ liveLeaderboard: [tiger, rory] })}
      />,
      NO_PROVIDERS,
    );

    const select = screen.getByLabelText(/Filter leaderboard by team/i);
    await user.selectOptions(select, 'Aces');
    await user.selectOptions(select, 'Team');

    const leaderboard = leaderboardTable();
    expect(within(leaderboard).getAllByRole('row').slice(1)).toHaveLength(2);
  });

  it('renders a pair as one row, its names slash-joined and a chip per partner in player order', () => {
    renderWithProviders(
      <ScoreboardView
        selectionKey={SELECTION_KEY}
        scorecardSource={SCORECARD_SOURCE}
        myTeamName={null}
        report={report({ liveLeaderboard: [mcIlroyAndLowry] })}
      />,
      NO_PROVIDERS,
    );

    const leaderboard = leaderboardTable();
    const rows = within(leaderboard).getAllByRole('row').slice(1);
    expect(rows).toHaveLength(1);
    expect(within(nth(rows, 0)).getByText('McIlroy / Lowry')).toBeInTheDocument();
    expect(teamChips(nth(rows, 0)).map((chip) => chip.textContent)).toEqual(['Undrafted', 'PAYRAY']);
  });

  it('outlines the Undrafted chip and fills a team chip', () => {
    renderWithProviders(
      <ScoreboardView
        selectionKey={SELECTION_KEY}
        scorecardSource={SCORECARD_SOURCE}
        myTeamName={null}
        report={report({ liveLeaderboard: [mcIlroyAndLowry] })}
      />,
      NO_PROVIDERS,
    );

    const [undrafted, payray] = teamChips(nth(within(leaderboardTable()).getAllByRole('row'), 1));
    expect(undrafted).toHaveClass('border-hairline-strong', 'text-ink-muted');
    expect(payray).toHaveClass('bg-surface-raised', 'text-ink-body');
  });

  it("fills the chosen team's chip navy, in the table and the phone list, and no other", () => {
    renderWithProviders(
      <ScoreboardView
        selectionKey={SELECTION_KEY}
        scorecardSource={SCORECARD_SOURCE}
        myTeamName="birdies"
        report={report({ liveLeaderboard: [tiger, rory] })}
      />,
      NO_PROVIDERS,
    );

    const rows = within(leaderboardTable()).getAllByRole('row');
    expect(nth(teamChips(nth(rows, 2)), 0)).toHaveClass('bg-chrome', 'text-on-chrome');
    expect(nth(teamChips(nth(rows, 1)), 0)).toHaveClass('bg-surface-raised', 'text-ink-body');
    const phoneList = screen.getByRole('list', { name: 'Leaderboard' });
    expect(within(phoneList).getByText('Birdies')).toHaveClass('bg-chrome', 'text-on-chrome');
    expect(within(phoneList).getByText('Aces')).toHaveClass('bg-surface-raised');
  });

  it('gives a golfer split across teams a chip for every team', () => {
    const rahm = makeLeaderboardEntry({ players: [{ name: 'Rahm', teamNames: ['Aces', 'Birdies'] }] });
    renderWithProviders(
      <ScoreboardView
        selectionKey={SELECTION_KEY}
        scorecardSource={SCORECARD_SOURCE}
        myTeamName={null}
        report={report({ liveLeaderboard: [rahm] })}
      />,
      NO_PROVIDERS,
    );

    const rahmRow = screen.getByRole('row', { name: /Rahm/ });
    expect(teamChips(rahmRow).map((chip) => chip.textContent)).toEqual(['Aces', 'Birdies']);
  });

  it('filter by a single team name matches pair rows where that team rostered one partner', async () => {
    const user = userEvent.setup();
    renderWithProviders(
      <ScoreboardView
        selectionKey={SELECTION_KEY}
        scorecardSource={SCORECARD_SOURCE}
        myTeamName={null}
        report={report({ liveLeaderboard: [mcIlroyAndLowry, phil] })}
      />,
      NO_PROVIDERS,
    );

    await user.selectOptions(screen.getByLabelText(/Filter leaderboard by team/i), 'PAYRAY');
    const leaderboard = leaderboardTable();
    const rows = within(leaderboard).getAllByRole('row').slice(1);
    expect(rows).toHaveLength(1);
    expect(within(nth(rows, 0)).getByText('McIlroy / Lowry')).toBeInTheDocument();
  });

  it('sets a rostered leaderboard row in no success wash or success ink', () => {
    renderWithProviders(
      <ScoreboardView
        selectionKey={SELECTION_KEY}
        scorecardSource={SCORECARD_SOURCE}
        myTeamName={null}
        report={report({ liveLeaderboard: [tiger, phil] })}
      />,
      NO_PROVIDERS,
    );

    const tigerRow = screen.getByRole('row', { name: /Tiger/ });
    expect(tigerRow.className).not.toMatch(/semantic-success/);
    for (const element of tigerRow.querySelectorAll('*')) {
      expect(element.getAttribute('class') ?? '').not.toMatch(/semantic-success/);
    }
  });

  it('sets Score and Tot in semibold and the rounds in muted ink', () => {
    const leader = makeLeaderboardEntry({ scoreToPar: -8, roundScores: [64, 68, 70, 66], totalStrokes: 268 });
    renderWithProviders(
      <ScoreboardView
        selectionKey={SELECTION_KEY}
        scorecardSource={SCORECARD_SOURCE}
        myTeamName={null}
        report={report({ liveLeaderboard: [leader] })}
      />,
      NO_PROVIDERS,
    );

    const cells = within(nth(within(leaderboardTable()).getAllByRole('row'), 1)).getAllByRole('cell');
    expect(nth(cells, 3)).toHaveClass('font-semibold');
    expect(nth(cells, 8)).toHaveClass('font-semibold');
    for (const round of cells.slice(4, 8)) expect(round).toHaveClass('text-ink-muted');
  });

  it('sets a Thru column after Score: F, the holes played, the tee time, or a dash', () => {
    renderWithProviders(
      <ScoreboardView
        selectionKey={SELECTION_KEY}
        scorecardSource={SCORECARD_SOURCE}
        myTeamName={null}
        report={report({ liveLeaderboard: roundUnderWay })}
      />,
      NO_PROVIDERS,
    );

    const headings = within(leaderboardTable()).getAllByRole('columnheader');
    const rows = within(leaderboardTable()).getAllByRole('row').slice(1);
    expect(nth(headings, 4)).toHaveTextContent('Thru');
    expect(rows.map((line) => nth(within(line).getAllByRole('cell'), 4).textContent)).toEqual([
      'F',
      '7',
      expect.stringMatching(/^8:42\sAM PT$/),
      '—',
    ]);
  });

  it('leaves the Thru column out when no golfer has a round under way', () => {
    renderWithProviders(
      <ScoreboardView
        selectionKey={SELECTION_KEY}
        scorecardSource={SCORECARD_SOURCE}
        myTeamName={null}
        report={report({ liveLeaderboard: [tiger] })}
      />,
      NO_PROVIDERS,
    );

    expect(within(leaderboardTable()).queryByRole('columnheader', { name: 'Thru' })).not.toBeInTheDocument();
  });

  it('opens the leaderboard card with a header band naming the tournament', () => {
    renderWithProviders(
      <ScoreboardView
        selectionKey={SELECTION_KEY}
        scorecardSource={SCORECARD_SOURCE}
        myTeamName={null}
        report={report({ liveLeaderboard: [tiger] })}
      />,
      NO_PROVIDERS,
    );

    const band = screen.getByRole('heading', { name: 'Leaderboard' }).parentElement;
    expect(band).toHaveClass('bg-header-band', 'text-on-fill');
    expect(band).toHaveTextContent(/^LeaderboardSample Open$/);
    expect(band?.parentElement).toHaveClass('bg-surface-card');
  });

  it('opens the band with the heading alone when the tournament has no name', () => {
    const unnamed = report({ liveLeaderboard: [tiger] });
    renderWithProviders(
      <ScoreboardView
        selectionKey={SELECTION_KEY}
        scorecardSource={SCORECARD_SOURCE}
        myTeamName={null}
        report={{ ...unnamed, tournament: { ...unnamed.tournament, name: null } }}
      />,
      NO_PROVIDERS,
    );

    const band = screen.getByRole('heading', { name: 'Leaderboard' }).parentElement;
    expect(band?.children).toHaveLength(1);
  });

  it('sets the teams beside the leaderboard card from xl, the teams first', () => {
    renderWithProviders(
      <ScoreboardView
        selectionKey={SELECTION_KEY}
        scorecardSource={SCORECARD_SOURCE}
        myTeamName={null}
        report={report({ liveLeaderboard: [tiger] })}
      />,
      NO_PROVIDERS,
    );

    const card = screen.getByRole('heading', { name: 'Leaderboard' }).closest('.bg-surface-card');
    const columns = card?.parentElement;
    expect(columns).toHaveClass('grid', 'grid-cols-1', 'xl:grid-cols-[minmax(530px,1fr)_minmax(44%,min-content)]');
    expect(columns?.firstElementChild).toContainElement(nth(screen.getAllByRole('table'), 0));
    expect(columns?.lastElementChild).toBe(card);
  });

  it('sets each team as a white card between its position and money boxes, with no row hover', () => {
    renderWithProviders(
      <ScoreboardView
        selectionKey={SELECTION_KEY}
        scorecardSource={SCORECARD_SOURCE}
        myTeamName={null}
        report={report()}
      />,
      NO_PROVIDERS,
    );

    expect(screen.getByRole('table')).toHaveClass('border-separate', 'border-spacing-y-1');
    const row = screen.getByRole('row', { name: /Aces/ });
    expect(row).toHaveClass('h-11');
    expect(row.className).not.toMatch(/hover:/);
    const [, name, topTen] = within(row).getAllByRole('cell');
    for (const cardCell of [name, topTen]) expect(cardCell).toHaveClass('bg-surface-card');
  });

  it('boxes the first position in gold and every other in navy', () => {
    renderWithProviders(
      <ScoreboardView
        selectionKey={SELECTION_KEY}
        scorecardSource={SCORECARD_SOURCE}
        myTeamName={null}
        report={report({
          teams: [
            team({ teamId: 't-1', teamName: 'Aces' }),
            team({ teamId: 't-2', teamName: 'Birdies' }),
            team({ teamId: 't-3', teamName: 'Cuts' }),
          ],
        })}
      />,
      NO_PROVIDERS,
    );

    const positions = within(screen.getByRole('table'))
      .getAllByRole('row')
      .slice(1)
      .map((teamRow) => within(teamRow).getAllByRole('cell')[0]);
    expect(positions[0]).toHaveClass('bg-gold');
    expect(positions[1]).toHaveClass('bg-position-fill');
    expect(positions[2]).toHaveClass('bg-position-fill');
  });

  it('fills each Weekly +/- box with the tone its cents print, and leaves Top 10 Earnings in the table ink', () => {
    renderWithProviders(
      <ScoreboardView
        selectionKey={SELECTION_KEY}
        scorecardSource={SCORECARD_SOURCE}
        myTeamName={null}
        report={report({
          teams: [
            team({ teamId: 't-1', teamName: 'Aces', weeklyTotal: 0.4 }),
            team({ teamId: 't-2', teamName: 'Birdies', weeklyTotal: -0.01 }),
            team({ teamId: 't-3', teamName: 'Cuts', weeklyTotal: 0.004 }),
          ],
        })}
      />,
      NO_PROVIDERS,
    );

    expect(within(screen.getByRole('row', { name: /Aces/ })).getByText('+$0.40')).toHaveClass('bg-money-up-fill');
    expect(within(screen.getByRole('row', { name: /Birdies/ })).getByText('−$0.01')).toHaveClass('bg-money-down-fill');
    expect(within(screen.getByRole('row', { name: /Cuts/ })).getByText('$0')).toHaveClass('bg-money-even-fill');
    expect(within(screen.getByRole('row', { name: /Aces/ })).getByText('+$1.00').className).not.toMatch(
      /text-semantic-|text-ink-soft|bg-money-/,
    );
  });

  it('tones the won, lost and net chips by the sign they print, a zero Won gray', () => {
    renderWithProviders(
      <ScoreboardView
        selectionKey={SELECTION_KEY}
        scorecardSource={SCORECARD_SOURCE}
        myTeamName={null}
        report={report({ weeklyTotals: { won: 0, lost: -66, net: -66 } })}
      />,
      NO_PROVIDERS,
    );
    expect(screen.getByText('Won').nextSibling).toHaveClass('text-ink-soft');
    expect(screen.getByText('Lost').nextSibling).toHaveClass('text-semantic-danger');
    expect(screen.getByText('Net').nextSibling).toHaveClass('text-semantic-danger');
  });

  it('sets every column head in the shared column-header type', () => {
    renderWithProviders(
      <ScoreboardView
        selectionKey={SELECTION_KEY}
        scorecardSource={SCORECARD_SOURCE}
        myTeamName={null}
        report={report({ liveLeaderboard: [tiger] })}
      />,
      NO_PROVIDERS,
    );
    expectSharedColumnHeads(2);
  });

  describe("the visitor's own team", () => {
    const threeTeams = [
      team({ teamId: 't-1', teamName: 'Aces', cells: [] }),
      team({ teamId: 't-2', teamName: 'Birdies', cells: [] }),
      team({ teamId: 't-3', teamName: 'Cuts', cells: [] }),
    ];
    const inProgress: ReportTournamentInfo = { ...report().tournament, status: 'in_progress' };
    const phases = [
      ['live', report({ teams: threeTeams, tournament: inProgress })],
      ['before tee-off', report({ teams: threeTeams, tournament: inProgress, awaitingTeeOff: true })],
    ] as const;

    function teamRow(teamName: string): HTMLElement {
      const tableRow = teamCell(teamName).closest('tr');
      if (!tableRow) throw new Error(`no table row for ${teamName}`);
      return tableRow;
    }

    it.each(phases)('tags its card and its table row and no other, %s', (_phase, scoreboard) => {
      renderWithProviders(
        <ScoreboardView
          selectionKey={SELECTION_KEY}
          scorecardSource={SCORECARD_SOURCE}
          myTeamName="birdies"
          report={scoreboard}
        />,
        NO_PROVIDERS,
      );

      expect(within(phoneCard('Birdies')).getByText('your team')).toBeInTheDocument();
      expect(within(teamRow('Birdies')).getByText('your team')).toBeInTheDocument();
      expect(screen.getAllByText('your team')).toHaveLength(2);
    });

    // Styling alone, so the classes are what there is to assert.
    it.each(phases)('rings its row in gold and fills its card and team cell pale gold, %s', (_phase, scoreboard) => {
      renderWithProviders(
        <ScoreboardView
          selectionKey={SELECTION_KEY}
          scorecardSource={SCORECARD_SOURCE}
          myTeamName="Birdies"
          report={scoreboard}
        />,
        NO_PROVIDERS,
      );

      expect(teamRow('Birdies')).toHaveClass('outline-2', '-outline-offset-2', 'outline-gold');
      expect(teamCell('Birdies')).toHaveClass('bg-my-team');
      expect(phoneCard('Birdies')).toHaveClass('bg-my-team', 'ring-gold');
      expect(teamRow('Aces')).not.toHaveClass('outline-2');
      expect(teamCell('Aces')).toHaveClass('bg-surface-card');
    });

    it.each(phases)('marks nothing when no team is chosen, %s', (_phase, scoreboard) => {
      renderWithProviders(
        <ScoreboardView
          selectionKey={SELECTION_KEY}
          scorecardSource={SCORECARD_SOURCE}
          myTeamName={null}
          report={scoreboard}
        />,
        NO_PROVIDERS,
      );

      expect(screen.queryByText('your team')).toBeNull();
      expect(phoneCard('Birdies')).not.toHaveClass('bg-my-team');
    });
  });

  describe('on a phone', () => {
    const threeTeams = [
      team({ teamId: 't-1', teamName: 'Aces', weeklyTotal: 0.4 }),
      team({ teamId: 't-2', teamName: 'Birdies', weeklyTotal: -0.01, cells: [] }),
      team({ teamId: 't-3', teamName: 'Cuts', weeklyTotal: 0.004, cells: [] }),
    ];

    it('shows the cards below sm and the team table from sm up', () => {
      renderWithProviders(
        <ScoreboardView
          selectionKey={SELECTION_KEY}
          scorecardSource={SCORECARD_SOURCE}
          myTeamName={null}
          report={report()}
        />,
        NO_PROVIDERS,
      );

      expect(screen.getByRole('list', { name: 'Weekly results' })).toHaveClass('sm:hidden');
      expect(teamTable().parentElement).toHaveClass('hidden', 'sm:block');
    });

    it("sets a card per team in the server's weekly standings", () => {
      renderWithProviders(
        <ScoreboardView
          selectionKey={SELECTION_KEY}
          scorecardSource={SCORECARD_SOURCE}
          myTeamName={null}
          report={report({ teams: threeTeams, weeklyStandings: ['t-3', 't-1', 't-2'] })}
        />,
        NO_PROVIDERS,
      );

      const placings = phoneCards().map((card) => {
        const [position, middle] = Array.from(card.children);
        return [position?.textContent, middle?.firstElementChild?.textContent];
      });
      expect(placings).toEqual([
        ['1', 'Cuts'],
        ['2', 'Aces'],
        ['3', 'Birdies'],
      ]);
    });

    it('boxes the first position in gold and every other in navy', () => {
      renderWithProviders(
        <ScoreboardView
          selectionKey={SELECTION_KEY}
          scorecardSource={SCORECARD_SOURCE}
          myTeamName={null}
          report={report({ teams: threeTeams })}
        />,
        NO_PROVIDERS,
      );

      const positions = phoneCards().map((card) => card.firstElementChild);
      expect(positions[0]).toHaveClass('bg-gold');
      expect(positions[1]).toHaveClass('bg-position-fill');
      expect(positions[2]).toHaveClass('bg-position-fill');
      expect(positions[1]).not.toHaveClass('bg-gold');
    });

    it("prints the team's paid golfers under its name, each name a tap-target button", async () => {
      const onGolferClick = vi.fn();
      const user = userEvent.setup();
      renderWithProviders(
        <ScoreboardView
          selectionKey={SELECTION_KEY}
          scorecardSource={SCORECARD_SOURCE}
          myTeamName={null}
          report={report({
            teams: [
              team({
                teamName: 'Aces',
                cells: [
                  row({
                    golferId: 'g-1',
                    golferName: 'MORIKAWA',
                    finish: { position: 4, tied: true },
                    earnings: 7,
                    ownershipPct: 50,
                  }),
                  row({
                    round: 2,
                    golferId: 'g-2',
                    golferName: 'SCHAUFFELE',
                    finish: { position: 9, tied: false },
                    earnings: 2.5,
                  }),
                ],
              }),
            ],
          })}
          onGolferClick={onGolferClick}
        />,
        NO_PROVIDERS,
      );

      const line = phoneDetailLine('Aces');
      expect(line).toHaveTextContent(/^MORIKAWA T4 \+\$7\.00 \(50%\) · SCHAUFFELE 9 \+\$2\.50$/);
      const button = within(line).getByRole('button', { name: 'SCHAUFFELE' });
      expect(button).toHaveClass(TAP_TARGET_CLASS);
      await user.click(button);
      expect(onGolferClick).toHaveBeenCalledWith('g-2');
    });

    it('says a team with no paid golfer has none in the top 10, where the table leaves the cell bare', () => {
      renderWithProviders(
        <ScoreboardView
          selectionKey={SELECTION_KEY}
          scorecardSource={SCORECARD_SOURCE}
          myTeamName={null}
          report={report({ teams: [team({ cells: [] })] })}
        />,
        NO_PROVIDERS,
      );

      expect(phoneDetailLine('Aces')).toHaveTextContent(/^No golfers in the top 10$/);
      expect(teamCell('Aces')).toHaveTextContent(/^Aces$/);
    });

    it('fills each Weekly +/- box with the tone its cents print', () => {
      renderWithProviders(
        <ScoreboardView
          selectionKey={SELECTION_KEY}
          scorecardSource={SCORECARD_SOURCE}
          myTeamName={null}
          report={report({ teams: threeTeams })}
        />,
        NO_PROVIDERS,
      );

      expect(within(phoneCard('Aces')).getByText('+$0.40')).toHaveClass('bg-money-up-fill', 'rounded-r');
      expect(within(phoneCard('Birdies')).getByText('\u2212$0.01')).toHaveClass('bg-money-down-fill');
      expect(within(phoneCard('Cuts')).getByText('$0')).toHaveClass('bg-money-even-fill');
    });
  });
  describe('the leaderboard on a phone', () => {
    const unplacedLate = makeLeaderboardEntry({
      position: null,
      scoreToPar: null,
      players: [{ name: 'Late Wave', teamNames: [] }],
    });
    const unplacedLater = makeLeaderboardEntry({
      position: null,
      scoreToPar: null,
      players: [{ name: 'Later Wave', teamNames: ['Aces'] }],
    });

    it('shows the rows and their team filter below sm and the table from sm up', () => {
      renderWithProviders(
        <ScoreboardView
          selectionKey={SELECTION_KEY}
          scorecardSource={SCORECARD_SOURCE}
          myTeamName={null}
          report={report({ liveLeaderboard: [tiger] })}
        />,
        NO_PROVIDERS,
      );

      const phoneOnly = phoneLeaderboard().parentElement;
      expect(phoneOnly).toHaveClass('sm:hidden');
      expect(phoneOnly).toContainElement(phoneTeamFilter());
      expect(leaderboardTable().parentElement).toHaveClass('hidden', 'sm:block', 'overflow-x-auto');
      expect(leaderboardTable()).toHaveClass('min-w-[480px]');
    });

    it("sets a row per entry in the server's order, the unplaced last, each its position, name and score", () => {
      renderWithProviders(
        <ScoreboardView
          selectionKey={SELECTION_KEY}
          scorecardSource={SCORECARD_SOURCE}
          myTeamName={null}
          report={report({ liveLeaderboard: [tiger, rory, unplacedLate, unplacedLater] })}
        />,
        NO_PROVIDERS,
      );

      const rows = phoneLeaderboardRows().map(phoneLeaderboardRow);
      expect(rows.map((r) => [r.position?.textContent, r.name?.textContent, r.score?.textContent])).toEqual([
        ['3', 'Tiger', '-8'],
        ['5', 'Rory', '-6'],
        ['—', 'Late Wave', '—'],
        ['—', 'Later Wave', '—'],
      ]);
    });

    it('sets the position muted in a fixed column, the name truncating, and the score semibold', () => {
      renderWithProviders(
        <ScoreboardView
          selectionKey={SELECTION_KEY}
          scorecardSource={SCORECARD_SOURCE}
          myTeamName={null}
          report={report({ liveLeaderboard: [tiger] })}
        />,
        NO_PROVIDERS,
      );

      const { position, name, score } = phoneLeaderboardRow(nth(phoneLeaderboardRows(), 0));
      expect(position).toHaveClass('w-8', 'shrink-0', 'text-ink-muted', 'tabular-nums');
      expect(name).toHaveClass('truncate', 'text-ink');
      expect(name?.parentElement).toHaveClass('min-w-0', 'flex-1');
      expect(score).toHaveClass('font-semibold');
      expect(score?.parentElement).toHaveClass('shrink-0', 'tabular-nums');
      expect(phoneLeaderboard()).toHaveClass('divide-y', 'divide-hairline-soft');
    });

    it("sets each golfer's tee time, holes played or F under the score, and nothing where there is none", () => {
      renderWithProviders(
        <ScoreboardView
          selectionKey={SELECTION_KEY}
          scorecardSource={SCORECARD_SOURCE}
          myTeamName={null}
          report={report({ liveLeaderboard: roundUnderWay })}
        />,
        NO_PROVIDERS,
      );

      const thrus = phoneLeaderboardRows().map((item) => phoneLeaderboardRow(item).thru?.textContent);
      expect(thrus).toEqual(['F', 'Thru 7', expect.stringMatching(/^8:42\sAM PT$/), undefined]);
    });

    it('gives a pair a chip per partner, the undrafted one outlined, and a split golfer a chip per team', () => {
      const rahm = makeLeaderboardEntry({ players: [{ name: 'Rahm', teamNames: ['Aces', 'Birdies'] }] });
      renderWithProviders(
        <ScoreboardView
          selectionKey={SELECTION_KEY}
          scorecardSource={SCORECARD_SOURCE}
          myTeamName={null}
          report={report({ liveLeaderboard: [mcIlroyAndLowry, rahm] })}
        />,
        NO_PROVIDERS,
      );

      const [pair, split] = phoneLeaderboardRows().map(phoneLeaderboardRow);
      expect(pair?.chips.map((chip) => chip.textContent)).toEqual(['Undrafted', 'PAYRAY']);
      expect(pair?.chips[0]).toHaveClass('border-hairline-strong', 'text-ink-muted');
      expect(split?.chips.map((chip) => chip.textContent)).toEqual(['Aces', 'Birdies']);
    });

    it('prints the rounds played and the total beside the chips, in muted figures', () => {
      const leader = makeLeaderboardEntry({ roundScores: [68, 70], totalStrokes: 138 });
      renderWithProviders(
        <ScoreboardView
          selectionKey={SELECTION_KEY}
          scorecardSource={SCORECARD_SOURCE}
          myTeamName={null}
          report={report({ liveLeaderboard: [leader] })}
        />,
        NO_PROVIDERS,
      );

      const { roundLine } = phoneLeaderboardRow(nth(phoneLeaderboardRows(), 0));
      expect(roundLine).toHaveTextContent(/^R1 68 · R2 70 · Tot 138$/);
      expect(roundLine).toHaveClass('text-xs', 'text-ink-muted', 'tabular-nums');
    });

    it('shows a competitor yet to tee off with chips alone', () => {
      renderWithProviders(
        <ScoreboardView
          selectionKey={SELECTION_KEY}
          scorecardSource={SCORECARD_SOURCE}
          myTeamName={null}
          report={report({ liveLeaderboard: [unplacedLate] })}
        />,
        NO_PROVIDERS,
      );

      const { chips, roundLine } = phoneLeaderboardRow(nth(phoneLeaderboardRows(), 0));
      expect(chips.map((chip) => chip.textContent)).toEqual(['Undrafted']);
      expect(roundLine).toBeUndefined();
    });

    it('offers every team and Undrafted after All teams', () => {
      renderWithProviders(
        <ScoreboardView
          selectionKey={SELECTION_KEY}
          scorecardSource={SCORECARD_SOURCE}
          myTeamName={null}
          report={report({ liveLeaderboard: [tiger, rory, phil] })}
        />,
        NO_PROVIDERS,
      );

      const options = within(phoneTeamFilter()).getAllByRole('option');
      expect(options.map((option) => option.textContent)).toEqual(['All teams', 'Aces', 'Birdies', 'Undrafted']);
    });

    it('filters both the rows and the table by the phone select, and the header filter follows it', async () => {
      const user = userEvent.setup();
      renderWithProviders(
        <ScoreboardView
          selectionKey={SELECTION_KEY}
          scorecardSource={SCORECARD_SOURCE}
          myTeamName={null}
          report={report({ liveLeaderboard: [tiger, rory, phil] })}
        />,
        NO_PROVIDERS,
      );

      await user.selectOptions(phoneTeamFilter(), 'Aces');

      expect(phoneLeaderboardRows().map((item) => phoneLeaderboardRow(item).name?.textContent)).toEqual(['Tiger']);
      expect(leaderboardTableNames()).toEqual(['Tiger']);
      expect(screen.getByLabelText(/Filter leaderboard by team/i)).toHaveValue('Aces');
    });

    it('filters both lists to the rows with an undrafted player when Undrafted is picked', async () => {
      const user = userEvent.setup();
      renderWithProviders(
        <ScoreboardView
          selectionKey={SELECTION_KEY}
          scorecardSource={SCORECARD_SOURCE}
          myTeamName={null}
          report={report({ liveLeaderboard: [tiger, mcIlroyAndLowry, rory, phil] })}
        />,
        NO_PROVIDERS,
      );

      await user.selectOptions(phoneTeamFilter(), 'Undrafted');

      const phoneNames = phoneLeaderboardRows().map((item) => phoneLeaderboardRow(item).name?.textContent);
      expect(phoneNames).toEqual(['McIlroy / Lowry', 'Phil']);
      expect(leaderboardTableNames()).toEqual(['McIlroy / Lowry', 'Phil']);
    });

    it('shows every row again when All teams is picked back', async () => {
      const user = userEvent.setup();
      renderWithProviders(
        <ScoreboardView
          selectionKey={SELECTION_KEY}
          scorecardSource={SCORECARD_SOURCE}
          myTeamName={null}
          report={report({ liveLeaderboard: [tiger, rory] })}
        />,
        NO_PROVIDERS,
      );

      await user.selectOptions(phoneTeamFilter(), 'Aces');
      await user.selectOptions(phoneTeamFilter(), 'All teams');

      expect(phoneLeaderboardRows()).toHaveLength(2);
    });

    it('says no player matches in place of the rows when the filter leaves none', async () => {
      const user = userEvent.setup();
      renderWithProviders(
        <Refetching first={report({ liveLeaderboard: [tiger, rory] })} second={report({ liveLeaderboard: [rory] })} />,
        NO_PROVIDERS,
      );

      await user.selectOptions(phoneTeamFilter(), 'Aces');
      await user.click(screen.getByRole('button', { name: 'Refetch' }));

      expect(screen.queryByRole('list', { name: 'Leaderboard' })).not.toBeInTheDocument();
      const phoneMessage = screen
        .getAllByText('No players match this filter.')
        .filter((message) => !leaderboardTable().contains(message));
      expect(phoneMessage).toHaveLength(1);
      expect(nth(phoneMessage, 0).parentElement).toHaveClass('sm:hidden');
    });
  });

  describe('before tee-off', () => {
    function playing(round: number, golferId: string, golferName: string): ReportCell {
      return row({ round, golferId, golferName, inField: true, positionStr: null, finish: null, earnings: 0 });
    }

    const fieldTeams = [
      team({
        teamId: 't-1',
        teamName: 'Aces',
        weeklyTotal: 0,
        cells: [
          playing(1, 'g-1', 'Scottie Scheffler'),
          row({ round: 2, golferId: 'g-2', golferName: 'Rory McIlroy', earnings: 0, finish: null }),
          playing(3, 'g-3', 'Xander Schauffele'),
        ],
      }),
      team({ teamId: 't-2', teamName: 'Birdies', weeklyTotal: 0, cells: [playing(1, 'g-4', 'Ludvig Aberg')] }),
      team({ teamId: 't-3', teamName: 'Cuts', weeklyTotal: 0, cells: [] }),
    ];

    function preStart(teams: ReportTeamColumn[]): WeeklyReport {
      return report({ teams, tournament: { ...report().tournament, status: 'in_progress' }, awaitingTeeOff: true });
    }

    it("lists each team's golfers in the field in draft order after a count, with no finish or money", () => {
      renderWithProviders(
        <ScoreboardView
          selectionKey={SELECTION_KEY}
          scorecardSource={SCORECARD_SOURCE}
          myTeamName={null}
          report={preStart(fieldTeams)}
        />,
        NO_PROVIDERS,
      );

      expect(golferLine('Aces')).toHaveTextContent(/^2 playing · Scottie Scheffler · Xander Schauffele$/);
      expect(phoneDetailLine('Aces')).toHaveTextContent(/^2 playing · Scottie Scheffler · Xander Schauffele$/);
      expect(golferLine('Birdies')).toHaveTextContent(/^1 playing · Ludvig Aberg$/);
      expect(phoneDetailLine('Birdies')).toHaveTextContent(/^1 playing · Ludvig Aberg$/);
    });

    it('says a team with nobody in the field has 0 playing and nothing else', () => {
      renderWithProviders(
        <ScoreboardView
          selectionKey={SELECTION_KEY}
          scorecardSource={SCORECARD_SOURCE}
          myTeamName={null}
          report={preStart(fieldTeams)}
        />,
        NO_PROVIDERS,
      );

      expect(golferLine('Cuts')).toHaveTextContent(/^0 playing$/);
      expect(phoneDetailLine('Cuts')).toHaveTextContent(/^0 playing$/);
    });

    it('shows the cards below sm and the table from sm up, as the paid list does', () => {
      renderWithProviders(
        <ScoreboardView
          selectionKey={SELECTION_KEY}
          scorecardSource={SCORECARD_SOURCE}
          myTeamName={null}
          report={preStart(fieldTeams)}
        />,
        NO_PROVIDERS,
      );

      expect(screen.getByRole('list', { name: 'Weekly results' })).toHaveClass('sm:hidden');
      expect(teamTable().parentElement).toHaveClass('hidden', 'sm:block');
    });

    it('sets no money box on a card and no money column in the table', () => {
      renderWithProviders(
        <ScoreboardView
          selectionKey={SELECTION_KEY}
          scorecardSource={SCORECARD_SOURCE}
          myTeamName={null}
          report={preStart(fieldTeams)}
        />,
        NO_PROVIDERS,
      );

      expect(
        within(teamTable())
          .getAllByRole('columnheader')
          .map((head) => head.textContent),
      ).toEqual(['#', 'Team']);
      expect(teamTable()).not.toHaveTextContent('$');
      expect(phoneCard('Aces').children).toHaveLength(2);
      expect(screen.getByRole('list', { name: 'Weekly results' })).not.toHaveTextContent('$');
    });

    it('makes each name in the field a tap-target button that opens the golfer, in the table and on the phone', async () => {
      const onGolferClick = vi.fn();
      const user = userEvent.setup();
      renderWithProviders(
        <ScoreboardView
          selectionKey={SELECTION_KEY}
          scorecardSource={SCORECARD_SOURCE}
          myTeamName={null}
          report={preStart(fieldTeams)}
          onGolferClick={onGolferClick}
        />,
        NO_PROVIDERS,
      );

      const tableButton = within(golferLine('Aces')).getByRole('button', { name: 'Xander Schauffele' });
      expect(tableButton).toHaveClass(TAP_TARGET_CLASS);
      await user.click(tableButton);
      expect(onGolferClick).toHaveBeenLastCalledWith('g-3');
      await user.click(within(phoneDetailLine('Birdies')).getByRole('button', { name: 'Ludvig Aberg' }));
      expect(onGolferClick).toHaveBeenLastCalledWith('g-4');
    });

    it('prints the names as plain text when no onGolferClick is provided', () => {
      renderWithProviders(
        <ScoreboardView
          selectionKey={SELECTION_KEY}
          scorecardSource={SCORECARD_SOURCE}
          myTeamName={null}
          report={preStart(fieldTeams)}
        />,
        NO_PROVIDERS,
      );

      expect(within(golferLine('Aces')).queryByRole('button')).not.toBeInTheDocument();
      expect(within(golferLine('Aces')).getByText('Scottie Scheffler')).toHaveClass('text-ink-secondary');
    });

    it.each([
      ['live', { status: 'in_progress', awaitingTeeOff: false }],
      ['finalized', { status: 'completed', awaitingTeeOff: false }],
    ] as const)('lists only the paid, with their money, once %s', (_phase, { status, awaitingTeeOff }) => {
      const cells = [
        row({
          golferId: 'g-1',
          golferName: 'Scottie Scheffler',
          inField: true,
          earnings: 18,
          finish: { position: 1, tied: false },
        }),
        row({ round: 2, golferId: 'g-2', golferName: 'Rory McIlroy', inField: true, earnings: 0, finish: null }),
      ];
      renderWithProviders(
        <ScoreboardView
          selectionKey={SELECTION_KEY}
          scorecardSource={SCORECARD_SOURCE}
          myTeamName={null}
          report={report({
            teams: [team({ teamName: 'Aces', cells })],
            tournament: { ...report().tournament, status },
            awaitingTeeOff,
          })}
        />,
        NO_PROVIDERS,
      );

      expect(golferLine('Aces')).toHaveTextContent(/^Scottie Scheffler 1 \+\$18\.00$/);
      expect(phoneDetailLine('Aces')).toHaveTextContent(/^Scottie Scheffler 1 \+\$18\.00$/);
      expect(screen.queryByText(/playing/)).not.toBeInTheDocument();
    });
  });

  describe("a leaderboard row's scorecard", () => {
    const cardedTiger = { ...tiger, scorecardKey: 'tiger-key' };
    const cardedRory = { ...rory, scorecardKey: 'rory-key' };
    const tigerCard = [makeRoundScorecard(1, [3, 4])];

    beforeEach(() => {
      scorecardsMock.mockReset();
      scorecardsMock.mockResolvedValue(tigerCard);
    });

    function nameButtons(playerName: string): HTMLElement[] {
      return [
        within(phoneLeaderboard()).getByRole('button', { name: playerName }),
        within(leaderboardTable()).getByRole('button', { name: playerName }),
      ];
    }

    function controlled(button: HTMLElement): HTMLElement {
      const scorecard = document.getElementById(button.getAttribute('aria-controls') ?? '');
      if (!scorecard) throw new Error(`${button.textContent} controls nothing`);
      return scorecard;
    }

    function renderLeaderboard(
      liveLeaderboard: WeeklyReport['liveLeaderboard'],
      scorecardSource: ScorecardSource = SCORECARD_SOURCE,
    ): void {
      renderWithProviders(
        <ScoreboardView
          selectionKey={SELECTION_KEY}
          scorecardSource={scorecardSource}
          myTeamName={null}
          report={report({ liveLeaderboard })}
        />,
        NO_PROVIDERS,
      );
    }

    it('opens under the row from the name, on the phone and in the table, and closes from it again', async () => {
      renderLeaderboard([cardedTiger]);

      await userEvent.click(nth(nameButtons('Tiger'), 0));

      for (const button of nameButtons('Tiger')) {
        expect(button).toHaveAttribute('aria-expanded', 'true');
        expect(
          await within(controlled(button)).findByRole('table', { name: 'Round 1, front nine' }),
        ).toBeInTheDocument();
      }
      expect(within(phoneLeaderboard()).getByRole('table', { name: 'Round 1, front nine' })).toBeInTheDocument();
      expect(within(leaderboardTable()).getByRole('table', { name: 'Round 1, front nine' })).toBeInTheDocument();

      await userEvent.click(nth(nameButtons('Tiger'), 1));

      for (const button of nameButtons('Tiger')) {
        expect(button).toHaveAttribute('aria-expanded', 'false');
        expect(button).not.toHaveAttribute('aria-controls');
      }
      expect(screen.queryByRole('table', { name: 'Round 1, front nine' })).not.toBeInTheDocument();
    });

    it("reads no card until a row is opened, then that row's one, once for the phone and the table", async () => {
      renderLeaderboard([cardedTiger, cardedRory]);
      expect(scorecardsMock).not.toHaveBeenCalled();

      await userEvent.click(nth(nameButtons('Rory'), 0));
      await screen.findAllByRole('table', { name: 'Round 1, front nine' });

      expect(scorecardsMock.mock.calls).toEqual([['sn-1', 'tn-1', 'rory-key', false]]);
    });

    it('asks for the live card when the report was read live', async () => {
      renderLeaderboard([cardedTiger], { ...SCORECARD_SOURCE, live: true });

      await userEvent.click(nth(nameButtons('Tiger'), 0));

      expect(scorecardsMock.mock.calls).toEqual([['sn-1', 'tn-1', 'tiger-key', true]]);
    });

    it('says the card is loading under the opened row', async () => {
      scorecardsMock.mockReturnValue(new Promise(() => undefined));
      renderLeaderboard([cardedTiger]);

      await userEvent.click(nth(nameButtons('Tiger'), 0));

      for (const button of nameButtons('Tiger')) {
        expect(controlled(button)).toHaveTextContent(/loading scorecard/i);
      }
    });

    it('says so under the row when the card fails to load', async () => {
      scorecardsMock.mockRejectedValue(new Error('no answer'));
      renderLeaderboard([cardedTiger]);

      await userEvent.click(nth(nameButtons('Tiger'), 0));

      for (const button of nameButtons('Tiger')) {
        expect(await within(controlled(button)).findByText(/no answer/)).toBeInTheDocument();
      }
    });

    it('says so when the card is not to be had by the time the row opens', async () => {
      scorecardsMock.mockResolvedValue([]);
      renderLeaderboard([cardedTiger]);

      await userEvent.click(nth(nameButtons('Tiger'), 0));

      expect(await screen.findAllByText('This scorecard is not available right now.')).toHaveLength(2);
    });

    it('opens and closes from a tap anywhere on the row, on the phone and in the table', async () => {
      renderLeaderboard([cardedTiger]);

      const { position } = phoneLeaderboardRow(nth(phoneLeaderboardRows(), 0));
      if (!position) throw new Error('no position on the phone row');
      await userEvent.click(position);

      expect(nth(nameButtons('Tiger'), 0)).toHaveAttribute('aria-expanded', 'true');

      await userEvent.click(within(leaderboardTable()).getByText('-8'));

      expect(nth(nameButtons('Tiger'), 1)).toHaveAttribute('aria-expanded', 'false');
    });

    it('makes an expandable row a tap target, 44px tall, on the phone and in the table', () => {
      renderLeaderboard([cardedTiger]);

      expect(nth(phoneLeaderboardRows(), 0).firstElementChild).toHaveClass(TAP_TARGET_CLASS, 'cursor-pointer');
      expect(closest(nth(nameButtons('Tiger'), 1), 'tr')).toHaveClass('h-11', 'cursor-pointer');
    });

    it('keeps one scorecard open at a time', async () => {
      renderLeaderboard([cardedTiger, cardedRory]);

      await userEvent.click(nth(nameButtons('Tiger'), 0));
      await userEvent.click(nth(nameButtons('Rory'), 0));

      expect(nameButtons('Tiger').map((button) => button.getAttribute('aria-expanded'))).toEqual(['false', 'false']);
      expect(nameButtons('Rory').map((button) => button.getAttribute('aria-expanded'))).toEqual(['true', 'true']);
    });

    it('gives a row with no scorecard a plain name that nothing opens', async () => {
      renderLeaderboard([phil]);

      expect(screen.queryByRole('button', { name: 'Phil' })).not.toBeInTheDocument();
      await userEvent.click(within(leaderboardTable()).getByText('Phil'));

      expect(screen.queryByRole('table', { name: /nine/ })).not.toBeInTheDocument();
      expect(closest(within(leaderboardTable()).getByText('Phil'), 'tr')).not.toHaveClass('cursor-pointer');
    });

    it('stays open through a refresh of the same selection', async () => {
      const leaderboard = report({ liveLeaderboard: [cardedTiger] });
      renderWithProviders(<Refetching first={leaderboard} second={leaderboard} />, NO_PROVIDERS);

      await userEvent.click(nth(nameButtons('Tiger'), 0));
      await userEvent.click(screen.getByRole('button', { name: 'Refetch' }));

      expect(nth(nameButtons('Tiger'), 0)).toHaveAttribute('aria-expanded', 'true');
    });

    it('reads the open card again with a refresh, keeping the old one up until the new one lands', async () => {
      const leaderboard = report({ liveLeaderboard: [cardedTiger] });
      renderWithProviders(<Refetching first={leaderboard} second={leaderboard} />, NO_PROVIDERS);
      await userEvent.click(nth(nameButtons('Tiger'), 0));
      await screen.findAllByRole('table', { name: 'Round 1, front nine' });
      let landRefreshedCard: (scorecards: RoundScorecard[]) => void = () => undefined;
      scorecardsMock.mockReturnValue(
        new Promise((resolve) => {
          landRefreshedCard = resolve;
        }),
      );

      await userEvent.click(screen.getByRole('button', { name: 'Refetch' }));

      expect(scorecardsMock).toHaveBeenCalledTimes(2);
      expect(screen.getAllByRole('table', { name: 'Round 1, front nine' })).toHaveLength(2);

      landRefreshedCard([...tigerCard, makeRoundScorecard(2, [4])]);

      expect(await screen.findAllByRole('table', { name: 'Round 2, front nine' })).toHaveLength(2);
    });

    it('starts closed for a new selection, even with the same player on it', async () => {
      const leaderboard = report({ liveLeaderboard: [cardedTiger] });
      renderWithProviders(
        <Refetching first={leaderboard} second={leaderboard} secondSelectionKey="another selection" />,
        NO_PROVIDERS,
      );

      await userEvent.click(nth(nameButtons('Tiger'), 0));
      await userEvent.click(screen.getByRole('button', { name: 'Refetch' }));

      expect(nth(nameButtons('Tiger'), 0)).toHaveAttribute('aria-expanded', 'false');
    });
  });

  describe('gliding', () => {
    const aces = team({ teamId: 't-1', teamName: 'Aces', weeklyTotal: 25 });
    const birdies = team({ teamId: 't-2', teamName: 'Birdies', weeklyTotal: 10 });

    function teamRows(teamName: string): HTMLElement[] {
      return [closest(teamCell(teamName), 'tr'), phoneCard(teamName)];
    }

    function leaderboardRows(playerName: string): HTMLElement[] {
      return [
        closest(within(leaderboardTable()).getByText(playerName), 'tr'),
        closest(within(phoneLeaderboard()).getByText(playerName), 'li'),
      ];
    }

    it('glides a team to its new rank when a refetch reorders the teams', async () => {
      await renderRefetching({ first: report({ teams: [aces, birdies] }), second: report({ teams: [birdies, aces] }) });
      await refetch();

      expect(teamRows('Aces').map(isGliding)).toEqual([true, true]);
    });

    it('redraws the teams in place, without gliding, for a new selection', async () => {
      await renderRefetching({
        first: report({ teams: [aces, birdies] }),
        second: report({ teams: [birdies, aces] }),
        secondSelectionKey: 'another selection',
      });
      const before = teamRows('Aces');
      await refetch();

      const after = teamRows('Aces');
      expect(after.map(isGliding)).toEqual([false, false]);
      expect(after.filter((element, index) => element === before[index])).toEqual([]);
    });

    it('glides a leaderboard row to its new place when a refetch reorders the leaderboard', async () => {
      await renderRefetching({
        first: report({ liveLeaderboard: [tiger, rory] }),
        second: report({ liveLeaderboard: [rory, tiger] }),
      });
      await refetch();

      expect(leaderboardRows('Tiger').map(isGliding)).toEqual([true, true]);
    });

    it('redraws the leaderboard, without gliding, when the team filter changes', async () => {
      const leaderboard = report({ liveLeaderboard: [tiger, rory, phil] });
      await renderRefetching({ first: leaderboard, second: leaderboard });

      await userEvent.selectOptions(phoneTeamFilter(), 'Birdies');
      await elapseFrames();

      expect(leaderboardRows('Rory').map(isGliding)).toEqual([false, false]);
    });
  });

  describe('pulsing', () => {
    function pulses(display: string): (string | null)[] {
      return screen.getAllByText(display).map((figure) => figure.getAttribute('data-pulse'));
    }

    it("pulses a team's weekly total, in the table and on its card, when a refetch raises it", async () => {
      await renderRefetching({
        first: report({ teams: [team({ weeklyTotal: 25 })] }),
        second: report({ teams: [team({ weeklyTotal: 30 })] }),
      });
      await refetch();

      expect(pulses('+$30.00')).toEqual(['up', 'up']);
    });

    it('holds the weekly totals still for a new selection', async () => {
      await renderRefetching({
        first: report({ teams: [team({ weeklyTotal: 25 })] }),
        second: report({ teams: [team({ weeklyTotal: 30 })] }),
        secondSelectionKey: 'another selection',
      });
      await refetch();

      expect(pulses('+$30.00')).toEqual([null, null]);
    });

    it("pulses a golfer's finish and payout as they climb", async () => {
      await renderRefetching({
        first: report({ teams: [team({ cells: [row({ finish: { position: 8, tied: false }, earnings: 5 })] })] }),
        second: report({ teams: [team({ cells: [row({ finish: { position: 3, tied: true }, earnings: 40 })] })] }),
      });
      await refetch();

      expect(pulses('T3')).toEqual(['up', 'up']);
      expect(pulses('+$40.00')).toEqual(['up', 'up']);
    });

    it('pulses a leaderboard position up as it falls, and a score to par down as it rises', async () => {
      await renderRefetching({
        first: report({ liveLeaderboard: [tiger] }),
        second: report({ liveLeaderboard: [{ ...tiger, position: 2, scoreToPar: -6 }] }),
      });
      await refetch();

      expect(pulses('2')).toEqual(['up', 'up']);
      expect(pulses('-6')).toEqual(['down', 'down']);
    });
  });
});
