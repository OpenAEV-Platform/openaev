import '@testing-library/jest-dom/vitest';

import { TooltipProvider } from '@filigran/design-system';
import { createTheme, ThemeProvider } from '@mui/material/styles';
import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { IntlProvider } from 'react-intl';
import { afterEach, describe, expect, it, vi } from 'vitest';

import { type EndpointImportReport } from '../../../../../utils/api-types';

const importEndpointsMock = vi.fn();
const navigateMock = vi.fn();

vi.mock('../../../../../actions/assets/endpoint-actions', () => ({ importEndpoints: (...args: unknown[]) => importEndpointsMock(...args) }));
vi.mock('react-router', () => ({ useNavigate: () => navigateMock }));

// Imported after the mocks so the component picks them up.
const { default: ImportUploaderEndpoints } = await import('../../../../../admin/components/assets/endpoints/ImportUploaderEndpoints');

const theme = createTheme();

const renderComponent = () =>
  render(
    <ThemeProvider theme={theme}>
      <TooltipProvider>
        <IntlProvider locale="en" defaultLocale="en" onError={() => {}}>
          <ImportUploaderEndpoints />
        </IntlProvider>
      </TooltipProvider>
    </ThemeProvider>,
  );

const uploadFile = () => {
  const input = document.querySelector('input[type="file"]') as HTMLInputElement;
  const file = new File(['asset_name'], 'endpoints.csv', { type: 'text/csv' });
  fireEvent.change(input, { target: { files: [file] } });
};

const report: EndpointImportReport = {
  endpoint_import_created_markings: [],
  endpoint_import_report: {
    import_columns: ['asset_name'],
    import_created: 1,
    import_ignored: 0,
    import_skipped: 0,
    import_rows: [],
  },
};

describe('ImportUploaderEndpoints', () => {
  afterEach(() => {
    cleanup();
    vi.clearAllMocks();
  });

  it('opens the report and keeps the list until it is closed when the import returns a report', async () => {
    // Arrange
    importEndpointsMock.mockResolvedValue(report);
    renderComponent();

    // Act
    uploadFile();

    // Assert
    expect(await screen.findByRole('dialog')).toBeInTheDocument();
    expect(navigateMock).not.toHaveBeenCalled();
  });

  it('shows each created marking with its label when the import created markings', async () => {
    // Arrange
    importEndpointsMock.mockResolvedValue({
      ...report,
      endpoint_import_created_markings: [{
        marking_definition_type: 'tlp',
        marking_definition_definition: 'amber',
        marking_definition_color: '#ffc000',
        marking_definition_order: 3,
        marking_definition_id: 'marking-amber',
        marking_definition_protected: false,
        marking_definition_created_at: '2026-12-10T00:00:00Z',
      }],
    });
    renderComponent();

    // Act
    uploadFile();

    // Assert
    expect(await screen.findByText('TLP:AMBER')).toBeInTheDocument();
  });

  it('reloads the list straight away when the import returns no report', async () => {
    // Arrange
    importEndpointsMock.mockResolvedValue(null);
    renderComponent();

    // Act
    uploadFile();

    // Assert
    await waitFor(() => expect(navigateMock).toHaveBeenCalledWith(0));
    expect(screen.queryByRole('dialog')).not.toBeInTheDocument();
  });
});
