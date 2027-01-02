import { getCurrentTenantId } from './url-helper';
import { getUrl } from './utils';

/** The XTM Hub page of a service, which tells the Hub the platform and tenant the reader comes from. */
const buildHubServiceUrl = (serviceIdentifier: string, hubUrl: string, platformId: string | undefined): string => getUrl(
  `/redirect/${serviceIdentifier}?platform_id=${platformId}&tenant_id=${getCurrentTenantId()}`,
  hubUrl,
);

export default buildHubServiceUrl;
