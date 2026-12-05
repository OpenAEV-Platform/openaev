import { type CatalogFacetCounts } from '../../../../actions/catalog/catalog-helper';
import { type Page } from '../../../../components/common/queryable/Page';
import { type Filter, type SearchPaginationInput } from '../../../../utils/api-types';

// Hackathon mockup (disposable lab): a hard-coded catalog of well-known vulnerable VMs, searched and
// filtered in the browser. A collector would sync these sources into the catalog; nothing is provisioned.

export type LabVmCategory = 'Active Directory' | 'Web application' | 'CVE lab' | 'Network services';

export const LAB_VM_PROVIDERS = ['Filigran', 'Lima', 'Azure', 'GCP', 'AWS'] as const;
export type LabVmProvider = typeof LAB_VM_PROVIDERS[number];
export const DEFAULT_LAB_VM_PROVIDER: LabVmProvider = 'Filigran';

export interface LabVm {
  id: string;
  name: string;
  category: LabVmCategory;
  author: string;
  description: string;
  platforms: string[];
  // VMs the lab needs: what the tenant's quota counts.
  vms: number;
  source: string;
  sourceUrl: string;
  cves: string[];
  tags?: string[];
  // Installed in every tenant (starter pack).
  preinstalled?: boolean;
  // Only on an installed VM: where it runs, picked when it was installed.
  provider?: LabVmProvider;
  // Only on an installed VM that is not running (yet): the VM is being created, or its install failed.
  installStatus?: 'installing' | 'failed';
  installError?: string;
}

export const LAB_VM_QUOTA = 10;
export const LAB_VM_NAME = 'lab_vm_name';
export const LAB_VM_CATEGORY = 'lab_vm_category';
export const LAB_VM_PLATFORMS = 'lab_vm_platforms';
export const LAB_VM_PROVIDER = 'lab_vm_provider';
export const LAB_VM_CATEGORIES: LabVmCategory[] = ['Active Directory', 'Web application', 'CVE lab', 'Network services'];

const VULHUB = 'https://github.com/vulhub/vulhub/tree/master';
const GOAD = 'https://github.com/Orange-Cyberdefense/GOAD';
const METASPLOITABLE3 = 'https://github.com/rapid7/metasploitable3';

