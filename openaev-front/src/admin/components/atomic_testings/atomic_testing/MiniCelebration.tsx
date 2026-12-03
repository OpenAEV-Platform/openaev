import { Box } from '@mui/material';
import { type FunctionComponent } from 'react';

import { type ExpectationOutcome } from './useInjectResultPolling';

const SPARK_COLORS = ['#ff5252', '#ffd740', '#69f0ae', '#40c4ff', '#e040fb', '#ff6e40', '#ffffff', '#ffd740'];

const noMotion = { '@media (prefers-reduced-motion: reduce)': { animation: 'none' } };

// A small firework that bursts again and again: eight sparks flying out from the centre
const MiniFirework = () => (
  <Box
    component="span"
    aria-hidden
    sx={{
      'position': 'relative',
      'display': 'inline-block',
      'width': 16,
      'height': 16,
      'flexShrink': 0,
      '@keyframes oaev-mini-spark': {
        '0%': {
          transform: 'translateY(0) scale(0.4)',
          opacity: 1,
        },
        '70%': {
          transform: 'translateY(-6px) scale(1)',
          opacity: 1,
        },
        '100%': {
          transform: 'translateY(-7px) scale(0.6)',
          opacity: 0,
        },
      },
      '& > span': {
        position: 'absolute',
        left: 7,
        top: 7,
        width: 2,
        height: 2,
      },
      '& > span > span': {
        display: 'block',
        width: 2,
        height: 2,
        borderRadius: '50%',
        animation: 'oaev-mini-spark 1.4s ease-out infinite',
        ...noMotion,
      },
    }}
  >
    {SPARK_COLORS.map((color, index) => (
      <span key={`${color}-${index}`} style={{ transform: `rotate(${index * 45}deg)` }}>
        <span style={{
          backgroundColor: color,
          boxShadow: `0 0 3px ${color}`,
        }}
        />
      </span>
    ))}
  </Box>
);

// A small crying face rocking, with a tear rolling down
const MiniCryingFace = () => (
  <Box
    component="span"
    aria-hidden
    sx={{
      'position': 'relative',
      'display': 'inline-block',
      'fontSize': 14,
      'lineHeight': 1,
      'flexShrink': 0,
      '@keyframes oaev-mini-sob': {
        from: { transform: 'rotate(-8deg)' },
        to: { transform: 'rotate(8deg)' },
      },
      '@keyframes oaev-mini-tear': {
        '0%': {
          transform: 'translateY(0)',
          opacity: 0,
        },
        '20%': { opacity: 1 },
        '100%': {
          transform: 'translateY(9px)',
          opacity: 0,
        },
      },
      '& > .oaev-mini-face': {
        display: 'inline-block',
        animation: 'oaev-mini-sob 0.5s ease-in-out infinite alternate',
        ...noMotion,
      },
      '& > .oaev-mini-tear': {
        position: 'absolute',
        left: 3,
        top: 9,
        width: 3,
        height: 4,
        borderRadius: '50% 50% 50% 50% / 60% 60% 40% 40%',
        backgroundColor: '#4fc3f7',
        opacity: 0,
        animation: 'oaev-mini-tear 1.2s ease-in infinite',
        ...noMotion,
      },
    }}
  >
    <span className="oaev-mini-face">😭</span>
    <span className="oaev-mini-tear" />
  </Box>
);

interface Props { outcome: ExpectationOutcome }

const MiniCelebration: FunctionComponent<Props> = ({ outcome }) => (outcome === 'success' ? <MiniFirework /> : <MiniCryingFace />);

export default MiniCelebration;
