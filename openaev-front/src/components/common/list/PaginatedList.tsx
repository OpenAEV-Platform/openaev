import { ListItem, ListItemButton, ListItemIcon, ListItemText, type SvgIconProps } from '@mui/material';
import { type ComponentType, type CSSProperties, type ReactNode } from 'react';

import useBodyItemsStyles from '../queryable/style/style';
import { type Header } from '../SortHeadersList';

interface Props<T> {
  Icon?: ComponentType<SvgIconProps>;
  renderIcon?: (item: T) => ReactNode;
  secondaryAction?: (item: T) => ReactNode;
  headers: Header[];
  items: T[];
  rowKey: keyof T;
  onRowClick?: (item: T) => void;
  itemWidth?: Record<string, CSSProperties>;
}

const PaginatedList = <T, >({ Icon, renderIcon, secondaryAction, headers, items, rowKey, onRowClick, itemWidth = {} }: Props<T>) => {
  const bodyItemsStyles = useBodyItemsStyles();
  return (
    <>
      {items.map((item: T) => {
        const rowIcon = renderIcon ? renderIcon(item) : Icon && <Icon color="primary" />;
        const rowContent = (
          <>
            {rowIcon && <ListItemIcon>{rowIcon}</ListItemIcon>}
            <ListItemText primary={(
              <div style={bodyItemsStyles.bodyItems}>
                {headers.map(header => (
                  <div
                    key={header.field}
                    style={{
                      ...bodyItemsStyles.bodyItem,
                      ...{ width: itemWidth?.[header.field]?.width },
                    }}
                  >
                    {header.value?.(item)}
                  </div>
                ))}
              </div>
            )}
            />
          </>
        );

        return (
          <ListItem
            key={String(item[rowKey])}
            divider
            disablePadding={!!onRowClick}
            secondaryAction={secondaryAction?.(item)}
            // When the row is clickable the fixed height lives on the button so
            // its hover highlight fills the whole row (no "double line" gap);
            // otherwise it lives on the item itself.
            style={onRowClick ? undefined : { height: 50 }}
          >
            {onRowClick
              ? (
                  <ListItemButton onClick={() => onRowClick(item)} sx={{ height: 50 }}>
                    {rowContent}
                  </ListItemButton>
                )
              : rowContent}
          </ListItem>
        );
      })}
    </>
  );
};

export default PaginatedList;
