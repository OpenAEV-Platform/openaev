import { IconButton, Menu, MenuContent, MenuItem, MenuTrigger, Tooltip, TooltipContent, TooltipTrigger } from '@filigran/design-system';
import { ImageOutlined, PictureAsPdfOutlined } from '@mui/icons-material';
import { useTheme } from '@mui/material/styles';
import { type RefObject, useState } from 'react';

import { useFormatter } from '../../../../components/i18n';
import { MESSAGING$ } from '../../../../utils/Environment';
import { type DashboardExportFormat, exportDashboard } from './dashboardExport';

interface Props {
  targetRef: RefObject<HTMLElement | null>;
  filename: string;
}

const ExportDashboardButtons = ({ targetRef, filename }: Props) => {
  const theme = useTheme();
  const { t } = useFormatter();
  const [exporting, setExporting] = useState(false);
  const [imageMenuOpen, setImageMenuOpen] = useState(false);

  const handleExport = async (format: DashboardExportFormat, withBackground: boolean) => {
    if (!targetRef.current || exporting) return;
    setExporting(true);
    try {
      await exportDashboard(targetRef.current, format, filename, withBackground ? theme.palette.background.default : undefined);
    } catch {
      MESSAGING$.notifyError(format === 'png' ? t('Dashboard cannot be exported to image') : t('Dashboard cannot be exported to pdf'));
    } finally {
      setExporting(false);
    }
  };

  return (
    <div style={{
      display: 'flex',
      gap: 8,
    }}
    >
      <Menu open={imageMenuOpen} onOpenChange={setImageMenuOpen}>
        <Tooltip>
          <TooltipTrigger asChild>
            <MenuTrigger asChild>
              <IconButton
                icon={<ImageOutlined fontSize="small" />}
                aria-label={t('Export to image')}
                priority="secondary"
                disabled={exporting}
              />
            </MenuTrigger>
          </TooltipTrigger>
          <TooltipContent>{t('Export to image')}</TooltipContent>
        </Tooltip>
        <MenuContent align="end">
          <MenuItem onSelect={() => handleExport('png', true)}>{t('With background')}</MenuItem>
          <MenuItem onSelect={() => handleExport('png', false)}>{t('Without background')}</MenuItem>
        </MenuContent>
      </Menu>
      <Tooltip>
        <TooltipTrigger asChild>
          <IconButton
            icon={<PictureAsPdfOutlined fontSize="small" />}
            aria-label={t('Export to PDF')}
            priority="secondary"
            disabled={exporting}
            onClick={() => handleExport('pdf', true)}
          />
        </TooltipTrigger>
        <TooltipContent>{t('Export to PDF')}</TooltipContent>
      </Tooltip>
    </div>
  );
};

export default ExportDashboardButtons;
