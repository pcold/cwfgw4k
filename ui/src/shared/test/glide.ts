import { act } from '@testing-library/react';
import { MotionGlobalConfig } from 'motion/react';
import { onTestFinished, vi } from 'vitest';
import { motionFeaturesLoaded } from '@/shared/components/MotionProvider';

const ROW_HEIGHT = 40;

function rowsAbove(element: Element): number {
  const parent = element.parentElement;
  return parent === null ? 0 : Array.from(parent.children).indexOf(element) + rowsAbove(parent);
}

/**
 * jsdom lays nothing out, so every box measures zero and a reorder moves nothing for motion to animate. This stacks
 * each element by its index among its siblings plus each ancestor's, so content mounted above a list shifts its
 * rows as a browser would, for the rest of the test.
 */
export function stackByTreeIndex(): void {
  const spy = vi.spyOn(Element.prototype, 'getBoundingClientRect').mockImplementation(function stacked(this: Element) {
    return DOMRect.fromRect({ x: 0, y: rowsAbove(this) * ROW_HEIGHT, width: 100, height: ROW_HEIGHT });
  });
  onTestFinished(() => spy.mockRestore());
}

/**
 * Motion runs a glide on the wall clock, so on a slow runner it can finish before a test looks, leaving no transform.
 * Frames still run on a frozen clock, so a glide gets its first transform from the old place and holds there.
 * Even reduced motion's instant move never lands on it, so a reduced-motion test keeps the real clock.
 */
export function freezeMotionClock(): void {
  MotionGlobalConfig.useManualTiming = true;
  onTestFinished(() => {
    MotionGlobalConfig.useManualTiming = false;
  });
}

/**
 * The bundle's transition can land after two frames, so a reorder is still a plain element and never glides.
 * Motion then measures on one frame and writes the first transform on the next.
 * Frames rather than a wall-clock timeout, so a slow runner's measurement still lands.
 */
export async function elapseFrames(): Promise<void> {
  await act(async () => {
    await motionFeaturesLoaded();
  });
  await act(() => new Promise((resolve) => requestAnimationFrame(() => requestAnimationFrame(resolve))));
}

/** A glide plays as a translate from the old place; a remounted row has no transform, a reduced-motion one `none`. */
export function isGliding(row: HTMLElement): boolean {
  return row.style.transform.startsWith('translate');
}
