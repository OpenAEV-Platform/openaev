import {
  Card,
  CardHeader,
  CardInfo,
  CardInfoGroup,
  CardOverview,
  CardTitle,
} from '@filigran/design-system';
import { Link } from 'react-router';

import CardThumbnail from '../../../../components/common/card/CardThumbnail';
import FindingIcon from '../../../../components/FindingIcon';
import { useFormatter } from '../../../../components/i18n';
import { type FindingSimple } from '../../../../utils/api-types';
import ContractOutputElementType from '../ContractOutputElementType';

interface Props { finding: FindingSimple }

const FindingCard = ({ finding }: Props) => {
  const { t, fldt } = useFormatter();

  return (
    <Card data-testid="finding-card" to={`/admin/findings/${finding.finding_id}`} linkComponent={Link}>
      <CardHeader icon={<CardThumbnail icon={<FindingIcon findingType={finding.finding_type} />} />}>
        <CardOverview>{t(ContractOutputElementType[finding.finding_type] ?? finding.finding_type)}</CardOverview>
        <CardTitle>{finding.finding_value}</CardTitle>
      </CardHeader>
      <CardInfoGroup>
        {/* A finding is on one location: its asset, or none (a user, for phishing). */}
        <CardInfo label={`${t('Asset')}:`} value={finding.finding_asset?.asset_name ?? '-'} />
        <CardInfo label={`${t('Last seen')}:`} value={fldt(finding.finding_last_seen)} />
      </CardInfoGroup>
    </Card>
  );
};

export default FindingCard;
