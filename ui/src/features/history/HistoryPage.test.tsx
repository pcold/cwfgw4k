import { beforeEach, describe, expect, it, vi } from 'vitest';
import { screen, within } from '@testing-library/react';
import type { api } from '@/shared/api/client';
import type { LeagueHistory, OwnerCareer, SeasonHistory, SeasonHistoryTeam } from '@/shared/api/types';
import { makeLeague, makeSeason } from '@/shared/test/fixtures';
import { renderWithProviders } from '@/shared/test/renderWithProviders';
import HistoryPage from './HistoryPage';

const leaguesMock = vi.fn<typeof api.leagues>();
const seasonsMock = vi.fn<typeof api.seasons>();
const rostersMock = vi.fn<typeof api.rosters>();
const leagueHistoryMock = vi.fn<typeof api.leagueHistory>();

vi.mock('@/shared/api/client', () => ({
  api: {
    leagues: () => leaguesMock(),
    seasons: (leagueId: string) => seasonsMock(leagueId),
    rosters: (seasonId: string) => rostersMock(seasonId),
    leagueHistory: (leagueId: string) => leagueHistoryMock(leagueId),
  },
}));

const womble: SeasonHistoryTeam = {
  teamId: 'tm-womble',
  teamName: 'WOMBLE',
  ownerName: 'WOMBLE',
  subtotal: 24.5,
  sideBets: -15,
  totalCash: 9.5,
  champion: true,
};
const blau: SeasonHistoryTeam = {
  teamId: 'tm-blau',
  teamName: 'BLAU',
  ownerName: 'BLAU',
  subtotal: -24.5,
  sideBets: 15,
  totalCash: -9.5,
  champion: false,
};

function makeSeasonHistory(overrides: Partial<SeasonHistory> = {}): SeasonHistory {
  return { seasonId: 'sn-25', name: 'Spring', seasonYear: 2025, standings: [womble, blau], ...overrides };
}

const wombleCareer: OwnerCareer = {
  ownerName: 'WOMBLE',
  seasonsPlayed: 2,
  titles: 1,
  subtotal: 40.25,
  sideBets: 30,
  totalCash: 70.25,
};
const blauCareer: OwnerCareer = {
  ownerName: 'BLAU',
  seasonsPlayed: 1,
  titles: 0,
  subtotal: -55.25,
  sideBets: -15,
  totalCash: -70.25,
};

function makeHistory(overrides: Partial<LeagueHistory> = {}): LeagueHistory {
  return { seasons: [makeSeasonHistory()], owners: [wombleCareer, blauCareer], ...overrides };
}

function renderPage(): void {
  renderWithProviders(<HistoryPage />);
}

const section = (name: string): Promise<HTMLElement> => screen.findByRole('region', { name });

function tableRows(region: HTMLElement): string[][] {
  return within(region)
    .getAllByRole('row')
    .slice(1)
    .map((row) =>
      within(row)
        .getAllByRole('cell')
        .map((cell) => cell.textContent),
    );
}

const cards = (region: HTMLElement): (string | null)[] =>
  within(region)
    .getAllByRole('listitem')
    .map((card) => card.textContent);

describe('HistoryPage', () => {
  beforeEach(() => {
    leaguesMock.mockReset().mockResolvedValue([makeLeague()]);
    seasonsMock.mockReset().mockResolvedValue([makeSeason()]);
    rostersMock.mockReset().mockResolvedValue([]);
    leagueHistoryMock.mockReset().mockResolvedValue(makeHistory());
  });

  it("shows a season's final standings in the order the server sent them", async () => {
    renderPage();

    expect(tableRows(await section('2025 Spring'))).toEqual([
      ['1', 'WOMBLE', '+$24.50', '−$15.00', '+$10'],
      ['2', 'BLAU', '−$24.50', '+$15.00', '−$10'],
    ]);
  });

  it('shows the same standings as cards for a phone', async () => {
    renderPage();

    expect(cards(await section('2025 Spring'))).toEqual([
      '1WOMBLEWeekly +$24.50 · Bets −$15.00+$10',
      '2BLAUWeekly −$24.50 · Bets +$15.00−$10',
    ]);
  });

  it("shows each owner's seasons, titles and summed money in the all-time table", async () => {
    renderPage();

    expect(tableRows(await section('All-time money'))).toEqual([
      ['1', 'WOMBLE', '2', '1', '+$40.25', '+$30.00', '+$70'],
      ['2', 'BLAU', '1', '0', '−$55.25', '−$15.00', '−$70'],
    ]);
  });

  it('shows the all-time table as cards for a phone', async () => {
    renderPage();

    expect(cards(await section('All-time money'))).toEqual([
      '1WOMBLE2 seasons · 1 titleWeekly +$40.25 · Bets +$30.00+$70',
      '2BLAU1 season · 0 titlesWeekly −$55.25 · Bets −$15.00−$70',
    ]);
  });

  it.each([
    ['the one champion', [womble, blau], 'Champion: WOMBLE'],
    ['every champion of a tied season', [womble, { ...blau, champion: true }], 'Co-champions: WOMBLE, BLAU'],
    ['no champion where the server names none', [{ ...womble, champion: false }, blau], 'No champion'],
  ])("names %s beside the season's heading", async (_case, standings, caption) => {
    leagueHistoryMock.mockResolvedValue(makeHistory({ seasons: [makeSeasonHistory({ standings })] }));
    renderPage();

    expect(within(await section('2025 Spring')).getByText(caption)).toBeInTheDocument();
  });

  it('lists the seasons in the order the server sent them, under the all-time table', async () => {
    leagueHistoryMock.mockResolvedValue(
      makeHistory({ seasons: [makeSeasonHistory({ seasonId: 'sn-26', seasonYear: 2026 }), makeSeasonHistory()] }),
    );
    renderPage();

    await section('2026 Spring');
    expect(screen.getAllByRole('heading', { level: 3 }).map((heading) => heading.textContent)).toEqual([
      'All-time money',
      '2026 Spring',
      '2025 Spring',
    ]);
  });

  it('says so when no season has finished', async () => {
    leagueHistoryMock.mockResolvedValue({ seasons: [], owners: [] });
    renderPage();

    expect(await screen.findByText('No season has finished yet.')).toBeInTheDocument();
    expect(screen.queryByRole('region')).toBeNull();
  });

  it('says the history failed to load when the request fails', async () => {
    leagueHistoryMock.mockRejectedValue(new Error('boom'));
    renderPage();

    expect(await screen.findByText(/Failed to load league history/)).toBeInTheDocument();
  });
});
