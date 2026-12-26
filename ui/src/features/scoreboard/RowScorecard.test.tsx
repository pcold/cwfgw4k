import { expect, it, vi } from 'vitest';
import { render, screen } from '@testing-library/react';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import type { api } from '@/shared/api/client';
import { makeRoundScorecard } from '@/shared/test/fixtures';
import RowScorecard from './RowScorecard';

const scorecardsMock = vi.fn<typeof api.scorecards>();

vi.mock('@/shared/api/client', () => ({
  api: {
    scorecards: (seasonId: string, tournamentId: string, scorecardKey: string, live: boolean) =>
      scorecardsMock(seasonId, tournamentId, scorecardKey, live),
  },
}));

// Its own client: renderWithProviders never lets a query go stale, which is what a reopened row must do for itself.
it('keeps its card when reopened under one report, and reads it again under the next', async () => {
  scorecardsMock.mockResolvedValue([makeRoundScorecard(1, [3, 4])]);
  const queryClient = new QueryClient({ defaultOptions: { queries: { retry: false, staleTime: 0 } } });
  async function openAndClose(reportUpdatedAt: number): Promise<void> {
    const source = { seasonId: 'sn-1', tournamentId: 'tn-1', live: true, reportUpdatedAt };
    const { unmount } = render(
      <QueryClientProvider client={queryClient}>
        <RowScorecard source={source} scorecardKey="g-1" id="card" />
      </QueryClientProvider>,
    );
    await screen.findByRole('table', { name: 'Round 1, front nine' });
    unmount();
  }

  await openAndClose(1);
  await openAndClose(1);
  expect(scorecardsMock).toHaveBeenCalledTimes(1);

  await openAndClose(2);
  expect(scorecardsMock).toHaveBeenCalledTimes(2);
});
