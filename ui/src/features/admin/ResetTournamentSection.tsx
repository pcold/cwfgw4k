import { useState, type ReactNode } from 'react';
import { skipToken, useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { api } from '@/shared/api/client';
import { invalidateAfterScoreChange, queryKeys } from '@/shared/api/queryKeys';
import type { Season, Tournament } from '@/shared/api/types';
import Button from '@/shared/components/Button';
import SelectField from '@/shared/components/SelectField';
import { TAP_TARGET_CLASS } from '@/shared/components/formControls';
import { mutationError } from '@/shared/util/mutationError';
import AdminLeagueField from './AdminLeagueField';
import { useAdminLeague } from './useAdminLeague';
import AdminSection from './AdminSection';

function ResetTournamentSection(): ReactNode {
  const queryClient = useQueryClient();

  const { leagues, leagueId, setLeagueId } = useAdminLeague();

  const seasonsQuery = useQuery<Season[]>({
    queryKey: queryKeys.seasons.byLeague(leagueId),
    queryFn: leagueId === '' ? skipToken : () => api.seasons(leagueId),
  });
  const [userSeasonId, setUserSeasonId] = useState<string>('');
  // User's pick wins; otherwise default to the first loaded season.
  const seasonId = userSeasonId || (seasonsQuery.data?.[0]?.id ?? '');

  const resettableQuery = useQuery<Tournament[]>({
    queryKey: queryKeys.resettableTournaments.bySeason(seasonId),
    queryFn: seasonId === '' ? skipToken : () => api.resettableTournaments(seasonId),
  });

  const [tournamentId, setPickedTournamentId] = useState<string>('');
  const [staysUnfinalized, setStaysUnfinalized] = useState(false);

  const setTournamentId = (id: string) => {
    setPickedTournamentId(id);
    setStaysUnfinalized(false);
  };

  const resetMutation = useMutation({
    mutationFn: ({ id, autoFinalize }: { id: string; autoFinalize: boolean }) =>
      api.resetTournament(id, { autoFinalize }),
    onSuccess: () => {
      setTournamentId('');
      void queryClient.invalidateQueries({ queryKey: queryKeys.tournaments.root });
      invalidateAfterScoreChange(queryClient, { type: 'everySeason' });
    },
  });

  const tournaments = resettableQuery.data ?? [];

  const onReset = () => {
    if (!tournamentId) return;
    const selected = tournaments.find((t) => t.id === tournamentId);
    const name = selected?.name ?? tournamentId;
    const message =
      `Are you sure you want to reset "${name}"?\n\n` +
      'This will delete all scores and results for this tournament ' +
      'and set it back to upcoming.\n\n' +
      (staysUnfinalized
        ? 'It will not finalize itself again.'
        : 'If it is linked to ESPN, it finalizes itself again on the next live view.');
    if (!window.confirm(message)) return;
    resetMutation.mutate({ id: tournamentId, autoFinalize: !staysUnfinalized });
  };

  const errorMessage = mutationError(resetMutation.error);

  return (
    <AdminSection
      title="Reset Tournament Results"
      description={
        <>
          Delete all scores and results for a finalized tournament, resetting it back to upcoming status. A tournament
          linked to ESPN finalizes itself again on the next live view unless the box is ticked.
        </>
      }
    >
      <div className="flex flex-wrap items-end gap-4">
        <AdminLeagueField
          id="reset-league"
          leagues={leagues}
          leagueId={leagueId}
          onChange={(id) => {
            setLeagueId(id);
            setUserSeasonId('');
            setTournamentId('');
          }}
        />
        <SelectField
          id="reset-season"
          label="Season"
          value={seasonId}
          error={undefined}
          placeholder="Select a season"
          options={(seasonsQuery.data ?? []).map((s) => ({ value: s.id, label: `${s.seasonYear} ${s.name}` }))}
          width="w-full sm:w-64"
          onChange={(value) => {
            setUserSeasonId(value);
            setTournamentId('');
          }}
        />
        <SelectField
          id="reset-tournament"
          label="Completed tournament"
          value={tournamentId}
          error={undefined}
          placeholder="-- select completed tournament --"
          options={tournaments.map((t) => ({ value: t.id, label: `Wk ${t.week ?? '?'} — ${t.name}` }))}
          width="w-full sm:w-80"
          onChange={setTournamentId}
        />
        <label className={`flex items-center gap-2 ${TAP_TARGET_CLASS} cursor-pointer text-xs text-ink-muted`}>
          {/* Disabled until a tournament is picked, since picking one clears it. */}
          <input
            type="checkbox"
            checked={staysUnfinalized}
            disabled={!tournamentId}
            onChange={(event) => setStaysUnfinalized(event.target.checked)}
            className="accent-primary-control w-4 h-4"
          />
          <span>Do not finalize automatically again</span>
        </label>
        <Button tone="danger" size="regular" onClick={onReset} disabled={resetMutation.isPending || !tournamentId}>
          {resetMutation.isPending ? 'Resetting...' : 'Reset Results'}
        </Button>
      </div>
      {resetMutation.data ? (
        <span className="block mt-3 text-sm text-semantic-success">
          Reset "{resetMutation.data.name}" to {resetMutation.data.status}.
        </span>
      ) : null}
      {errorMessage ? (
        <span role="alert" className="block mt-3 text-sm text-semantic-danger">
          {errorMessage}
        </span>
      ) : null}
    </AdminSection>
  );
}

export default ResetTournamentSection;
