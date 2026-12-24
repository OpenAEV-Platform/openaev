import { ListItem, ListItemButton, ListItemIcon, ListItemText, type SvgIconProps } from '@mui/material';
import { type ComponentType, type CSSProperties, type ReactNode } from 'react';
import { Link } from 'react-router';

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
  /** Makes each row a router link, so that it can be opened in a new tab. */
  rowLink?: (item: T) => string;
  itemWidth?: Record<string, CSSProperties>;
}

const PaginatedList = <T, >({ Icon, renderIcon, secondaryAction, headers, items, rowKey, onRowClick, rowLink, itemWidth = {} }: Props<T>) => {
  const bodyItemsStyles = useBodyItemsStyles();
  const isClickable = !!onRowClick || !!rowLink;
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

        let row = rowContent;
        if (rowLink) {
          row = (
            <ListItemButton component={Link} to={rowLink(item)} sx={{ height: 50 }}>
              {rowContent}
            </ListItemButton>
          );
        } else if (onRowClick) {
          row = (
            <ListItemButton onClick={() => onRowClick(item)} sx={{ height: 50 }}>
              {rowContent}
            </ListItemButton>
          );
        }

        return (
          <ListItem
            key={String(item[rowKey])}
            divider
            disablePadding={isClickable}
            secondaryAction={secondaryAction?.(item)}
            // When the row is clickable the fixed height lives on the button so
            // its hover highlight fills the whole row (no "double line" gap);
            // otherwise it lives on the item itself.
            style={isClickable ? undefined : { height: 50 }}
          >
            {row}
          </ListItem>
        );
      })}
    </>
  );
};

export default PaginatedList;
