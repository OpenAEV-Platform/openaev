import { type FunctionComponent, useEffect, useRef, useState } from 'react';
import { createPortal } from 'react-dom';

import { useFormatter } from '../../../../components/i18n';
import { type ExpectationOutcome } from './useInjectResultPolling';

const DURATION_MS = 5000;
const LAUNCH_WINDOW_MS = DURATION_MS - 1500;
const GRAVITY = 0.15;
const COLORS = ['#ff5252', '#ffd740', '#69f0ae', '#40c4ff', '#e040fb', '#ff6e40', '#ffffff'];

interface Rocket {
  x: number;
  y: number;
  vy: number;
}

interface Spark {
  x: number;
  y: number;
  vx: number;
  vy: number;
  life: number;
  color: string;
}

const randomColor = () => COLORS[Math.floor(Math.random() * COLORS.length)];

const Fireworks = () => {
  const canvasRef = useRef<HTMLCanvasElement>(null);

  useEffect(() => {
    const canvas = canvasRef.current;
    const context = canvas?.getContext('2d');
    if (!canvas || !context) {
      return undefined;
    }
    canvas.width = window.innerWidth;
    canvas.height = window.innerHeight;
    const { width, height } = canvas;

    const rockets: Rocket[] = [];
    let sparks: Spark[] = [];
    const start = performance.now();
    let nextLaunch = start;
    let frame = 0;

    const launch = () => {
      const targetY = height * (0.1 + Math.random() * 0.35);
      // Launch speed that brings the rocket to its apex at targetY
      rockets.push({
        x: width * (0.1 + Math.random() * 0.8),
        y: height,
        vy: -Math.sqrt(2 * GRAVITY * (height - targetY)),
      });
    };

    const explode = (x: number, y: number) => {
      const color = randomColor();
      const count = 80 + Math.floor(Math.random() * 60);
      for (let i = 0; i < count; i += 1) {
        const angle = Math.random() * Math.PI * 2;
        const speed = 1.5 + Math.random() * 6;
        sparks.push({
          x,
          y,
          vx: Math.cos(angle) * speed,
          vy: Math.sin(angle) * speed,
          life: 1,
          color: Math.random() < 0.2 ? randomColor() : color,
        });
      }
    };

    const tick = (now: number) => {
      if (now - start < LAUNCH_WINDOW_MS && now >= nextLaunch) {
        launch();
        if (Math.random() < 0.4) {
          launch();
        }
        nextLaunch = now + 200 + Math.random() * 350;
      }

      // Fade the previous frame towards transparent so the trails vanish over the page
      context.globalCompositeOperation = 'destination-out';
      context.fillStyle = 'rgba(0, 0, 0, 0.25)';
      context.fillRect(0, 0, width, height);
      context.globalCompositeOperation = 'lighter';

      for (let i = rockets.length - 1; i >= 0; i -= 1) {
        const rocket = rockets[i];
        rocket.y += rocket.vy;
        rocket.vy += GRAVITY;
        context.fillStyle = '#fff8e1';
        context.beginPath();
        context.arc(rocket.x, rocket.y, 2.5, 0, Math.PI * 2);
        context.fill();
        if (rocket.vy >= -0.5) {
          explode(rocket.x, rocket.y);
          rockets.splice(i, 1);
        }
      }

      sparks = sparks.filter(spark => spark.life > 0);
      sparks.forEach((spark) => {
        spark.vx *= 0.98;
        spark.vy = spark.vy * 0.98 + 0.05;
        spark.x += spark.vx;
        spark.y += spark.vy;
        spark.life -= 0.011;
        context.globalAlpha = Math.max(spark.life, 0);
        context.fillStyle = spark.color;
        context.beginPath();
        context.arc(spark.x, spark.y, 2.2, 0, Math.PI * 2);
        context.fill();
      });
      context.globalAlpha = 1;

      frame = requestAnimationFrame(tick);
    };
    frame = requestAnimationFrame(tick);

    return () => cancelAnimationFrame(frame);
  }, []);

  return (
    <canvas
      ref={canvasRef}
      style={{
        position: 'absolute',
        inset: 0,
        width: '100%',
        height: '100%',
      }}
    />
  );
};

// Left and right eye of the emoji, as a share of its width, and the delay of each tear
const TEARS = [
  {
    left: '27%',
    delay: '0s',
  },
  {
    left: '73%',
    delay: '0.35s',
  },
  {
    left: '30%',
    delay: '0.7s',
  },
  {
    left: '70%',
    delay: '1.05s',
  },
  {
    left: '25%',
    delay: '1.4s',
  },
  {
    left: '75%',
    delay: '1.75s',
  },
];

