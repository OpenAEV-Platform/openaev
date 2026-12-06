import { type SyntheticEvent, useMemo, useState } from 'react';

import { useFormatter } from '../../../../components/i18n';
import { type CatalogConnectorOutput } from '../../../../utils/api-types';
import { isFeatureEnabled } from '../../../../utils/utils';
import DeployButton from '../common/DeployButton';
import CreateConnectorInstanceDrawer from '../connector_instance/CreateConnectorInstanceDrawer';
import { type ConnectorItem, fromCatalogConnector } from './catalog-facets';
import ConnectorMarketplace from './ConnectorMarketplace';
import { isLabConnector, LAB_CONNECTORS } from './lab-connectors';

interface Props {
  catalogConnectors: CatalogConnectorOutput[];
  isXtmComposerUp: boolean;
}

/**
 * The "Available" tab of the integrations page: the full connector catalog as
 * a faceted marketplace, with the deploy flow on every card.
 */
const Catalog = ({ catalogConnectors, isXtmComposerUp }: Props) => {
  const { t } = useFormatter();
  const isCredentialAssetEnabled = isFeatureEnabled('CREDENTIAL_ASSET');

  const visibleCatalogConnectors = useMemo(
    () => (isCredentialAssetEnabled
      ? catalogConnectors
      : catalogConnectors.filter(connector => connector.catalog_connector_type !== 'SECRETS_PROVIDER')),
    [catalogConnectors, isCredentialAssetEnabled],
  );

  const items = useMemo(
    () => [
      ...visibleCatalogConnectors.map(fromCatalogConnector),
      // Mockup connectors: no detail page behind them.
      ...LAB_CONNECTORS.map(connector => ({
        ...fromCatalogConnector(connector),
        detailUrl: undefined,
      })),
    ],
    [visibleCatalogConnectors],
  );
  const connectorsById = useMemo(
    () => new Map(visibleCatalogConnectors.map(connector => [connector.catalog_connector_id, connector])),
    [visibleCatalogConnectors],
  );

  const [selectedConnector, setSelectedConnector] = useState<CatalogConnectorOutput>();
  const [openCreateConnectorInstanceDrawer, setOpenCreateConnectorInstanceDrawer] = useState(false);

  const onDeployBtnClick = (e: SyntheticEvent, item: ConnectorItem) => {
    e.preventDefault();
    e.stopPropagation();
    // A mockup connector has nothing to deploy yet.
    if (isLabConnector(item.id)) return;
    setSelectedConnector(connectorsById.get(item.id));
    setOpenCreateConnectorInstanceDrawer(true);
  };

  return (
    <>
      <ConnectorMarketplace
        items={items}
        renderAction={item => (
          <DeployButton
            onDeployBtnClick={e => onDeployBtnClick(e, item)}
            deploymentCount={item.deployedCount}
            size="sm"
          />
        )}
      />
      <CreateConnectorInstanceDrawer
        open={openCreateConnectorInstanceDrawer}
        catalogConnectorId={selectedConnector ? selectedConnector.catalog_connector_id : ''}
        catalogConnectorSlug={selectedConnector ? selectedConnector.catalog_connector_slug : ''}
        connectorTitle={selectedConnector?.catalog_connector_title}
        onClose={() => setOpenCreateConnectorInstanceDrawer(false)}
        connectorType={selectedConnector?.catalog_connector_type}
        disabled={!isXtmComposerUp && selectedConnector?.catalog_connector_manager_supported}
        disabledMessage={t('Deployment of this {catalogType} requires the installation of our Integration Manager.', { catalogType: selectedConnector ? selectedConnector.catalog_connector_type.toLowerCase() : '' })}
      />
    </>
  );
};

export default Catalog;
