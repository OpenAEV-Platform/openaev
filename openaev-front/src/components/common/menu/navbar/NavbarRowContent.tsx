import { Chip } from '@filigran/design-system';
import { type FunctionComponent, type ReactElement, type ReactNode } from 'react';

/**
 * Why this file exists, and why it is product-side rather than in the library:
 * `NavbarItem` / `NavbarSubmenuItem` ignore their own `icon` / `showIcon` /
 * `chevron` props under `asChild`, because Radix's `Slot` cannot inject wrapper
 * elements into an arbitrary child. Every row here IS a router `Link`, so that
 * Ctrl/⌘-click and "open in new tab" work — which forces `asChild` on every
 * row, which in turn forces the consumer to re-declare the row anatomy.
 *
 * The class names below are the library's own, copied from `NavbarItem.tsx` /
 * `NavbarSubmenu.tsx`, not invented. They are kept in this one file so the debt
 * stays countable and disappears in one move when the library gains a link
 * destination — see fds-migration/LIBRARY-FEEDBACK.md, "NavbarItem has no link
 * destination".
 */

const iconSpanStyle = { display: 'inline-flex' } as const;

// The icon tones of the library's `NavbarItem` icon span: secondary at rest,
// primary on hover, focus and the current row, disabled last so it wins.
const EXPANDED_ICON_TONES = [
  'text-default-secondary',
  'group-hover:text-default-primary',
  'group-focus-visible:text-default-primary',
  'group-[[aria-current=page]]:text-default-primary',
  'group-data-[disabled]:text-default-disabled',
].join(' ');

interface RowProps {
  icon?: ReactElement;
  label: ReactNode;
  /** Count of work waiting behind the row, with its accessible label (e.g. "2 to review"). */
  badge?: {
    count: number;
    label: string;
  };
  /** Ancestor `Navbar` collapse state — not derivable here, the library
   *  computes it internally and does not expose it to `asChild` children. */
  collapsed: boolean;
}

export const NavbarItemContent: FunctionComponent<RowProps> = ({ icon, label, collapsed, badge }) => (
  <>
    {icon && (
      <span
        className={`inline-flex shrink-0 ${collapsed ? 'text-default-primary mr-0.5' : EXPANDED_ICON_TONES}`}
        style={iconSpanStyle}
        aria-hidden="true"
      >
        {icon}
      </span>
    )}
    <span className={`flex-1 truncate text-left ${collapsed ? 'sr-only' : ''}`}>{label}</span>
    {badge && badge.count > 0 && (
      collapsed
        ? (
            <>
              {/* Collapsed rail: a dot on the row says "something waits here"; the count is announced. */}
              <span
                aria-hidden="true"
                style={{
                  width: 6,
                  height: 6,
                  borderRadius: '50%',
                  backgroundColor: 'var(--color-feedback-warning-primary)',
                  alignSelf: 'flex-start',
                  marginLeft: -4,
                }}
              />
              <span className="sr-only">{badge.label}</span>
            </>
          )
        : <Chip size="sm" severity="medium" label={String(badge.count)} aria-label={badge.label} />
    )}
  </>
);

/** Anatomy of a `NavbarSubmenuItem` row — never hides its label when collapsed. */
export const NavbarSubmenuItemContent: FunctionComponent<Omit<RowProps, 'collapsed'>> = ({ icon, label }) => (
  <>
    {icon && (
      // The icon takes the row's own ink instead of forcing the secondary one:
      // idle they are the same value, and on the current row the glyph turns
      // with its label instead of staying grey beside it.
      <span className="inline-flex shrink-0" style={iconSpanStyle} aria-hidden="true">
        {icon}
      </span>
    )}
    <span className="flex-1 truncate text-left">{label}</span>
  </>
);
