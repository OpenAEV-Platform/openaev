import { Box } from '@mui/material';

/** Three dots bouncing one after the other, shown after a pending label while the page polls. */
const PendingDots = () => (
  <Box
    component="span"
    aria-hidden
    sx={{
      'display': 'inline-flex',
      'marginLeft': '0.25em',
      'gap': '0.15em',
      '@keyframes oaev-pending-dot': {
        '0%, 60%, 100%': {
          transform: 'translateY(0)',
          opacity: 0.4,
        },
        '30%': {
          transform: 'translateY(-0.3em)',
          opacity: 1,
        },
      },
      '& > span': {
        'width': '0.3em',
        'height': '0.3em',
        'borderRadius': '50%',
        'backgroundColor': 'currentColor',
        'animation': 'oaev-pending-dot 1.2s ease-in-out infinite',
        '@media (prefers-reduced-motion: reduce)': { animation: 'none' },
      },
      '& > span:nth-of-type(2)': { animationDelay: '0.15s' },
      '& > span:nth-of-type(3)': { animationDelay: '0.3s' },
    }}
  >
    <span />
    <span />
    <span />
  </Box>
);

export default PendingDots;
