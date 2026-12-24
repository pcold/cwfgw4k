import type { ReactNode } from 'react';
import { skipToken, useQuery } from '@tanstack/react-query';
import { api } from '@/shared/api/client';
import { queryKeys } from '@/shared/api/queryKeys';
import type { LeagueHistory, SeasonHistoryTeam } from '@/shared/api/types';
import { useLeagueSeason } from '@/features/leagues/LeagueSeasonContext';
import PageTitle from '@/shared/components/PageTitle';
import QueryState from '@/shared/components/QueryState';
import { useLeaguesGate } from '@/shared/components/useLeaguesGate';
import { seasonLabel } from '@/shared/util/season';
import HistoryTable from './HistoryTable';

function championCaption(standings: readonly SeasonHistoryTeam[]): string {
  const champions = standings.filter((team) => team.champion).map((team) => team.teamName);
  if (champions.length === 0) return 'No champion';
  return `${champions.length === 1 ? 'Champion' : 'Co-champions'}: ${champions.join(', ')}`;
}

export default function HistoryPage(): ReactNode {
  const { leagueId } = useLeagueSeason();
  const leaguesGate = useLeaguesGate();
  const historyQuery = useQuery({
    queryKey: queryKeys.leagueHistory.byLeague(leagueId),
    queryFn: leagueId === null ? skipToken : () => api.leagueHistory(leagueId),
  });

  function renderHistory({ owners, seasons }: LeagueHistory): ReactNode {
    if (seasons.length === 0) return <p className="text-ink-muted">No season has finished yet.</p>;
    return (
      <div className="space-y-6">
        <HistoryTable
          title="All-time money"
          rows={owners.map((owner) => ({ ...owner, name: owner.ownerName, career: owner }))}
        />
        {seasons.map((season) => (
          <HistoryTable
            key={season.seasonId}
            title={seasonLabel(season)}
            caption={championCaption(season.standings)}
            rows={season.standings.map((team) => ({ ...team, name: team.teamName, career: null }))}
          />
        ))}
      </div>
    );
  }

  return (
    <div className="space-y-4">
      <PageTitle title="League History" subtitle="Finished seasons only" />
      {leaguesGate ?? (
        <QueryState query={historyQuery} label="league history">
          {renderHistory}
        </QueryState>
      )}
    </div>
  );
}
