import { describe, it, expect, beforeAll } from 'vitest';
import { ESLint, type Linter } from 'eslint';

/**
 * Runs the real `eslint.config.js` through ESLint's Node API: `no-restricted-syntax` replaces rather
 * than merges across flat-config blocks, so a block that drops a selector goes quiet with
 * `npm run lint` still green, and only a fixture notices.
 */

// Vite rewrites a literal `new URL(<path>, import.meta.url)` into an asset lookup that resolves to
// `undefined`; reading it into a binding first keeps it a plain URL. `node:url` is untyped here.
const SPEC_URL = import.meta.url;
const uiPath = (relativePath: string): string => decodeURIComponent(new URL(`../${relativePath}`, SPEC_URL).pathname);

// `projectService: true` loads the TypeScript program on the first lint; one instance pays it once.
const eslint = new ESLint({ cwd: uiPath('.') });

// The cold load runs to minutes on a CI runner shared with the backend suite.
const COLD_START_TIMEOUT_MS = 120_000;

const PRODUCTION_FILE = 'src/main.tsx';
const TEST_FILE = 'src/App.test.tsx';
const CLIENT_FILE = 'src/shared/api/client/core.ts';
const BUTTON_FILE = 'src/shared/components/Button.tsx';
const CLIENT_SLICE_FILE = 'src/shared/api/client/auth.ts';
const DESIGN_DOC_FILE = 'src/index.css.test.ts';
const GOVERNED_FILES: readonly string[] = [PRODUCTION_FILE, TEST_FILE, CLIENT_FILE, BUTTON_FILE];
const WARMED_FILES: readonly string[] = [...GOVERNED_FILES, CLIENT_SLICE_FILE, DESIGN_DOC_FILE];

const BANNED_IMPORT_LINES: readonly string[] = [
  "import { debounce } from 'lodash';",
  "import { fireEvent } from '@testing-library/react';",
  "import { css } from '@emotion/css';",
  "import styles from './App.module.css';",
  "import { createStore } from 'redux';",
  "import { create } from 'zustand';",
  "import { atom } from 'jotai';",
  "import { Formik } from 'formik';",
  "import { useForm } from 'react-hook-form';",
];

const ANGLE_BRACKET_CAST_LINE = "export const count = <number>JSON.parse('1');";

const PLAIN_CAST_LINE = "export const count = JSON.parse('1') as number;";
const DOM_NARROWING_LINE = "export const found = document.querySelector('input') as HTMLInputElement;";
const CAST_LINES: readonly string[] = [PLAIN_CAST_LINE, DOM_NARROWING_LINE];

const BOUNDARY_CAST_LINE = 'export function decodeJson<T>(parsed: unknown): T { return parsed as T; }';
const CLIENT_BOUNDARY_LINES: readonly string[] = [BOUNDARY_CAST_LINE];
const OTHER_GENERIC_CAST_LINE = 'export function decode<T>(raw: unknown): T { return raw as T; }';
const UNANCHORED_BOUNDARY_LINE = 'export function read<T>(parsed: unknown): T { return parsed as T; }';
const OTHER_CLIENT_CAST_LINES: readonly string[] = [OTHER_GENERIC_CAST_LINE, UNANCHORED_BOUNDARY_LINE];

const CONST_ASSERTION_LINE = "export const modes = ['live', 'final'] as const;";

/* eslint-disable no-restricted-syntax -- fixture text: the spellings this spec exists to keep banned */
const RAW_SHADE_LINES: readonly string[] = [
  "export const cardClass = 'rounded-md bg-gray-800 p-4';",
  'export const badgeClass = (tone: string): string => `border ${tone} hover:text-red-400`;',
  "export const chipClass = 'bg-taupe-950';",
];
const RAW_SHADE_JSX_LINE = 'export const Panel = () => <div className="bg-white/60" />;';
const RAW_VALUE_LINES: readonly string[] = [
  "export const gridLine = '#374151';",
  "export const axisInk = 'rgb(156 163 175)';",
  "export const arbitraryClass = 'rounded bg-[#1f2937]';",
  'export const variableClass = (size: string): string => `${size} text-(--color-gray-400)`;',
  "export const rampVariable = 'var(--color-gray-400)';",
  "export const brandVariable = 'var(--brand-navy)';",
  'export const brandClass = (size: string): string => `${size} bg-(--brand-red)`;',
];
const RAW_VALUE_JSX_LINE = 'export const Axis = () => <line stroke="#9ca3af" />;';
const FILLED_BUTTON_FILL_LINES: readonly string[] = [
  "export const saveClass = 'bg-primary hover:bg-primary-hover text-on-primary';",
  'export const backClass = (size: string): string => `bg-secondary ${size}`;',
  "export const cancelClass = 'hover:bg-secondary-hover';",
  "export const deleteClass = 'bg-semantic-danger-fill text-on-fill';",
  'export const resetClass = (size: string): string => `${size} hover:bg-semantic-danger-fill-hover`;',
];
const FILLED_BUTTON_FILL_JSX_LINE = 'export const Back = () => <button className="bg-secondary px-4" />;';
/* eslint-enable no-restricted-syntax */