export const LAB_VMS: LabVm[] = [
  {
    id: 'openaev-vulnerable-lab-v3',
    name: 'OpenAEV Vulnerable Lab v3',
    category: 'Active Directory',
    author: 'Filigran',
    description: 'GOAD-based Active Directory lab with an EDR on every host: five Windows servers and a domain-joined Linux server.',
    platforms: ['Windows', 'Linux'],
    vms: 6,
    source: 'Filigran',
    sourceUrl: GOAD,
    cves: ['CVE-2020-1472', 'CVE-2021-42278', 'CVE-2021-42287'],
    preinstalled: true,
  },
  {
    id: 'goad-light',
    name: 'GOAD-Light',
    category: 'Active Directory',
    author: 'Orange Cyberdefense',
    description: 'Smaller Game of Active Directory: two domains on three Windows VMs, with Kerberoasting, ACL abuse and delegation paths.',
    platforms: ['Windows'],
    vms: 3,
    source: 'GOAD',
    sourceUrl: GOAD,
    cves: ['CVE-2021-42278', 'CVE-2021-42287', 'CVE-2021-34527'],
  },
  {
    id: 'goad',
    name: 'GOAD (Game of Active Directory)',
    category: 'Active Directory',
    author: 'Orange Cyberdefense',
    description: 'Three domains across two forests on five Windows VMs, with AD CS, MSSQL trusts and the classic Active Directory attack paths.',
    platforms: ['Windows'],
    vms: 5,
    source: 'GOAD',
    sourceUrl: GOAD,
    cves: ['CVE-2020-1472', 'CVE-2021-42278', 'CVE-2021-42287', 'CVE-2021-34527'],
  },
  {
    id: 'owasp-juice-shop',
    name: 'OWASP Juice Shop',
    category: 'Web application',
    author: 'OWASP',
    description: 'Intentionally insecure web shop covering the whole OWASP Top 10, with more than 100 hacking challenges.',
    platforms: ['Linux'],
    vms: 1,
    source: 'GitHub',
    sourceUrl: 'https://github.com/juice-shop/juice-shop',
    cves: [],
    tags: ['OWASP Top 10'],
  },
  {
    id: 'dvwa',
    name: 'DVWA (Damn Vulnerable Web Application)',
    category: 'Web application',
    author: 'Digininja',
    description: 'PHP and MySQL application with SQL injection, XSS, command injection, file upload and CSRF, at four security levels.',
    platforms: ['Linux'],
    vms: 1,
    source: 'GitHub',
    sourceUrl: 'https://github.com/digininja/DVWA',
    cves: [],
    tags: ['OWASP Top 10'],
  },
  {
    id: 'owasp-webgoat',
    name: 'OWASP WebGoat',
    category: 'Web application',
    author: 'OWASP',
    description: 'Deliberately insecure Java application with guided lessons on injection, broken authentication and other web flaws.',
    platforms: ['Linux'],
    vms: 1,
    source: 'GitHub',
    sourceUrl: 'https://github.com/WebGoat/WebGoat',
    cves: [],
    tags: ['OWASP Top 10'],
  },
  {
    id: 'bwapp-bee-box',
    name: 'bWAPP bee-box',
    category: 'Web application',
    author: 'itsecgames',
    description: 'Linux VM running bWAPP and its 100+ web bugs, with a vulnerable OpenSSL and Bash on top.',
    platforms: ['Linux'],
    vms: 1,
    source: 'VulnHub',
    sourceUrl: 'https://www.vulnhub.com/entry/bwapp-bee-box-v16,53/',
    cves: ['CVE-2014-0160', 'CVE-2014-6271'],
  },
  {
    id: 'vulhub-wordpress-wp2shell',
    name: 'WordPress wp2shell pre-auth admin creation',
    category: 'CVE lab',
    author: 'Vulhub',
    description: 'WordPress 6.9.4 chaining a REST batch route confusion (CVE-2026-63030) with a WP_Query SQL injection (CVE-2026-60137) to create an administrator without authentication.',
    platforms: ['Linux'],
    vms: 1,
    source: 'Vulhub',
    sourceUrl: `${VULHUB}/wordpress/CVE-2026-63030`,
    cves: ['CVE-2026-63030', 'CVE-2026-60137'],
  },
  {
    id: 'vulhub-log4shell',
    name: 'Apache Log4j2 RCE (Log4Shell)',
    category: 'CVE lab',
    author: 'Vulhub',
    description: 'Apache Solr with a vulnerable Log4j2: a JNDI lookup in a logged value leads to remote code execution.',
    platforms: ['Linux'],
    vms: 1,
    source: 'Vulhub',
    sourceUrl: `${VULHUB}/log4j/CVE-2021-44228`,
    cves: ['CVE-2021-44228'],
  },
  {
    id: 'vulhub-spring4shell',
    name: 'Spring Framework RCE (Spring4Shell)',
    category: 'CVE lab',
    author: 'Vulhub',
    description: 'Spring MVC application on JDK 9+ where data binding rewrites the Tomcat access log to drop a web shell.',
    platforms: ['Linux'],
    vms: 1,
    source: 'Vulhub',
    sourceUrl: `${VULHUB}/spring/CVE-2022-22965`,
    cves: ['CVE-2022-22965'],
  },
  {
    id: 'vulhub-struts2-s2-045',
    name: 'Apache Struts2 S2-045',
    category: 'CVE lab',
    author: 'Vulhub',
    description: 'OGNL injection in the Jakarta multipart parser through the Content-Type header.',
    platforms: ['Linux'],
    vms: 1,
    source: 'Vulhub',
    sourceUrl: `${VULHUB}/struts2/s2-045`,
    cves: ['CVE-2017-5638'],
  },
  {
    id: 'vulhub-confluence-ognl',
    name: 'Atlassian Confluence OGNL injection',
    category: 'CVE lab',
    author: 'Vulhub',
    description: 'Unauthenticated OGNL injection in Confluence Server and Data Center, leading to remote code execution.',
    platforms: ['Linux'],
    vms: 1,
    source: 'Vulhub',
    sourceUrl: `${VULHUB}/confluence/CVE-2022-26134`,
    cves: ['CVE-2022-26134'],
  },
  {
    id: 'vulhub-httpd-path-traversal',
    name: 'Apache HTTP Server 2.4.49 path traversal',
    category: 'CVE lab',
    author: 'Vulhub',
    description: 'Path traversal in Apache HTTP Server 2.4.49, turning into remote code execution when CGI is enabled.',
    platforms: ['Linux'],
    vms: 1,
    source: 'Vulhub',
    sourceUrl: `${VULHUB}/httpd/CVE-2021-41773`,
    cves: ['CVE-2021-41773'],
  },
  {
    id: 'vulhub-shellshock',
    name: 'Bash Shellshock',
    category: 'CVE lab',
    author: 'Vulhub',
    description: 'CGI script served by Apache through a Bash that runs commands trailing a function in an environment variable.',
    platforms: ['Linux'],
    vms: 1,
    source: 'Vulhub',
    sourceUrl: `${VULHUB}/bash/CVE-2014-6271`,
    cves: ['CVE-2014-6271'],
  },
  {
    id: 'vulhub-heartbleed',
    name: 'OpenSSL Heartbleed',
    category: 'CVE lab',
    author: 'Vulhub',
    description: 'TLS heartbeat over-read in OpenSSL that leaks server memory, including keys and credentials.',
    platforms: ['Linux'],
    vms: 1,
    source: 'Vulhub',
    sourceUrl: `${VULHUB}/openssl/CVE-2014-0160`,
    cves: ['CVE-2014-0160'],
  },
  {
    id: 'metasploitable-2',
    name: 'Metasploitable 2',
    category: 'Network services',
    author: 'Rapid7',
    description: 'Ubuntu 8.04 VM with backdoored and outdated services: vsftpd, Samba, UnrealIRCd, distcc and more.',
    platforms: ['Linux'],
    vms: 1,
    source: 'Rapid7',
    sourceUrl: 'https://sourceforge.net/projects/metasploitable/',
    cves: ['CVE-2011-2523', 'CVE-2007-2447', 'CVE-2010-2075', 'CVE-2004-2687'],
  },
  {
    id: 'metasploitable-3-windows',
    name: 'Metasploitable 3 (Windows Server 2008 R2)',
    category: 'Network services',
    author: 'Rapid7',
    description: 'Windows Server 2008 R2 built with Packer, with SMBv1, ManageEngine Desktop Central and Elasticsearch to exploit.',
    platforms: ['Windows'],
    vms: 1,
    source: 'GitHub',
    sourceUrl: METASPLOITABLE3,
    cves: ['CVE-2017-0144', 'CVE-2015-8249', 'CVE-2014-3120'],
  },
  {
    id: 'metasploitable-3-ubuntu',
    name: 'Metasploitable 3 (Ubuntu 14.04)',
    category: 'Network services',
    author: 'Rapid7',
    description: 'Ubuntu 14.04 built with Packer, with ProFTPD mod_copy and Drupal among its vulnerable services.',
    platforms: ['Linux'],
    vms: 1,
    source: 'GitHub',
    sourceUrl: METASPLOITABLE3,
    cves: ['CVE-2015-3306', 'CVE-2014-3704'],
  },
  {
    id: 'kioptrix-level-1',
    name: 'Kioptrix: Level 1',
    category: 'Network services',
    author: 'VulnHub',
    description: 'Red Hat 7.2 VM with an outdated Apache mod_ssl and Samba, both exploitable to root.',
    platforms: ['Linux'],
    vms: 1,
    source: 'VulnHub',
    sourceUrl: 'https://www.vulnhub.com/entry/kioptrix-level-1-1,22/',
    cves: ['CVE-2002-0082', 'CVE-2003-0201'],
  },
];

