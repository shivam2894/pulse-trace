import React from 'react';
import { LazyMotion, domAnimation, m, useReducedMotion } from 'motion/react';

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
          transition={{ duration: 0.12, ease: [0.23, 1, 0.32, 1] }}
        >
          {children}
        </m.div>
      ) : (
        <m.div
          key={routeKey}
          initial={{ opacity: 0, y: 4 }}
          animate={{ opacity: 1, y: 0 }}
          transition={{ duration: 0.16, ease: [0.23, 1, 0.32, 1] }}
        >
          {children}
        </m.div>
      )}
    </LazyMotion>
  );
};