// The brand mark and the LIVE chip fill with the brand red; the rest would match a pattern missing a lookaround.
const NON_BUTTON_FILL_LINES: readonly string[] = [
  "export const markClass = 'bg-primary text-on-primary';",
  "export const fadeClass = 'from-bg-secondary';",
  "export const tintClass = 'bg-secondary-tint';",
  "export const dangerTintClass = 'bg-semantic-danger-fill-soft';",
];

// Each line would be reported by a pattern missing its lookbehind or lookahead.
const NON_UTILITY_LINES: readonly string[] = [
  "export const balance = 'auto-white';",
  "export const swatchVariable = '--color-bg-white';",
  "export const curtain = 'bg-blackout';",
  "export const tone = 'white';",
  "export const anchor = '#root';",
  "export const width = 'text-[13px] w-[37px]';",
  "export const tokenVariable = 'var(--color-ink-muted)';",
  "export const note = 'converted with rgb(r g b)';",
];

// Matched on `@theme`, the token source the message names, so a rewording does not empty the filter.
const paletteReports = (
  messages: readonly Linter.LintMessage[],
  lines: readonly string[],
): readonly (string | undefined)[] =>
  messages
    .filter((message) => message.ruleId === 'no-restricted-syntax' && message.message.includes('@theme'))
    .map((message) => lines[message.line - 1]);

// Matched on `Button.tsx`, the module the message names, so a rewording does not empty the filter.
const fillReports = (
  messages: readonly Linter.LintMessage[],
  lines: readonly string[],
): readonly (string | undefined)[] =>
  messages
    .filter((message) => message.ruleId === 'no-restricted-syntax' && message.message.includes('Button.tsx'))
    .map((message) => lines[message.line - 1]);

const reportedLines = (
  messages: readonly Linter.LintMessage[],
  ruleId: string,
  lines: readonly string[],
): readonly (string | undefined)[] =>
  messages.filter((message) => message.ruleId === ruleId).map((message) => lines[message.line - 1]);

const lintFixture = async (lines: readonly string[], hostFile: string): Promise<readonly Linter.LintMessage[]> => {
  const [result, ...extra] = await eslint.lintText(lines.join('\n'), { filePath: uiPath(hostFile) });
  expect(extra).toEqual([]);
  if (result === undefined) {
    throw new Error(`ESLint returned no result for ${hostFile}`);
  }
  // A parse failure or a host file no block matches arrives with no `ruleId` and hides every real result.
  const beforeAnyRule = result.messages.filter((message) => message.ruleId === null);
  expect(beforeAnyRule.map((message) => message.message)).toEqual([]);
  return result.messages;
};

// A fixture stands in for a file that really exists: the project service cannot resolve a synthetic path.
beforeAll(async () => {
  for (const hostFile of WARMED_FILES) {
    await eslint.lintText('export {};', { filePath: uiPath(hostFile) });
  }
}, COLD_START_TIMEOUT_MS);

describe.each(GOVERNED_FILES)("eslint.config.js over '%s'", (hostFile) => {
  it('reports every banned import', async () => {
    const messages = await lintFixture(BANNED_IMPORT_LINES, hostFile);

    expect(reportedLines(messages, 'no-restricted-imports', BANNED_IMPORT_LINES)).toEqual(BANNED_IMPORT_LINES);
  });

  it('leaves `as const` alone', async () => {
    const messages = await lintFixture([CONST_ASSERTION_LINE], hostFile);

    expect(reportedLines(messages, 'no-restricted-syntax', [CONST_ASSERTION_LINE])).toEqual([]);
  });

  it('reports every raw colour the file can hold', async () => {
    const plainLines = [...RAW_SHADE_LINES, ...RAW_VALUE_LINES];
    const lines = hostFile.endsWith('.tsx') ? [...plainLines, RAW_SHADE_JSX_LINE, RAW_VALUE_JSX_LINE] : plainLines;
    const messages = await lintFixture(lines, hostFile);

    expect(paletteReports(messages, lines)).toEqual(lines);
  });

  it('leaves text that only looks like a colour utility alone', async () => {
    const messages = await lintFixture(NON_UTILITY_LINES, hostFile);

    expect(reportedLines(messages, 'no-restricted-syntax', NON_UTILITY_LINES)).toEqual([]);
  });
});

