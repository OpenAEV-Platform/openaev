import {
  Card,
  CardHeader,
  CardInfo,
  CardInfoGroup,
  CardOverview,
  CardTitle,
  Thumbnail,
} from '@filigran/design-system';
import { Link } from 'react-router';

import CVSSBadge from '../../../../components/CvssBadge';
import FindingIcon from '../../../../components/FindingIcon';
import { useFormatter } from '../../../../components/i18n';
import { type FindingSimple } from '../../../../utils/api-types';
import ContractOutputElementType from '../ContractOutputElementType';

interface Props { finding: FindingSimple }

const FindingCard = ({ finding }: Props) => {
  const { t, fldt } = useFormatter();

  return (
    <Card data-testid="finding-card" to={`/admin/findings/${finding.finding_id}`} linkComponent={Link}>
      <CardHeader
        icon={(
          // One layer above the card, as the Figma Card_Header draws it.
          <Thumbnail elevation={2}>
            <FindingIcon findingType={finding.finding_type} />
          </Thumbnail>
        )}
      >
        <CardOverview>{t(ContractOutputElementType[finding.finding_type] ?? finding.finding_type)}</CardOverview>
        <CardTitle>{finding.finding_value}</CardTitle>
      </CardHeader>
      <CardInfoGroup>
        {/* Only a CVE has a score: a CVE the platform has no score for shows no information. */}
        {finding.finding_type === 'cve' && finding.finding_cvss_score != null && <CardInfo value={<CVSSBadge score={finding.finding_cvss_score} />} />}
        {/* A finding is on one location: its asset, or none (a user, for phishing). */}
        <CardInfo label={`${t('Asset')}:`} value={finding.finding_asset?.asset_name ?? '-'} />
        <CardInfo label={`${t('Last seen')}:`} value={fldt(finding.finding_last_seen)} />
      </CardInfoGroup>
    </Card>
  );
};

export default FindingCard;
