import type { ReactNode } from 'react';
import { LazyMotion, MotionConfig, type FeatureBundle } from 'motion/react';

let featuresLoaded: Promise<void> = Promise.resolve();

/**
 * Its own chunk: `domMax` is about 30 kB gzipped, and a glide only plays on a refresh, long after the page loads.
 * Until it arrives an `m.*` element renders plain.
 */
function loadFeatures(): Promise<FeatureBundle> {
  const pending = import('./motionFeatures').then((module) => module.default);
  // The rejection stays on the promise LazyMotion holds; this branch only records arrival.
  featuresLoaded = pending.then(
    () => undefined,
    () => undefined,
  );
  return pending;
}

/** A second `import()` resolves on its own and leaves the transition that mounts `m.*` unflushed. */
export function motionFeaturesLoaded(): Promise<void> {
  return featuresLoaded;
}

/**
 * `strict` makes a `motion.*` component throw in development: use `m.*`, which carries only the features loaded
 * here. Layout animation needs `domMax`. `reducedMotion="user"` drops movement for a visitor who asks the OS for less.
 */
export default function MotionProvider({ children }: { children: ReactNode }): ReactNode {
  return (
    <LazyMotion features={loadFeatures} strict>
      <MotionConfig reducedMotion="user">{children}</MotionConfig>
    </LazyMotion>
  );
}
