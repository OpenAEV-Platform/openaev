import { Navbar, NavbarItem, NavbarSeparator, NavbarSubmenu, NavbarSubmenuItem } from '@filigran/design-system';
import { useTheme } from '@mui/material/styles';
import { Fragment, type FunctionComponent, type ReactNode } from 'react';
import { Link, useLocation } from 'react-router';

import useBannerSettings from '../../../../public/components/systembanners/useBannerSettings';
import useAuth from '../../../../utils/hooks/useAuth';
import { useFdsNavSurface, useFdsTheme } from '../../../../utils/hooks/useFdsThemeScope';
import { useFormatter } from '../../../i18n';
import MadeByFiligran from './MadeByFiligran';
import { hasHref, type NavMenuEntries, type NavMenuItem, type NavMenuItemWithHref, type NavMenuSubItem } from './nav-menu-model';
import { NAV_COLLAPSED_WIDTH, NAV_OPEN_WIDTH, NAV_WIDTH_TRANSITION } from './navbarConstants';
import { NavbarItemContent, NavbarSubmenuItemContent } from './NavbarRowContent';
import useNavbarState from './useNavbarState';

/**
 * Adapter between the product and the design system's `Navbar`.
 *
 * Boundary rule for everything in this folder — the library owns the widget,
 * the product owns the data, the routes and the state. A file here that exists
 * only to work around a library limitation is debt with a filed gap, not a
 * candidate for promotion to the library. The reasoning, and the verdict for
 * each file in this folder, is in fds-migration/IMPLEMENTATION-PLAYBOOK.md,
 * "What belongs to the library vs. to the product".
 */

/**
 * Highlight the exact page and any sub-route (e.g. /admin/integrations/deployed).
 * Home ('/admin') is a prefix of every route, so it stays exact-only.
 */
const isPathCurrent = (pathname: string, path: string): boolean => pathname === path
  || (path !== '/admin' && pathname.startsWith(`${path}/`));

const isItemCurrent = (pathname: string, item: Pick<NavMenuItem, 'path' | 'matchPaths'>): boolean => [item.path, ...(item.matchPaths ?? [])]
  .some(path => isPathCurrent(pathname, path));

const isSubItemCurrent = (pathname: string, subItem: NavMenuSubItem): boolean => (subItem.exact
  ? pathname === subItem.link
  : pathname.includes(subItem.link));

interface Props {
  entries: NavMenuEntries[];
  /** Rendered in the library's dedicated header slot (above the row list). */
  header?: (navOpen: boolean) => ReactNode;
  /** First row of the list itself, above the menu groups. */
  headerElement?: (navOpen: boolean) => ReactNode;
}

const AppNavbar: FunctionComponent<Props> = ({ entries = [], header, headerElement }) => {
  const { t } = useFormatter();
  const theme = useTheme();
  const location = useLocation();
  const { settings } = useAuth();
  const { bannerHeightNumber } = useBannerSettings(settings);
  const isWhitemarkEnabled = settings.platform_whitemark === 'true'
    && settings.platform_license?.license_is_validated === true;
  const { navOpen, toggleNav } = useNavbarState();
  const collapsed = !navOpen;

  const renderSingle = (item: NavMenuItem) => (
    <NavbarItem
      key={item.label}
      asChild
      tooltipLabel={t(item.label)}
    >
      <Link
        to={item.path}
        aria-label={t(item.label)}
        aria-current={isItemCurrent(location.pathname, item) ? 'page' : undefined}
      >
        <NavbarItemContent icon={item.icon()} label={t(item.label)} collapsed={collapsed} badge={item.badge} />
      </Link>
    </NavbarItem>
  );

  const renderGroup = (item: NavMenuItemWithHref) => {
    const subItems = (item.subItems ?? []).filter(subItem => subItem.userRight);
    if (subItems.length === 0) {
      return renderSingle(item);
    }
    return (
      <NavbarSubmenu
        key={item.label}
        label={t(item.label)}
        icon={item.icon()}
        // Applied by the library only while collapsed: the flyout trigger then
        // is a real link, so Ctrl/⌘-click on a collapsed group opens the group
        // landing page in a new tab instead of doing nothing. The router Link
        // keeps the tenant basename that a plain <a href> would drop.
        to={item.path}
        linkComponent={Link}
      >
        {subItems.map(subItem => (
          <NavbarSubmenuItem key={subItem.label} asChild>
            <Link
              to={subItem.link}
              aria-label={t(subItem.label)}
              aria-current={isSubItemCurrent(location.pathname, subItem) ? 'page' : undefined}
            >
              <NavbarSubmenuItemContent icon={subItem.icon?.()} label={t(subItem.label)} />
            </Link>
          </NavbarSubmenuItem>
        ))}
      </NavbarSubmenu>
    );
  };

  const renderItem = (item: NavMenuItem) => (hasHref(item) ? renderGroup(item) : renderSingle(item));

  const visibleEntries = entries
    .filter(entry => entry.userRight)
    .map(entry => entry.items.filter(item => item.userRight))
    .filter(items => items.length > 0);

  const headerNode = headerElement?.(navOpen);

  const railWidth = collapsed ? NAV_COLLAPSED_WIDTH : NAV_OPEN_WIDTH;

  // The rail's own colour: a composite token, scoped here — see useFdsNavSurface.
  const { mode, custom } = useFdsTheme();
  const navSurface = useFdsNavSurface(custom.nav, mode);

  return (
    <>
      {/* FDS-WORKAROUND #20: in-flow spacer holding the fixed rail's place — remove when `Navbar` ships the spacer — see fds-migration/LIBRARY-FEEDBACK.md */}
      <div
        data-testid="navbar-spacer"
        aria-hidden="true"
        style={{
          width: `${railWidth}px`,
          flexShrink: 0,
          transition: NAV_WIDTH_TRANSITION,
        }}
      />
      <Navbar
        aria-label={t('Main navigation')}
        className="app-navbar"
        collapsed={collapsed}
        onCollapsedChange={toggleNav}
        header={header?.(navOpen)}
        // Only the wordmark is pinned to the bottom; the library renders its collapse toggle below this slot.
        footer={!isWhitemarkEnabled ? <MadeByFiligran collapsed={collapsed} /> : undefined}
        // FDS-WORKAROUND #20: fixed, never sticky — `sticky` drifted 0.41px — remove when the library positions the rail — see fds-migration/LIBRARY-FEEDBACK.md
        // The library ships no positioning/z-index (NavbarProps only extends the
        // native <nav> props), so the product owns the stacking level too: without
        // an explicit zIndex the fixed rail sits at `auto` and horizontally-scrolled
        // content in the in-flow <main> paints over it. Mirror the TopBar's Header,
        // which sets theme.zIndex.appBar for the same reason.
        style={{
          ...navSurface,
          position: 'fixed',
          top: bannerHeightNumber,
          left: 0,
          height: `calc(100dvh - ${2 * bannerHeightNumber}px)`,
          zIndex: theme.zIndex.appBar,
        }}
      >
        {headerNode && (
          <>
            {headerNode}
            <NavbarSeparator />
          </>
        )}
        {visibleEntries.map((items, index) => (
        // Groups are positional, they carry no identity of their own; the rows
        // inside them are keyed by label.
          <Fragment key={index}>
            {index !== 0 && <NavbarSeparator />}
            {items.map(renderItem)}
          </Fragment>
        ))}
      </Navbar>
    </>
  );
};

export default AppNavbar;
