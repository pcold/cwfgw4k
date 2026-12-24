import type { Season } from '@/shared/api/types';

export function seasonLabel(s: Pick<Season, 'seasonYear' | 'name'>): string {
  return `${s.seasonYear} ${s.name}`;
}