describe('the `as` ban in eslint.config.js', () => {
  it.each([PRODUCTION_FILE, CLIENT_FILE, BUTTON_FILE])('reports every cast in %s', async (hostFile) => {
    const messages = await lintFixture(CAST_LINES, hostFile);

    expect(reportedLines(messages, 'no-restricted-syntax', CAST_LINES)).toEqual(CAST_LINES);
  });

  // A `.tsx` file cannot parse the angle-bracket form, so only the client hosts it.
  it('turns an angle-bracket assertion into the `as` the ban sees', async () => {
    const messages = await lintFixture([ANGLE_BRACKET_CAST_LINE], CLIENT_FILE);

    expect(reportedLines(messages, '@typescript-eslint/consistent-type-assertions', [ANGLE_BRACKET_CAST_LINE])).toEqual(
      [ANGLE_BRACKET_CAST_LINE],
    );
  });

  it('grants a test file DOM narrowing and nothing else', async () => {
    const messages = await lintFixture(CAST_LINES, TEST_FILE);

    expect(reportedLines(messages, 'no-restricted-syntax', CAST_LINES)).toEqual([PLAIN_CAST_LINE]);
  });

  it('grants the api client its `parsed as T` boundary', async () => {
    const messages = await lintFixture(CLIENT_BOUNDARY_LINES, CLIENT_FILE);

    expect(reportedLines(messages, 'no-restricted-syntax', CLIENT_BOUNDARY_LINES)).toEqual([]);
  });

  it('refuses the api client any cast to T but the one in decodeJson', async () => {
    const messages = await lintFixture(OTHER_CLIENT_CAST_LINES, CLIENT_FILE);

    expect(reportedLines(messages, 'no-restricted-syntax', OTHER_CLIENT_CAST_LINES)).toEqual(OTHER_CLIENT_CAST_LINES);
  });

  it('keeps that boundary to the api client', async () => {
    const messages = await lintFixture(CLIENT_BOUNDARY_LINES, PRODUCTION_FILE);

    expect(reportedLines(messages, 'no-restricted-syntax', CLIENT_BOUNDARY_LINES)).toEqual([BOUNDARY_CAST_LINE]);
  });
});

const REACT_FC_LINES: readonly string[] = [
  'export const Panel: React.FC<{ title: string }> = () => null;',
  'export const Badge: FunctionComponent<{ n: number }> = () => null;',
];

const CLASS_COMPONENT_LINE =
  'export class Panel extends Component<{ title: string }, { open: boolean }> { render(): null { return null; } }';

const FETCH_LINE = "export const load = (): Promise<Response> => fetch('/health');";

const ERROR_BOUNDARY_FILE = 'src/shared/components/ErrorBoundary.tsx';

const mentions = (needle: string) => (message: Linter.LintMessage) => message.message.includes(needle);

describe('function components and fetch in eslint.config.js', () => {
  it.each([PRODUCTION_FILE, BUTTON_FILE, TEST_FILE, CLIENT_FILE])(
    'reports React.FC and a class component in %s',
    async (hostFile) => {
      const lines = [...REACT_FC_LINES, CLASS_COMPONENT_LINE];
      const messages = await lintFixture(lines, hostFile);

      expect(reportedLines(messages.filter(mentions('React.FC')), 'no-restricted-syntax', lines)).toEqual(
        REACT_FC_LINES,
      );
      expect(reportedLines(messages.filter(mentions('ErrorBoundary.tsx')), 'no-restricted-syntax', lines)).toEqual([
        CLASS_COMPONENT_LINE,
      ]);
    },
  );

  it('allows ErrorBoundary.tsx to be a class and still reports React.FC there', async () => {
    const lines = [...REACT_FC_LINES, CLASS_COMPONENT_LINE];
    const messages = await lintFixture(lines, ERROR_BOUNDARY_FILE);

    expect(reportedLines(messages.filter(mentions('React.FC')), 'no-restricted-syntax', lines)).toEqual(REACT_FC_LINES);
    expect(reportedLines(messages.filter(mentions('ErrorBoundary.tsx')), 'no-restricted-syntax', lines)).toEqual([]);
  });

  it.each([PRODUCTION_FILE, BUTTON_FILE, TEST_FILE, ERROR_BOUNDARY_FILE])('reports fetch in %s', async (hostFile) => {
    const messages = await lintFixture([FETCH_LINE], hostFile);

    expect(reportedLines(messages, 'no-restricted-globals', [FETCH_LINE])).toEqual([FETCH_LINE]);
  });

  it('allows fetch only in the api client', async () => {
    const messages = await lintFixture([FETCH_LINE], CLIENT_FILE);

    expect(reportedLines(messages, 'no-restricted-globals', [FETCH_LINE])).toEqual([]);
  });
});

