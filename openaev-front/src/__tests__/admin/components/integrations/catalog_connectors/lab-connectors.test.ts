import { describe, expect, it } from 'vitest';

import { fromCatalogConnector } from '../../../../../admin/components/integrations/catalog_connectors/catalog-facets';
import {
  isLabConnector,
  LAB_CONNECTORS,
  LAB_MARKETPLACE_USE_CASE,
  LAB_VM_MANAGER_USE_CASE,
} from '../../../../../admin/components/integrations/catalog_connectors/lab-connectors';

describe('LAB_CONNECTORS', () => {
  it('lists the six marketplace collectors and the five VM managers, as collectors', () => {
    // Act
    const titlesOf = (useCase: string) => LAB_CONNECTORS
      .filter(connector => connector.catalog_connector_use_cases?.includes(useCase))
      .map(connector => connector.catalog_connector_title);

    // Assert
    expect(titlesOf(LAB_MARKETPLACE_USE_CASE)).toEqual([
      'Vulhub Lab Collector',
      'GOAD Lab Collector',
      'Ludus Lab Collector',
      'Metasploitable Lab Collector',
      'OWASP Lab Collector',
      'VulnHub Lab Collector',
    ]);
    expect(titlesOf(LAB_VM_MANAGER_USE_CASE)).toEqual([
      'Lima VM Manager',
      'Filigran VM Manager',
      'Azure VM Manager',
      'GCP VM Manager',
      'AWS VM Manager',
    ]);
    expect(LAB_CONNECTORS.every(connector => connector.catalog_connector_type === 'COLLECTOR')).toBe(true);
  });

  it('gives each collector its own id, recognised as a mockup one', () => {
    // Act
    const ids = LAB_CONNECTORS.map(connector => connector.catalog_connector_id);

    // Assert
    expect(new Set(ids).size).toBe(LAB_CONNECTORS.length);
    expect(ids.every(isLabConnector)).toBe(true);
    expect(isLabConnector('a-real-connector-id')).toBe(false);
  });

  it('converts to an item of the marketplace, deployed', () => {
    // Act
    const item = fromCatalogConnector(LAB_CONNECTORS[0]);

    // Assert
    expect(item).toMatchObject({
      title: 'Vulhub Lab Collector',
      type: 'COLLECTOR',
      deployedCount: 1,
      useCases: [LAB_MARKETPLACE_USE_CASE],
    });
  });
});
