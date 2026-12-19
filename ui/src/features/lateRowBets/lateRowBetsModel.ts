import type { WeeklyReport } from '@/shared/api/types';

export interface LateRowBetTeamTotal {
  readonly teamId: string;
  readonly teamName: string;
  readonly sideBets: number;
}

export function lateRowBetTeamTotals(report: WeeklyReport): readonly LateRowBetTeamTotal[] {
  const teamsById = new Map(report.teams.map((team) => [team.teamId, team]));
  return report.sideBetStandings.flatMap((teamId) => {
    const team = teamsById.get(teamId);
    return team ? [{ teamId: team.teamId, teamName: team.teamName, sideBets: team.sideBets }] : [];
  });
}