describe('the filled-button ban in eslint.config.js', () => {
  const fillLines = [...FILLED_BUTTON_FILL_LINES, FILLED_BUTTON_FILL_JSX_LINE];

  it.each([PRODUCTION_FILE, CLIENT_FILE])("reports every filled tone's fill spelled in %s", async (hostFile) => {
    const lines = hostFile.endsWith('.tsx') ? fillLines : FILLED_BUTTON_FILL_LINES;
    const messages = await lintFixture(lines, hostFile);

    expect(fillReports(messages, lines)).toEqual(lines);
  });

  it('leaves a brand-red fill that is not a button, and lookalike utilities, alone', async () => {
    const messages = await lintFixture(NON_BUTTON_FILL_LINES, PRODUCTION_FILE);

    expect(reportedLines(messages, 'no-restricted-syntax', NON_BUTTON_FILL_LINES)).toEqual([]);
  });

  it.each([BUTTON_FILE, TEST_FILE])('grants %s the fills', async (hostFile) => {
    const messages = await lintFixture(fillLines, hostFile);

    expect(fillReports(messages, fillLines)).toEqual([]);
  });
});

const QUERY_KEY_LITERAL_LINES: readonly string[] = [
  "export const listed = { queryKey: ['golfers'] };",
  "export const asserted = { queryKey: ['golfers'] as const };",
];

const QUERY_KEY_INDIRECT_LINES: readonly string[] = [
  "const key = ['golfers'] as const;",
  'export const listed = { queryKey: key };',
];

const PARENT_IMPORT_LINE = "import type { User } from '../types';";
const ALIAS_IMPORT_LINE = "import type { User } from '@/shared/api/types';";
const DESIGN_DOC_IMPORT_LINE = "import designMd from '../../DESIGN.md?raw';";
const SLICE_IMPORT_LINE = "import { getJson } from '@/shared/api/client/core';";
const API_OBJECT_IMPORT_LINE = "import { api } from '@/shared/api/client';";

describe('query keys, parent imports, and api slices in eslint.config.js', () => {
  it.each(WARMED_FILES)('reports a queryKey array literal in %s', async (hostFile) => {
    const messages = await lintFixture(QUERY_KEY_LITERAL_LINES, hostFile);

    expect(reportedLines(messages, 'no-restricted-syntax', QUERY_KEY_LITERAL_LINES)).toEqual(QUERY_KEY_LITERAL_LINES);
  });

  it('allows a queryKey that is not an array literal', async () => {
    const messages = await lintFixture(QUERY_KEY_INDIRECT_LINES, PRODUCTION_FILE);

    expect(reportedLines(messages, 'no-restricted-syntax', QUERY_KEY_INDIRECT_LINES)).toEqual([]);
  });

  it('reports a parent import and allows the alias', async () => {
    const lines = [PARENT_IMPORT_LINE, ALIAS_IMPORT_LINE];
    const messages = await lintFixture(lines, CLIENT_SLICE_FILE);

    expect(reportedLines(messages, 'no-restricted-syntax', lines)).toEqual([PARENT_IMPORT_LINE]);
  });

  it('allows the design-doc raw import, which sits outside the @/ root', async () => {
    const messages = await lintFixture([DESIGN_DOC_IMPORT_LINE], DESIGN_DOC_FILE);

    expect(reportedLines(messages, 'no-restricted-syntax', [DESIGN_DOC_IMPORT_LINE])).toEqual([]);
  });

  it.each([PRODUCTION_FILE, TEST_FILE, BUTTON_FILE])('reports an api slice import in %s', async (hostFile) => {
    const messages = await lintFixture([SLICE_IMPORT_LINE], hostFile);

    expect(reportedLines(messages, 'no-restricted-imports', [SLICE_IMPORT_LINE])).toEqual([SLICE_IMPORT_LINE]);
  });

  it('allows the api object and a slice file importing its sibling core', async () => {
    const objectMessages = await lintFixture([API_OBJECT_IMPORT_LINE], PRODUCTION_FILE);
    const siblingMessages = await lintFixture(["import { getJson } from './core';"], CLIENT_SLICE_FILE);

    expect(reportedLines(objectMessages, 'no-restricted-imports', [API_OBJECT_IMPORT_LINE])).toEqual([]);
    expect(reportedLines(siblingMessages, 'no-restricted-imports', ["import { getJson } from './core';"])).toEqual([]);
  });
});
