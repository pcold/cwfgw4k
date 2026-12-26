import type {
  GolferHistory,
  LeagueHistory,
  PlayerRankings,
  Rankings,
  RoundScorecard,
  WeeklyReport,
} from '@/shared/api/types';
import { getJson } from './core';

export const reportsApi = {
  seasonReport: (seasonId: string): Promise<WeeklyReport> => getJson<WeeklyReport>(`/seasons/${seasonId}/report`),
  rankings: (seasonId: string, live: boolean, throughTournamentId?: string): Promise<Rankings> => {
    const params = new URLSearchParams();
    if (live) params.set('live', 'true');
    if (throughTournamentId) params.set('through', throughTournamentId);
    const qs = params.toString();
    return getJson<Rankings>(`/seasons/${seasonId}/rankings${qs ? `?${qs}` : ''}`);
  },
  playerRankings: (seasonId: string, live: boolean, throughTournamentId?: string): Promise<PlayerRankings> => {
    const params = new URLSearchParams();
    if (live) params.set('live', 'true');
    if (throughTournamentId) params.set('through', throughTournamentId);
    const qs = params.toString();
    return getJson<PlayerRankings>(`/seasons/${seasonId}/player-rankings${qs ? `?${qs}` : ''}`);
  },
  tournamentReport: (seasonId: string, tournamentId: string, live: boolean): Promise<WeeklyReport> =>
    getJson<WeeklyReport>(`/seasons/${seasonId}/report/${tournamentId}${live ? '?live=true' : ''}`),
  /** `live` must be what the row's report was read with: a live row's card is not stored yet. */
  scorecards: (
    seasonId: string,
    tournamentId: string,
    scorecardKey: string,
    live: boolean,
  ): Promise<RoundScorecard[]> =>
    getJson<RoundScorecard[]>(
      `/seasons/${seasonId}/report/${tournamentId}/scorecards/${encodeURIComponent(scorecardKey)}${live ? '?live=true' : ''}`,
    ),
  golferHistory: (seasonId: string, golferId: string): Promise<GolferHistory> =>
    getJson<GolferHistory>(`/seasons/${seasonId}/golfer/${golferId}/history`),
  leagueHistory: (leagueId: string): Promise<LeagueHistory> => getJson<LeagueHistory>(`/leagues/${leagueId}/history`),
};
