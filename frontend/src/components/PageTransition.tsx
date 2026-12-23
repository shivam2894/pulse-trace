import React from 'react';
import { LazyMotion, domAnimation, m, useReducedMotion } from 'motion/react';
import { PT_REDUCED_TRANSITION, PT_TRANSITION_FAST } from '../motion/presets';

export const PageTransition: React.FC<{ children: React.ReactNode; routeKey?: string }> = ({
  children,
  routeKey,
}) => {
  const shouldReduceMotion = useReducedMotion();

  return (
    <LazyMotion features={domAnimation}>
      {shouldReduceMotion ? (
        <m.div
          key={routeKey}
          initial={{ opacity: 0 }}
          animate={{ opacity: 1 }}
          transition={PT_REDUCED_TRANSITION}
        >
          {children}
        </m.div>
      ) : (
        <m.div
          key={routeKey}
          initial={{ opacity: 0, y: 4 }}
          animate={{ opacity: 1, y: 0 }}
          transition={PT_TRANSITION_FAST}
        >
          {children}
        </m.div>
      )}
    </LazyMotion>
  );
};
