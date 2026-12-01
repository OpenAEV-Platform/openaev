-- Hackathon team 1 — ASM seed data (dev database).
-- One asm_source "OASM", 10 agentless endpoints (no agent, tag source:oasm) and 10 asm_findings,
-- one per endpoint, mostly CVEs. Fixed ids: the script can be replayed (ON CONFLICT DO NOTHING),
-- and the cleanup at the bottom removes everything it created.
-- Run: docker exec -i openaev-dev-pgsql psql -U openaev -d postgres < hackathon/asm_seed.sql

BEGIN;

-- Default tenant
\set tenant '\'2cffad3a-0001-4078-b0e2-ef74274022c3\''

-- 1. ASM source
INSERT INTO asm_sources (asm_source_id, asm_source_name, asm_source_external_base_url, tenant_id)
VALUES ('a5a50000-0000-4000-8000-000000000001', 'OASM', 'https://oasm.example.com', :tenant)
ON CONFLICT (asm_source_id) DO NOTHING;

-- 2. "source:oasm" tag, as the collector flow will set it
INSERT INTO tags (tag_id, tag_name, tag_color, tenant_id)
VALUES ('a5a50000-0000-4000-8000-0000000000f1', 'source:oasm', '#00f0bc', :tenant)
ON CONFLICT (tag_name, tenant_id) DO NOTHING;

-- 3. Agentless endpoints (internet-facing, documentation IP ranges)
INSERT INTO assets (asset_id, asset_type, asset_name, asset_description, asset_hostname, asset_ips,
                    endpoint_platform, endpoint_arch, asset_category, asset_criticality,
                    asset_internet_facing, asset_external_reference, asset_last_seen, tenant_id)
VALUES
  ('a5a50000-0000-4000-8000-0000000000a1', 'Endpoint', 'vpn.acme-demo.com',     'FortiGate SSL-VPN gateway discovered by OASM',  'vpn.acme-demo.com',     '{203.0.113.10}', 'Generic', 'x86_64', 'HOST', 'VERY_HIGH', true, 'oasm:asset:vpn.acme-demo.com',     now() - interval '2 hours', :tenant),
  ('a5a50000-0000-4000-8000-0000000000a2', 'Endpoint', 'mail.acme-demo.com',    'Microsoft Exchange OWA discovered by OASM',     'mail.acme-demo.com',    '{203.0.113.20}', 'Windows', 'x86_64', 'HOST', 'VERY_HIGH', true, 'oasm:asset:mail.acme-demo.com',    now() - interval '5 hours', :tenant),
  ('a5a50000-0000-4000-8000-0000000000a3', 'Endpoint', 'www.acme-demo.com',     'Apache HTTP Server 2.4.49 discovered by OASM',  'www.acme-demo.com',     '{203.0.113.30}', 'Linux',   'x86_64', 'HOST', 'HIGH',      true, 'oasm:asset:www.acme-demo.com',     now() - interval '1 day',   :tenant),
  ('a5a50000-0000-4000-8000-0000000000a4', 'Endpoint', 'wiki.acme-demo.com',    'Atlassian Confluence discovered by OASM',       'wiki.acme-demo.com',    '{203.0.113.40}', 'Linux',   'x86_64', 'HOST', 'HIGH',      true, 'oasm:asset:wiki.acme-demo.com',    now() - interval '3 hours', :tenant),
  ('a5a50000-0000-4000-8000-0000000000a5', 'Endpoint', 'gateway.acme-demo.com', 'Citrix NetScaler ADC discovered by OASM',       'gateway.acme-demo.com', '{203.0.113.50}', 'Generic', 'x86_64', 'HOST', 'VERY_HIGH', true, 'oasm:asset:gateway.acme-demo.com', now() - interval '6 hours', :tenant),
  ('a5a50000-0000-4000-8000-0000000000a6', 'Endpoint', 'files.acme-demo.com',   'MOVEit Transfer discovered by OASM',            'files.acme-demo.com',   '{198.51.100.11}','Windows', 'x86_64', 'HOST', 'HIGH',      true, 'oasm:asset:files.acme-demo.com',   now() - interval '2 days',  :tenant),
  ('a5a50000-0000-4000-8000-0000000000a7', 'Endpoint', 'bastion.acme-demo.com', 'OpenSSH 9.2p1 bastion discovered by OASM',      'bastion.acme-demo.com', '{198.51.100.12}','Linux',   'x86_64', 'HOST', 'HIGH',      true, 'oasm:asset:bastion.acme-demo.com', now() - interval '4 hours', :tenant),
  ('a5a50000-0000-4000-8000-0000000000a8', 'Endpoint', 'api.acme-demo.com',     'Java API (Log4j 2.14) discovered by OASM',      'api.acme-demo.com',     '{198.51.100.13}','Linux',   'x86_64', 'HOST', 'VERY_HIGH', true, 'oasm:asset:api.acme-demo.com',     now() - interval '30 minutes', :tenant),
  ('a5a50000-0000-4000-8000-0000000000a9', 'Endpoint', 'ftp.acme-demo.com',     'FTP server discovered by OASM',                 'ftp.acme-demo.com',     '{198.51.100.14}','Linux',   'x86_64', 'HOST', 'MEDIUM',    true, 'oasm:asset:ftp.acme-demo.com',     now() - interval '1 day',   :tenant),
  ('a5a50000-0000-4000-8000-0000000000aa', 'Endpoint', 'shop.acme-demo.com',    'E-commerce front discovered by OASM',           'shop.acme-demo.com',    '{198.51.100.15}','Linux',   'x86_64', 'HOST', 'MEDIUM',    true, 'oasm:asset:shop.acme-demo.com',    now() - interval '12 hours', :tenant)
