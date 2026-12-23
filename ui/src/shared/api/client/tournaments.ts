import type {
  CurrentTournament,
  EspnImportWarnings,
  FinalizedTournament,
  Tournament,
  UpdateTournamentRequest,
} from '@/shared/api/types';
import { getJson, postJson, putJson } from './core';

export const tournamentsApi = {
  tournaments: (seasonId: string): Promise<Tournament[]> =>
    getJson<Tournament[]>(`/tournaments?season_id=${encodeURIComponent(seasonId)}`),
  resettableTournaments: (seasonId: string): Promise<Tournament[]> =>
    getJson<Tournament[]>(`/tournaments/resettable?season_id=${encodeURIComponent(seasonId)}`),
  importWarnings: (seasonId: string): Promise<EspnImportWarnings[]> =>
    getJson<EspnImportWarnings[]>(`/tournaments/import-warnings?season_id=${encodeURIComponent(seasonId)}`),
  currentTournament: (seasonId: string): Promise<CurrentTournament> =>
    getJson<CurrentTournament>(`/tournaments/current?season_id=${encodeURIComponent(seasonId)}`),
  updateTournament: (id: string, body: UpdateTournamentRequest): Promise<Tournament> =>
    putJson<Tournament>(`/tournaments/${encodeURIComponent(id)}`, body),
  finalizeTournament: (tournamentId: string): Promise<FinalizedTournament> =>
    postJson<FinalizedTournament>(`/tournaments/${tournamentId}/finalize`),
  resetTournament: (tournamentId: string, options: { readonly autoFinalize: boolean }): Promise<Tournament> =>
    postJson<Tournament>(`/tournaments/${tournamentId}/reset?auto_finalize=${options.autoFinalize}`),
};
