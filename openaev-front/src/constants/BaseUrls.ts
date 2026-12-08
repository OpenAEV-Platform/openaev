// ADMIN ROUTES

export const ADMIN_BASE_URL = '/admin';

export const DASHBOARD_BASE_URL = '/admin/workspaces/custom_dashboards';

export const SCENARIO_BASE_URL = '/admin/scenarios';
export const SIMULATION_BASE_URL = '/admin/simulations';
export const ATOMIC_BASE_URL = '/admin/atomic_testings';

// Assets
export const ENDPOINT_BASE_URL = '/admin/assets';
export const ASSET_BASE_URL = '/admin/assets';
export const ASSET_GROUP_BASE_URL = '/admin/asset_groups';
export const SECURITY_PLATFORM_BASE_URL = '/admin/security_platforms';

// Peoples - top-level sections (no shared "teams" parent segment).
export const PLAYER_BASE_URL = '/admin/persons';
export const PERSON_BASE_URL = '/admin/persons';
export const TEAM_BASE_URL = '/admin/teams';
// Business-side organization management (left menu > Organizations).
export const ORGANIZATION_BASE_URL = '/admin/organizations';

// Components
export const CHANNEL_BASE_URL = '/admin/components/channels';
export const CHALLENGE_BASE_URL = '/admin/components/challenges';

export const PAYLOAD_BASE_URL = '/admin/payloads';
export const THREAT_ARSENAL_BASE_URL = '/admin/threat-arsenal';
export const FINDING_BASE_URL = '/admin/findings';

// Integrations
export const COLLECTOR_BASE_URL = '/admin/integrations/collectors';

// Settings
export const GROUP_BASE_URL = '/admin/settings/security/groups';
export const USER_BASE_URL = '/admin/settings/security/users';
export const ROLE_BASE_URL = '/admin/settings/security/roles';
// Admin-side organization administration (Settings > Security > Organizations).
export const SECURITY_ORGANIZATION_BASE_URL = '/admin/settings/security/organizations';
export const ASSET_RULES_BASE_URL = '/admin/settings/customization/asset_rules';
// Lessons learned templates live under Settings > Customization (right menu).
export const LESSONS_TEMPLATES_BASE_URL = '/admin/settings/customization/lessons';

// Standalone (chrome-less) report render route, a router-root route relative to the router basename.
// It is embedded as the in-app report preview and captured headless for the PDF.
export const REPORTING_RENDER_ROUTE = 'reporting/:reportingId/render';

// Redirects
export const REDIRECT_CONNECT_XTM_HUB_URL = '/redirect/connect-xtm-hub';