const valuesOf = (input: SearchPaginationInput, key: string) => (input.filterGroup?.filters ?? [])
  .find((filter: Filter) => filter.key === key)?.values ?? [];

const matchesText = (vm: LabVm, text: string) => {
  const needle = text.trim().toLowerCase();
  return !needle || [vm.name, vm.description, vm.author, vm.source, ...vm.cves, ...(vm.tags ?? [])]
    .some(value => value.toLowerCase().includes(needle));
};

const matches = (vm: LabVm, input: SearchPaginationInput, skip?: string) => {
  const categories = skip === LAB_VM_CATEGORY ? [] : valuesOf(input, LAB_VM_CATEGORY);
  const platforms = skip === LAB_VM_PLATFORMS ? [] : valuesOf(input, LAB_VM_PLATFORMS);
  const providers = skip === LAB_VM_PROVIDER ? [] : valuesOf(input, LAB_VM_PROVIDER);
  return matchesText(vm, input.textSearch ?? '')
    && (categories.length === 0 || categories.includes(vm.category))
    && (platforms.length === 0 || vm.platforms.some(platform => platforms.includes(platform)))
    && (providers.length === 0 || (vm.provider !== undefined && providers.includes(vm.provider)));
};

// The page the queryable toolbar expects, with every match at once.
export const searchLabVms = (vms: LabVm[], input: SearchPaginationInput): Promise<{ data: Page<LabVm> }> => {
  const content = vms.filter(vm => matches(vm, input))
    .sort((a, b) => LAB_VM_CATEGORIES.indexOf(a.category) - LAB_VM_CATEGORIES.indexOf(b.category) || a.name.localeCompare(b.name));
  const sort = {
    empty: true,
    sorted: false,
    unsorted: true,
  };
  return Promise.resolve({
    data: {
      content,
      empty: content.length === 0,
      first: true,
      last: true,
      number: 0,
      numberOfElements: content.length,
      size: Math.max(content.length, 1),
      sort,
      totalElements: content.length,
      totalPages: 1,
      pageable: {
        offset: 0,
        pageNumber: 0,
        pageSize: Math.max(content.length, 1),
        paged: true,
        sort,
        unpaged: false,
      },
    },
  });
};

// Each facet counts under the other filters and the text search, as the server-side facets do.
export const labVmFacetCounts = (vms: LabVm[], input: SearchPaginationInput): Promise<CatalogFacetCounts> => {
  const count = (key: string, valuesOfVm: (vm: LabVm) => string[]) => vms
    .filter(vm => matches(vm, input, key))
    .reduce<Record<string, number>>((counts, vm) => {
      valuesOfVm(vm).forEach((value) => {
        counts[value] = (counts[value] ?? 0) + 1;
      });
      return counts;
    }, {});
  return Promise.resolve({
    [LAB_VM_CATEGORY]: count(LAB_VM_CATEGORY, vm => [vm.category]),
    [LAB_VM_PLATFORMS]: count(LAB_VM_PLATFORMS, vm => vm.platforms),
    [LAB_VM_PROVIDER]: count(LAB_VM_PROVIDER, vm => (vm.provider ? [vm.provider] : [])),
  });
};
