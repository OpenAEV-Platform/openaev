import { AccountTreeOutlined, BugReportOutlined, LanguageOutlined, RouterOutlined } from '@mui/icons-material';
import { type FunctionComponent } from 'react';

import { type LabVmCategory } from './labVmCatalog';

interface Props { category: string | undefined }

const LabVmCategoryIcon: FunctionComponent<Props> = ({ category }) => {
  switch (category as LabVmCategory | undefined) {
    case 'Active Directory':
      return <AccountTreeOutlined color="primary" />;
    case 'Web application':
      return <LanguageOutlined color="primary" />;
    case 'CVE lab':
      return <BugReportOutlined color="primary" />;
    default:
      return <RouterOutlined color="primary" />;
  }
};

export default LabVmCategoryIcon;
