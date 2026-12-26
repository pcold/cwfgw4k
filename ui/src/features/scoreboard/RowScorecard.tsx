import type { ReactNode } from 'react';
import { keepPreviousData, useQuery } from '@tanstack/react-query';
import { api } from '@/shared/api/client';
import { queryKeys } from '@/shared/api/queryKeys';
import QueryState from '@/shared/components/QueryState';
import LeaderboardScorecard from './LeaderboardScorecard';

/** The report read a leaderboard came from, which its rows' cards are read to match. */
export interface ScorecardSource {
  seasonId: string;
  tournamentId: string;
  /** @see LiveOverlayQuery.live */
  live: boolean;
  /** @see queryKeys.report.scorecard */
  reportUpdatedAt: number;
}

interface RowScorecardProps {
  source: ScorecardSource;
  scorecardKey: string;
  id: string;
}

/** The kept card is always this row's own, since each open row mounts its own instance. */
export default function RowScorecard({ source, scorecardKey, id }: RowScorecardProps): ReactNode {
  const { seasonId, tournamentId, live, reportUpdatedAt } = source;
  const query = useQuery({
    queryKey: queryKeys.report.scorecard(seasonId, tournamentId, live, scorecardKey, reportUpdatedAt),
    queryFn: () => api.scorecards(seasonId, tournamentId, scorecardKey, live),
    // The report's refresh is the only clock, so a row reopened between two keeps the card it had.
    staleTime: Infinity,
    placeholderData: keepPreviousData,
  });
  return (
    <div id={id} className="px-3 pb-3">
      <QueryState query={query} label="scorecard">
        {/* A row with a key had a card, so an empty answer is passing: ESPN is down, or finalize has just run. */}
        {(scorecards) =>
          scorecards.length === 0 ? (
            <p className="text-ink-muted">This scorecard is not available right now.</p>
          ) : (
            <LeaderboardScorecard scorecards={scorecards} />
          )
        }
      </QueryState>
    </div>
  );
}