ON CONFLICT (asset_id) DO NOTHING;

INSERT INTO assets_tags (asset_id, tag_id)
SELECT a.asset_id, t.tag_id
FROM assets a
JOIN tags t ON t.tag_name = 'source:oasm' AND t.tenant_id = a.tenant_id
WHERE a.asset_external_reference LIKE 'oasm:asset:%'
ON CONFLICT DO NOTHING;

-- 4. ASM findings: 8 CVE, 1 exposed service, 1 TLS certificate
INSERT INTO asm_findings (asm_finding_id, asm_finding_source_id, asm_finding_title, asm_finding_description,
                          asm_finding_last_seen, asm_finding_severity, asm_finding_external_id, asm_finding_type,
                          asm_finding_external_uri, asm_finding_asset, tenant_id)
VALUES
  ('a5a50000-0000-4000-8000-000000000b01', 'a5a50000-0000-4000-8000-000000000001',
   'CVE-2024-21762 - Fortinet FortiOS out-of-bounds write in sslvpnd',
   'An out-of-bounds write in FortiOS SSL-VPN lets an unauthenticated remote attacker execute arbitrary code or commands through crafted HTTP requests. Known exploited (CISA KEV).',
   now() - interval '2 hours', 'CRITICAL', 'CVE-2024-21762', 'CVE',
   'https://oasm.example.com/vulnerabilities/CVE-2024-21762', 'a5a50000-0000-4000-8000-0000000000a1', :tenant),
  ('a5a50000-0000-4000-8000-000000000b02', 'a5a50000-0000-4000-8000-000000000001',
   'CVE-2021-34473 - Microsoft Exchange Server remote code execution (ProxyShell)',
   'A pre-authentication path confusion in Exchange Autodiscover allows ACL bypass and, chained with CVE-2021-34523 and CVE-2021-31207, remote code execution.',
   now() - interval '5 hours', 'CRITICAL', 'CVE-2021-34473', 'CVE',
   'https://oasm.example.com/vulnerabilities/CVE-2021-34473', 'a5a50000-0000-4000-8000-0000000000a2', :tenant),
  ('a5a50000-0000-4000-8000-000000000b03', 'a5a50000-0000-4000-8000-000000000001',
   'CVE-2021-41773 - Apache HTTP Server 2.4.49 path traversal',
   'A path normalization flaw in Apache HTTP Server 2.4.49 lets an attacker map URLs to files outside the document root, and execute code when mod_cgi is enabled.',
   now() - interval '1 day', 'HIGH', 'CVE-2021-41773', 'CVE',
   'https://oasm.example.com/vulnerabilities/CVE-2021-41773', 'a5a50000-0000-4000-8000-0000000000a3', :tenant),
  ('a5a50000-0000-4000-8000-000000000b04', 'a5a50000-0000-4000-8000-000000000001',
   'CVE-2023-22515 - Atlassian Confluence broken access control',
   'An externally reachable Confluence Data Center and Server instance lets an unauthenticated attacker create administrator accounts.',
   now() - interval '3 hours', 'CRITICAL', 'CVE-2023-22515', 'CVE',
   'https://oasm.example.com/vulnerabilities/CVE-2023-22515', 'a5a50000-0000-4000-8000-0000000000a4', :tenant),
  ('a5a50000-0000-4000-8000-000000000b05', 'a5a50000-0000-4000-8000-000000000001',
   'CVE-2023-4966 - Citrix NetScaler ADC sensitive information disclosure (Citrix Bleed)',
   'A buffer over-read in NetScaler ADC and Gateway configured as a gateway or AAA virtual server leaks session tokens, enabling session hijacking.',
   now() - interval '6 hours', 'CRITICAL', 'CVE-2023-4966', 'CVE',
   'https://oasm.example.com/vulnerabilities/CVE-2023-4966', 'a5a50000-0000-4000-8000-0000000000a5', :tenant),
  ('a5a50000-0000-4000-8000-000000000b06', 'a5a50000-0000-4000-8000-000000000001',
   'CVE-2023-34362 - Progress MOVEit Transfer SQL injection',
   'A SQL injection in the MOVEit Transfer web application lets an unauthenticated attacker access the database and execute code. Exploited by Cl0p.',
   now() - interval '2 days', 'CRITICAL', 'CVE-2023-34362', 'CVE',
   'https://oasm.example.com/vulnerabilities/CVE-2023-34362', 'a5a50000-0000-4000-8000-0000000000a6', :tenant),
  ('a5a50000-0000-4000-8000-000000000b07', 'a5a50000-0000-4000-8000-000000000001',
   'CVE-2024-6387 - OpenSSH signal handler race condition (regreSSHion)',
   'A race condition in the sshd SIGALRM handler of OpenSSH 8.5p1 to 9.7p1 on glibc Linux allows unauthenticated remote code execution as root.',
   now() - interval '4 hours', 'HIGH', 'CVE-2024-6387', 'CVE',
   'https://oasm.example.com/vulnerabilities/CVE-2024-6387', 'a5a50000-0000-4000-8000-0000000000a7', :tenant),
  ('a5a50000-0000-4000-8000-000000000b08', 'a5a50000-0000-4000-8000-000000000001',
   'CVE-2021-44228 - Apache Log4j2 JNDI remote code execution (Log4Shell)',
   'JNDI lookups in Log4j2 message parameters let an attacker who controls logged data load and execute code from an LDAP server.',
   now() - interval '30 minutes', 'CRITICAL', 'CVE-2021-44228', 'CVE',
   'https://oasm.example.com/vulnerabilities/CVE-2021-44228', 'a5a50000-0000-4000-8000-0000000000a8', :tenant),
  ('a5a50000-0000-4000-8000-000000000b09', 'a5a50000-0000-4000-8000-000000000001',
   'Anonymous FTP login allowed on port 21',
   'The FTP service accepts anonymous logins and lists writable directories reachable from the internet.',
   now() - interval '1 day', 'MEDIUM', 'oasm-issue-ftp-anonymous-0009', 'EXPOSED_SERVICE',
   'https://oasm.example.com/issues/oasm-issue-ftp-anonymous-0009', 'a5a50000-0000-4000-8000-0000000000a9', :tenant),
  ('a5a50000-0000-4000-8000-000000000b10', 'a5a50000-0000-4000-8000-000000000001',
   'Expired TLS certificate on shop.acme-demo.com:443',
   'The TLS certificate served on port 443 expired 12 days ago; clients get a certificate error and may be trained to ignore warnings.',
   now() - interval '12 hours', 'LOW', 'oasm-issue-tls-expired-0010', 'SSL_CERTIFICATE',
   'https://oasm.example.com/issues/oasm-issue-tls-expired-0010', 'a5a50000-0000-4000-8000-0000000000aa', :tenant)
ON CONFLICT (asm_finding_id) DO NOTHING;

COMMIT;

-- Cleanup (run by hand to remove the seed):
-- DELETE FROM assets WHERE asset_external_reference LIKE 'oasm:asset:%';      -- cascades to asm_findings and assets_tags
-- DELETE FROM asm_sources WHERE asm_source_id = 'a5a50000-0000-4000-8000-000000000001';
-- DELETE FROM tags WHERE tag_id = 'a5a50000-0000-4000-8000-0000000000f1';
