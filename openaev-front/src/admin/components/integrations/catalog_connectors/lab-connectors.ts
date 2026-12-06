import { type CatalogConnectorOutput } from '../../../../utils/api-types';

// Hackathon mockup (disposable lab): these collectors exist nowhere but here. They are not in the catalog of
// the backend, so they are listed from this file in both tabs, as deployed and running, with no detail page.

export const LAB_CONNECTOR_ID_PREFIX = 'lab-connector-';

// Use cases of the two families, which the facet sidebar lists like any other.
export const LAB_MARKETPLACE_USE_CASE = 'VM marketplace';
export const LAB_VM_MANAGER_USE_CASE = 'VM management';

const VERSION = '1.0.0';

const labConnector = (
  slug: string,
  title: string,
  description: string,
  useCase: string,
): CatalogConnectorOutput => ({
  catalog_connector_id: `${LAB_CONNECTOR_ID_PREFIX}${slug}`,
  catalog_connector_slug: slug,
  catalog_connector_title: title,
  catalog_connector_description: description,
  catalog_connector_short_description: description,
  catalog_connector_type: 'COLLECTOR',
  catalog_connector_use_cases: [useCase],
  catalog_connector_verified: true,
  catalog_connector_container_version: VERSION,
  catalog_connector_manager_supported: false,
  // Always deployed and running: the Active tab lists them next to the real connectors.
  instance_deployed_count: 1,
});

// Fill the VM marketplace of Assets > VMs with ready-made vulnerable images.
const MARKETPLACE_COLLECTORS: CatalogConnectorOutput[] = [
  labConnector(
    'vulhub-lab-collector',
    'Vulhub Lab Collector',
    'Fills the VM marketplace with the Vulhub environments: one ready-to-run vulnerable image per known CVE.',
    LAB_MARKETPLACE_USE_CASE,
  ),
  labConnector(
    'goad-lab-collector',
    'GOAD Lab Collector',
    'Fills the VM marketplace with the Game Of Active Directory labs: multi-VM Windows domains to attack.',
    LAB_MARKETPLACE_USE_CASE,
  ),
  labConnector(
    'ludus-lab-collector',
    'Ludus Lab Collector',
    'Fills the VM marketplace with the Ludus cyber range templates, deployed as ready-made lab VMs.',
    LAB_MARKETPLACE_USE_CASE,
  ),
  labConnector(
    'metasploitable-lab-collector',
    'Metasploitable Lab Collector',
    'Fills the VM marketplace with the Metasploitable images, intentionally vulnerable Linux and Windows hosts.',
    LAB_MARKETPLACE_USE_CASE,
  ),
  labConnector(
    'owasp-lab-collector',
    'OWASP Lab Collector',
    'Fills the VM marketplace with the OWASP training applications, such as Juice Shop, WebGoat and DVWA.',
    LAB_MARKETPLACE_USE_CASE,
  ),
  labConnector(
    'vulnhub-lab-collector',
    'VulnHub Lab Collector',
    'Fills the VM marketplace with the community vulnerable machines published on VulnHub.',
    LAB_MARKETPLACE_USE_CASE,
  ),
];

// Create and remove the lab VMs on their provider, and register the agent of each one on the platform.
const VM_MANAGER_COLLECTORS: CatalogConnectorOutput[] = [
  labConnector(
    'lima-vm-manager',
    'Lima VM Manager',
    'Manages the lab VMs that run locally on Lima: creates and removes them, and registers their agent.',
    LAB_VM_MANAGER_USE_CASE,
  ),
  labConnector(
    'filigran-vm-manager',
    'Filigran VM Manager',
    'Manages the lab VMs hosted by Filigran: creates and removes them, and registers their agent.',
    LAB_VM_MANAGER_USE_CASE,
  ),
  labConnector(
    'azure-vm-manager',
    'Azure VM Manager',
    'Manages the lab VMs that run on Microsoft Azure: creates and removes them, and registers their agent.',
    LAB_VM_MANAGER_USE_CASE,
  ),
  labConnector(
    'gcp-vm-manager',
    'GCP VM Manager',
    'Manages the lab VMs that run on Google Cloud Platform: creates and removes them, and registers their agent.',
    LAB_VM_MANAGER_USE_CASE,
  ),
  labConnector(
    'aws-vm-manager',
    'AWS VM Manager',
    'Manages the lab VMs that run on Amazon Web Services: creates and removes them, and registers their agent.',
    LAB_VM_MANAGER_USE_CASE,
  ),
];

export const LAB_CONNECTORS: CatalogConnectorOutput[] = [...MARKETPLACE_COLLECTORS, ...VM_MANAGER_COLLECTORS];

export const isLabConnector = (connectorId: string): boolean => connectorId.startsWith(LAB_CONNECTOR_ID_PREFIX);
