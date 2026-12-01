import '@testing-library/jest-dom/vitest';

import { TooltipProvider } from '@filigran/design-system';
import { cleanup, render, screen } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

import Drawer from '../../../components/common/Drawer';
import useBannerSettings from '../../../public/components/systembanners/useBannerSettings';
import { TOP_BANNER_HEIGHT } from '../../../public/components/trialbanners/constants';

vi.mock('../../../public/components/systembanners/useBannerSettings', () => ({ default: vi.fn() }));
vi.mock('../../../utils/hooks/useAuth', () => ({ default: () => ({ settings: {} }) }));
vi.mock('../../../components/i18n', () => ({ useFormatter: () => ({ t: (value: string) => value }) }));

/** Fixture copy, bound in a constant: `i18next/no-literal-string` cannot tell a test fixture from user-facing copy. */
const SUBMIT_LABEL = 'Create';

const mockBannerHeight = (bannerHeightNumber: number) => {
  vi.mocked(useBannerSettings).mockReturnValue({
    bannerByLevel: undefined,
    bannerHeight: `${bannerHeightNumber}px`,
    bannerHeightNumber,
  });
};

const renderDrawer = (variant?: 'full' | 'half') => {
  render(
    <TooltipProvider>
      <Drawer open handleClose={vi.fn()} title="Create a scenario" variant={variant}>
        <button type="button">{SUBMIT_LABEL}</button>
      </Drawer>
    </TooltipProvider>,
  );
  const paper = document.querySelector('.MuiDrawer-paper');
  if (!(paper instanceof HTMLElement)) {
    throw new Error('The drawer paper is not rendered');
  }
  return paper;
};

describe('Drawer', () => {
  beforeEach(() => {
    mockBannerHeight(0);
  });

  afterEach(() => {
    cleanup();
    vi.resetAllMocks();
  });

  describe('with a top banner displayed', () => {
    it.each(['half', 'full'] as const)('keeps the bottom of the %s paper on the viewport bottom edge', (variant) => {
      // Arrange
      mockBannerHeight(TOP_BANNER_HEIGHT);

      // Act
      const paper = renderDrawer(variant);

      // Assert: top is shifted below the banner, bottom is pinned and the height follows (not `100%` of the viewport)
      const style = getComputedStyle(paper);
      expect(style.top).toBe(`${TOP_BANNER_HEIGHT}px`);
      expect(style.bottom).toBe('0px');
      expect(style.height).toBe('auto');
      // jsdom resolves `100vh` to the window height
      expect(style.minHeight).toBe(`calc(${window.innerHeight}px - ${TOP_BANNER_HEIGHT}px)`);
    });

    it('stacks the heights of several system banner messages', () => {
      // Arrange
      const systemBannerHeight = 2 * 18 + 16;
      mockBannerHeight(systemBannerHeight);

      // Act
      const style = getComputedStyle(renderDrawer());

      // Assert
      expect(style.top).toBe(`${systemBannerHeight}px`);
      expect(style.bottom).toBe('0px');
      expect(style.height).toBe('auto');
    });

    it('still renders the body, so the footer buttons stay reachable inside the drawer', () => {
      // Arrange
      mockBannerHeight(TOP_BANNER_HEIGHT);

      // Act
      const paper = renderDrawer();

      // Assert
      expect(paper).toContainElement(screen.getByRole('button', { name: SUBMIT_LABEL }));
      expect(getComputedStyle(paper).overflow).toBe('auto');
    });
  });

  describe('without a banner', () => {
    it('fills the whole viewport height', () => {
      // Arrange
      mockBannerHeight(0);

      // Act
      const style = getComputedStyle(renderDrawer());

      // Assert
      expect(style.top).toBe('0px');
      expect(style.bottom).toBe('0px');
      expect(style.height).toBe('auto');
      expect(style.minHeight).toBe(`calc(${window.innerHeight}px - 0px)`);
    });
  });
});