const CryingFace = () => (
  <div
    className="oaev-celebration-sob"
    style={{
      position: 'relative',
      fontSize: 'min(40vw, 40vh)',
      lineHeight: 1,
    }}
  >
    <span role="img" aria-hidden="true">😭</span>
    {TEARS.map(tear => (
      <span
        key={`${tear.left}-${tear.delay}`}
        className="oaev-celebration-tear"
        style={{
          left: tear.left,
          animationDelay: tear.delay,
        }}
      />
    ))}
  </div>
);

const STYLES = `
@keyframes oaev-celebration-sob {
  from { transform: rotate(-4deg) scale(1); }
  to { transform: rotate(4deg) scale(1.06); }
}
@keyframes oaev-celebration-tear {
  0% { transform: translateY(0) scale(0.6); opacity: 0; }
  10% { opacity: 1; }
  100% { transform: translateY(70vh) scale(1.2); opacity: 0; }
}
@keyframes oaev-celebration-in {
  from { opacity: 0; transform: scale(0.6); }
  to { opacity: 1; transform: scale(1); }
}
.oaev-celebration-sob {
  animation: oaev-celebration-in 0.4s ease-out, oaev-celebration-sob 0.5s ease-in-out 0.4s infinite alternate;
}
.oaev-celebration-tear {
  position: absolute;
  top: 55%;
  width: 0.07em;
  height: 0.1em;
  border-radius: 50% 50% 50% 50% / 60% 60% 40% 40%;
  background: #4fc3f7;
  box-shadow: 0 0 0.02em #b3e5fc inset;
  opacity: 0;
  animation: oaev-celebration-tear 1.6s ease-in infinite;
}
.oaev-celebration-title {
  animation: oaev-celebration-in 0.5s ease-out;
}
`;

interface Props {
  outcome: ExpectationOutcome;
  onClose: () => void;
}

const isTabVisible = () => document.visibilityState === 'visible';

const useTabVisible = () => {
  const [visible, setVisible] = useState(isTabVisible);
  useEffect(() => {
    const onVisibilityChange = () => setVisible(isTabVisible());
    document.addEventListener('visibilitychange', onVisibilityChange);
    return () => document.removeEventListener('visibilitychange', onVisibilityChange);
  }, []);
  return visible;
};

/**
 * Full screen animation shown when the expectations of an inject leave PENDING: fireworks when the
 * defense held, a crying face when the attack got through. A click or five seconds close it.
 * While the tab is in the background it is held, and the tab title shows an emoji, so it plays
 * when the user comes back to the tab.
 */
const ExpectationOutcomeCelebration: FunctionComponent<Props> = ({ outcome, onClose }) => {
  const { t } = useFormatter();
  const visible = useTabVisible();

  useEffect(() => {
    if (!visible) {
      return undefined;
    }
    const timer = setTimeout(onClose, DURATION_MS);
    return () => clearTimeout(timer);
  }, [visible, onClose]);

  useEffect(() => {
    if (visible) {
      return undefined;
    }
    const title = document.title;
    document.title = `${outcome === 'success' ? '🎆' : '😭'} ${title}`;
    return () => {
      document.title = title;
    };
  }, [visible, outcome]);

  if (!visible) {
    return null;
  }

  return createPortal(
    <div
      role="presentation"
      onClick={onClose}
      style={{
        position: 'fixed',
        inset: 0,
        zIndex: 99999,
        display: 'flex',
        flexDirection: 'column',
        alignItems: 'center',
        justifyContent: 'center',
        overflow: 'hidden',
        cursor: 'pointer',
        backgroundColor: outcome === 'success' ? 'rgba(0, 0, 0, 0.45)' : 'rgba(10, 25, 50, 0.6)',
      }}
    >
      <style>{STYLES}</style>
      {outcome === 'success' ? <Fireworks /> : <CryingFace />}
      <div
        className="oaev-celebration-title"
        style={{
          position: 'relative',
          marginTop: 24,
          color: '#ffffff',
          fontSize: 'min(8vw, 64px)',
          fontWeight: 700,
          textAlign: 'center',
          textShadow: '0 2px 16px rgba(0, 0, 0, 0.7)',
        }}
      >
        {outcome === 'success' ? t('Defense held!') : t('The attack got through')}
      </div>
    </div>,
    document.body,
  );
};

export default ExpectationOutcomeCelebration;
