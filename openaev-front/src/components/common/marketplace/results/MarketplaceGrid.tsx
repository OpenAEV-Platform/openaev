import { useTheme } from '@mui/material/styles';
import { type FunctionComponent, type ReactNode } from 'react';

const DEFAULT_MIN_CARD_WIDTH = 280;

interface Props {
  children: ReactNode;
  minCardWidth?: number;
}

const MarketplaceGrid: FunctionComponent<Props> = ({ children, minCardWidth = DEFAULT_MIN_CARD_WIDTH }) => {
  const theme = useTheme();
  return (
    <div style={{
      display: 'grid',
      gridTemplateColumns: `repeat(auto-fill, minmax(${minCardWidth}px, 1fr))`,
      gridAutoRows: '1fr',
      gap: theme.spacing(2),
    }}
    >
      {children}
    </div>
  );
};

export default MarketplaceGrid;
