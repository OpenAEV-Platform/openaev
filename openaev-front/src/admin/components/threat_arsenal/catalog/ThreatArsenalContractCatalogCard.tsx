import { type FunctionComponent } from 'react';

import MarketplaceCard from '../../../../components/common/marketplace/card/MarketplaceCard';
import MarketplaceCardMeta from '../../../../components/common/marketplace/card/MarketplaceCardMeta';
import { useFormatter } from '../../../../components/i18n';
import { type AvailableIntegrationActionOutput } from '../../../../utils/api-types';
import { IntegrationActionIcon } from './AvailableActionIcon';
import { integrationUrl } from './availableActions';

interface Props {
  action: AvailableIntegrationActionOutput;
  name: string;
}

// The action comes with the integration: the card leads to the integration page, where the user deploys it.
const ThreatArsenalContractCatalogCard: FunctionComponent<Props> = ({ action, name }) => {
  const { t } = useFormatter();
  const techniques = action.action_attack_patterns;

  return (
    <MarketplaceCard
      testId="threat-arsenal-contract-catalog-card"
      icon={<IntegrationActionIcon action={action} />}
      title={name}
      overline={action.action_domain ? t(action.action_domain) : undefined}
      subtitle={`${t('by')} ${action.action_integration_title}`}
      description={t('Deploy this integration to use this action.')}
      tags={techniques}
      footerStart={<MarketplaceCardMeta platforms={action.action_platforms} />}
      linkTo={integrationUrl(action)}
    />
  );
};

export default ThreatArsenalContractCatalogCard;
