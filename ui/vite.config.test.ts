import { readFileSync } from 'node:fs';
import { expect, it } from 'vitest';

// Vite rewrites a literal `new URL(<path>, import.meta.url)` into an asset lookup. A binding keeps it a file URL.
const SPEC_URL = import.meta.url;

const THRESHOLD_FLOOR = 80;
const THRESHOLD_NAMES = ['lines', 'statements', 'functions', 'branches'] as const;

// A missing name counts as lowered: deleting the block is how a threshold disappears.
function loweredCoverageThresholds(source: string, floor = THRESHOLD_FLOOR): string[] {
  const block = source.match(/thresholds:\s*\{([^}]*)\}/);
  const body = block?.[1];
  if (body === undefined) {
    return [...THRESHOLD_NAMES];
  }
  return THRESHOLD_NAMES.filter((name) => {
    const found = body.match(new RegExp(`${name}:\\s*(\\d+)`));
    const value = found?.[1];
    return value === undefined || Number(value) < floor;
  });
}

const viteConfig = readFileSync(decodeURIComponent(new URL('./vite.config.ts', SPEC_URL).pathname), 'utf8');

it('reports a coverage threshold under 80 and a missing block', () => {
  const lowered = 'thresholds: { lines: 79, statements: 80, functions: 80, branches: 80 }';

  expect(loweredCoverageThresholds(lowered)).toEqual(['lines']);
  expect(loweredCoverageThresholds('coverage: {}')).toEqual([...THRESHOLD_NAMES]);
});

it('keeps the vitest coverage thresholds at or above 80', () => {
  expect(loweredCoverageThresholds(viteConfig)).toEqual([]);
});
