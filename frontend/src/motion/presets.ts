import type { Transition } from 'motion/react';

/** Precision Instrument easing curve (smooth deceleration, zero bounce). */
export const PT_EASE = [0.23, 1, 0.32, 1] as const;

export const PT_DURATION = {
  fast: 0.14,
  base: 0.2,
  modal: 0.24,
} as const;

export const PT_TRANSITION_FAST: Transition = {
  duration: PT_DURATION.fast,
  ease: PT_EASE,
};

export const PT_TRANSITION_BASE: Transition = {
  duration: PT_DURATION.base,
  ease: PT_EASE,
};

export const PT_TRANSITION_MODAL: Transition = {
  duration: PT_DURATION.modal,
  ease: PT_EASE,
};

export const PT_REDUCED_TRANSITION: Transition = {
  duration: 0.12,
  ease: PT_EASE,
};
