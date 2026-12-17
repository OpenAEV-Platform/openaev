function buildAllScenarioTabs(params: {
  isChained: boolean;
  lessonsEnabled: boolean | undefined;
  versionsEnabled: boolean;
  t: (value: string) => string;
}): [string, string][] {
  const {
    isChained,
    lessonsEnabled,
    versionsEnabled,
    t,
  } = params;

  if (isChained) {
    return [
      ['', t('Overview')],
      ['/scope', t('Scope')],
      ['/logic', t('Logic')],
      ['/attack-path', t('Attack Path')],
      ['/execution', t('Execution')],
      ['/findings', t('Findings')],
      ...(lessonsEnabled ? [['/lessons', t('Lessons learned')] as [string, string]] : []),
      ['/graph', t('Graph')],
      ['/statistics', t('Statistics')],
    ];
  }

  return [
    ['', t('Overview')],
    ['/injects', t('Injects')],
    ['/tests', t('Tests')],
    ['/execution', t('Execution')],
    ['/findings', t('Findings')],
    ...(lessonsEnabled ? [['/lessons', t('Lessons learned')] as [string, string]] : []),
    ['/graph', t('Graph')],
    ['/statistics', t('Statistics')],
    ...(versionsEnabled ? [['/versions', t('Versions')] as [string, string]] : []),
  ];
}

export default function buildScenarioTabs(params: {
  isChained: boolean;
  lessonsEnabled: boolean | undefined;
  versionsEnabled: boolean;
  // The Graph tab reads the graph routes, which need READ on assets (ACCESS_ASSETS).
  canAccessAssets: boolean;
  t: (value: string) => string;
}): [string, string][] {
  const { canAccessAssets, ...rest } = params;
  const tabs = buildAllScenarioTabs(rest);
  return canAccessAssets ? tabs : tabs.filter(([path]) => path !== '/graph');
}
