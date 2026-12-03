/** Breathing effect for a status still waiting for its result. */
const pendingPulseSx = {
  '@keyframes oaev-pending-pulse': {
    '0%, 100%': { opacity: 1 },
    '50%': { opacity: 0.45 },
  },
  'animation': 'oaev-pending-pulse 1.6s ease-in-out infinite',
  '@media (prefers-reduced-motion: reduce)': { animation: 'none' },
};

export default pendingPulseSx;
