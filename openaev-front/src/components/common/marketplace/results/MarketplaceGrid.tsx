import { useTheme } from '@mui/material/styles';
import { type FunctionComponent, type ReactNode } from 'react';

const MarketplaceGrid: FunctionComponent<{ children: ReactNode }> = ({ children }) => {
  const theme = useTheme();
  return (
    <div style={{
      display: 'grid',
      // Wide enough for a footer holding a status chip, three platforms and the Launch action.
      gridTemplateColumns: 'repeat(auto-fill, minmax(340px, 1fr))',
      gridAutoRows: '1fr',
      gap: theme.spacing(2),
    }}
    >
      {children}
    </div>
  );
};

export default MarketplaceGrid;
