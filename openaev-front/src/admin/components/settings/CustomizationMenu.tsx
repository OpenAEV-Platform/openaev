import { Icon } from '@filigran/design-system';
import { type FunctionComponent, memo } from 'react';

import RightMenu, { type RightMenuEntry } from '../../../components/common/menu/RightMenu';
import { LESSONS_TEMPLATES_BASE_URL } from '../../../constants/BaseUrls';
import useAuth from '../../../utils/hooks/useAuth';
import useEnterpriseEdition from '../../../utils/hooks/useEnterpriseEdition';
import { useAbility } from '../../../utils/permissions/permissionsContext';
import { ACTIONS, SUBJECTS } from '../../../utils/permissions/types';
import { useIsFeatureEnabled } from '../../../utils/utils';
import EEChip from '../common/entreprise_edition/EEChip';
import { canAccessTenantSettings } from '../nav/config/settings.config';

/**
 * Right submenu of Settings > Customization, mirroring OpenCTI's
 * CustomizationMenu (where Notifiers lives under Customization).
 */
const CustomizationMenuComponent: FunctionComponent = () => {
  const { settings } = useAuth();
  const ability = useAbility();
  const { isValidated: isEnterpriseEdition } = useEnterpriseEdition();
  const isSocApprovalEnabled = useIsFeatureEnabled('OCTI_APPROVAL_SCENARIO_PROCESS');
  // The autonomous-attack customization is driven by XTM One (the AI brain); show it only when XTM
  // One is connected, matching the launch entry point's own gate.
  const autonomousReady = settings.platform_xtm_one_configured === true;
  const hasTenantSettingsAccess = canAccessTenantSettings(ability);

  const entries: RightMenuEntry[] = [
    {
      path: '/admin/settings/customization/asset_rules',
      icon: () => (<Icon name="layers" size={16} />),
      label: 'Default asset rules',
    },
    ...(hasTenantSettingsAccess
      ? [{
          path: '/admin/settings/customization/custom_domains',
          icon: () => (<Icon name="server" size={16} />),
          label: 'Custom domains',
        }]
      : []),
    {
      path: '/admin/settings/customization/notifiers',
      icon: () => (<Icon name="bell" size={16} />),
      label: 'Notifiers',
    },
    ...(ability.can(ACTIONS.ACCESS, SUBJECTS.LESSONS_LEARNED)
      ? [{
          path: LESSONS_TEMPLATES_BASE_URL,
          icon: () => (<Icon name="graduation-cap" size={16} />),
          label: 'Lessons learned',
        }]
      : []),
    ...(autonomousReady
      ? [{
          path: '/admin/settings/customization/autonomous_attack',
          icon: () => (<Icon name="sparkles" size={16} />),
          label: 'Autonomous attack',
          chip: isEnterpriseEdition ? undefined : <EEChip />,
        }]
      : []),
    ...(isSocApprovalEnabled && hasTenantSettingsAccess
      ? [{
          path: '/admin/settings/customization/security_coverage',
          icon: () => (<Icon name="shield-check" size={16} />),
          label: 'Security Coverage',
          chip: isEnterpriseEdition ? undefined : <EEChip />,
        }]
      : []),
  ];

  return (
    <RightMenu entries={entries} />
  );
};

const CustomizationMenu = memo(CustomizationMenuComponent);

export default CustomizationMenu;
