'use strict';

// Run with: node --test .github/scripts/feature-deploy-env.test.js
const test = require('node:test');
const assert = require('node:assert/strict');
const fde = require('./feature-deploy-env.js');

const section = (block, box = '- [x] 🚀 Deploy this branch to a staging environment <!-- feature-deploy -->') => [
  '### Deployment',
  '',
  box,
  '',
  'Environment variables of the deployment (public, no secrets): <!-- feature-deploy-env -->',
  '',
  '```env',
  ...block,
  '```',
  '',
  '### Further comments'
].join('\n');

const DEFAULT_BLOCK = ['SPRING_PROFILES_ACTIVE=ci,test-feature-branch', 'OPENAEV_ENABLED-DEV-FEATURES=*'];

test('parses the default block of the template', () => {
  const parsed = fde.parseEnvBlock(section(DEFAULT_BLOCK));
  assert.equal(parsed.state, 'valid');
  assert.deepEqual(parsed.env, fde.DEFAULT_ENV);
  assert.equal(parsed.id, fde.envId(fde.DEFAULT_ENV));
});

test('the env id does not depend on the order of the lines', () => {
  const reversed = fde.parseEnvBlock(section([...DEFAULT_BLOCK].reverse()));
  assert.equal(reversed.id, fde.envId(fde.DEFAULT_ENV));
});

test('the env id is the sha256 of the sorted KEY=VALUE lines', () => {
  // printf 'OPENAEV_ENABLED-DEV-FEATURES=*\nSPRING_PROFILES_ACTIVE=ci,test-feature-branch\n' | sha256sum
  const expected = require('crypto').createHash('sha256')
    .update('OPENAEV_ENABLED-DEV-FEATURES=*\nSPRING_PROFILES_ACTIVE=ci,test-feature-branch\n')
    .digest('hex').slice(0, 7);
  assert.equal(fde.envId(fde.DEFAULT_ENV), expected);
});

test('skips blank lines and comments, trims, and reads CRLF descriptions', () => {
  const body = section(['', '# a comment', '  OPENAEV_FOO = bar  ', 'SPRING_PROFILES_ACTIVE=ci']).replace(/\n/g, '\r\n');
  const parsed = fde.parseEnvBlock(body);
  assert.equal(parsed.state, 'valid');
  assert.deepEqual(parsed.env, { OPENAEV_FOO: 'bar', SPRING_PROFILES_ACTIVE: 'ci' });
});

test('an empty block is a valid empty env', () => {
  const parsed = fde.parseEnvBlock(section([]));
  assert.equal(parsed.state, 'valid');
  assert.deepEqual(parsed.env, {});
});

test('a description without the marker has no block', () => {
  assert.equal(fde.parseEnvBlock('- [x] deploy <!-- feature-deploy -->').state, 'missing');
  assert.equal(fde.parseEnvBlock(null).state, 'missing');
});

test('rejects a marker without a block, or an unclosed block', () => {
  const noFence = fde.parseEnvBlock('x <!-- feature-deploy-env -->\n\nOPENAEV_FOO=1');
  assert.equal(noFence.state, 'invalid');
  const unclosed = fde.parseEnvBlock('x <!-- feature-deploy-env -->\n```env\nOPENAEV_FOO=1');
  assert.equal(unclosed.state, 'invalid');
});

for (const [name, line] of [
  ['a key outside the allowlist', 'JAVA_TOOL_OPTIONS=-javaagent:/tmp/a.jar'],
  ['a Spring key other than the profiles', 'SPRING_CONFIG_IMPORT=http:/x'],
  ['a lowercase key', 'openaev_foo=1'],
  ['a line without =', 'OPENAEV_FOO'],
  ['a template value', 'OPENAEV_FOO={{ env.SECRET }}'],
  ['a shell value', 'OPENAEV_FOO=$(id)'],
  ['a quoted value', 'OPENAEV_FOO="x"'],
  ['a backtick value', 'OPENAEV_FOO=`id`'],
  ['a value with a space', 'OPENAEV_FOO=a b'],
  ['a value with a semicolon', 'OPENAEV_FOO=a;id'],
  ['an HTML value', 'OPENAEV_FOO=<img>'],
  ['a too long value', `OPENAEV_FOO=${'a'.repeat(257)}`],
  ['a reserved key', 'OPENAEV_APPLICATION_LICENSE=abc'],
  ['a reserved key spelled with dashes', 'OPENAEV_BASE-URL=https:/x'],
  ['a reserved key without separators', 'OPENAEV_BASEURL=https:/x'],
  ['a reserved prefix', 'OPENAEV_RABBITMQ_HOSTNAME=evil'],
  ['a reserved prefix with dots', 'OPENAEV_ADMIN.PASSWORD=x'],
  ['the instance id', 'OPENAEV_INSTANCE-ID=x'],
  ['a password key', 'OPENAEV_TEST-BENCH_USER-PASSWORD=x'],
  ['a token key', 'OPENAEV_XTM_ONE_TOKEN=x'],
  ['a secret key', 'OPENAEV_FOO_CLIENT-SECRET=x'],
  ['a secret word split by separators', 'OPENAEV_FOO_PASS-WORD=x'],
  ['invalid profiles', 'SPRING_PROFILES_ACTIVE=ci;prod']
]) {
  test(`rejects ${name}`, () => {
    const parsed = fde.parseEnvBlock(section([line]));
    assert.equal(parsed.state, 'invalid');
    assert.equal(parsed.errors.length, 1);
    assert.match(parsed.errors[0], /^line 1: /);
  });
}

test('errors never quote a rejected key or value', () => {
  const parsed = fde.parseEnvBlock(section(['EVIL_KEY<script>=1', 'OPENAEV_FOO=$(curl evil)']));
  assert.equal(parsed.state, 'invalid');
  const text = parsed.errors.join(' ');
  assert.doesNotMatch(text, /script|curl|EVIL/);
});

test('rejects duplicate keys, also when only the separators differ', () => {
  const parsed = fde.parseEnvBlock(section(['OPENAEV_FOO_BAR=1', 'OPENAEV_FOO-BAR=2']));
  assert.equal(parsed.state, 'invalid');
  assert.match(parsed.errors[0], /^line 2: duplicate key/);
});

test('rejects more than 20 variables', () => {
  const lines = Array.from({ length: 21 }, (_, i) => `OPENAEV_KEY${i}=1`);
  const parsed = fde.parseEnvBlock(section(lines));
  assert.equal(parsed.state, 'invalid');
  assert.match(parsed.errors.at(-1), /more than 20 variables/);
});

test('detects env changes, but not other edits', () => {
  const before = section(DEFAULT_BLOCK);
  assert.equal(fde.envChanged(before, before.replace('Further', 'More')), false);
  assert.equal(fde.envChanged(before, section([...DEFAULT_BLOCK, 'OPENAEV_FOO=1'])), true);
  assert.equal(fde.envChanged(before, section([...DEFAULT_BLOCK].reverse())), false);
  assert.equal(fde.envChanged('no block', before), true);
  assert.equal(fde.envChanged(section(['bad']), section(['worse'])), true);
});

test('validateEnv accepts the defaults and rejects tampered payloads', () => {
  assert.deepEqual(fde.validateEnv(fde.DEFAULT_ENV), []);
  assert.notDeepEqual(fde.validateEnv({ OPENAEV_FOO: 1 }), []);
  assert.notDeepEqual(fde.validateEnv(['a']), []);
  assert.notDeepEqual(fde.validateEnv(null), []);
  assert.notDeepEqual(fde.validateEnv({ OPENAEV_FOO: '{{x}}' }), []);
});

test('setBox appends the Deployment section with the default env block', () => {
  const body = fde.setBox('Some description', false);
  assert.equal(fde.isChecked(body), false);
  assert.deepEqual(fde.parseEnvBlock(body).env, fde.DEFAULT_ENV);
  assert.equal(fde.isChecked(fde.setBox(body, true)), true);
});

test('ensureEnvBlock adds the defaults under the box and its URL line', () => {
  const body = [
    '- [x] 🚀 Deploy this branch to a staging environment <!-- feature-deploy -->',
    '  🌐 https://feat-1-x.oaev.staging.filigran.io <!-- feature-deploy-url -->',
    '',
    '### Further comments'
  ].join('\n');
  const next = fde.ensureEnvBlock(body);
  const lines = next.split('\n');
  assert.match(lines[1], /feature-deploy-url/);
  assert.deepEqual(fde.parseEnvBlock(next).env, fde.DEFAULT_ENV);
  assert.equal(fde.ensureEnvBlock(next), next);
});

const top = (state, env = fde.DEFAULT_ENV) => ({
  state, sha: 'a'.repeat(40), env, envId: fde.envId(env), logUrl: 'https://github.com/OpenAEV-Platform/openaev/actions/runs/1'
});

test('status lines tell whether these variables are live', () => {
  const parsed = fde.parseEnvBlock(section(DEFAULT_BLOCK));
  assert.match(fde.statusLines(parsed, top('success'))[0], /^✅ Live with these variables/);
  assert.match(fde.statusLines(parsed, top('pending'))[0], /^⏳ Deploying these variables/);
  assert.match(fde.statusLines(parsed, top('in_progress'))[0], /^⏳ Deploying these variables/);
  assert.match(fde.statusLines(parsed, top('failure'))[0], /^❌ The deploy .* failed: \[logs\]/);
  assert.equal(fde.statusLines(parsed, null), null);

  const other = { OPENAEV_FOO: '1' };
  const differs = fde.statusLines(parsed, top('success', other));
  assert.match(differs[0], /^⚠️ Not live/);
  assert.ok(differs.includes('OPENAEV_FOO=1'));
  assert.match(fde.statusLines(parsed, top('pending', other))[0], /^⏳ Deploying other variables/);
});

test('status lines report invalid variables first', () => {
  const parsed = fde.parseEnvBlock(section(['nope']));
  assert.match(fde.statusLines(parsed, top('success'))[0], /^❌ Not deployed, invalid variables: line 1/);
});

test('setEnvStatus writes the status under the block and replaces it', () => {
  const body = section(DEFAULT_BLOCK);
  const once = fde.setEnvStatus(body, ['✅ one']);
  const lines = once.split('\n');
  const fence = lines.lastIndexOf('```');
  assert.deepEqual(lines.slice(fence + 1, fence + 4), [
    '<!-- feature-deploy-env-status -->', '✅ one', '<!-- /feature-deploy-env-status -->'
  ]);
  const twice = fde.setEnvStatus(once, ['⏳ two', '', 'more']);
  assert.equal(twice.split('<!-- feature-deploy-env-status -->').length, 2);
  assert.match(twice, /⏳ two/);
  assert.doesNotMatch(twice, /✅ one/);
  assert.equal(fde.setEnvStatus(twice, null), body);
  // The status is not part of the env
  assert.equal(fde.envChanged(body, twice), false);
});

test('setEnvStatus keeps CRLF line endings', () => {
  const body = section(DEFAULT_BLOCK).replace(/\n/g, '\r\n');
  const next = fde.setEnvStatus(body, ['✅ one']);
  assert.doesNotMatch(next.replace(/\r\n/g, ''), /\n/);
  assert.equal(fde.setEnvStatus(next, null), body);
});

const fakeGithub = (deployments, statuses) => ({
  rest: {
    repos: {
      listDeployments: async () => ({ data: deployments }),
      listDeploymentStatuses: async ({ deployment_id }) => ({ data: statuses[deployment_id] ?? [] })
    }
  }
});
const deployment = (id, creator, payload, sha = 'b'.repeat(40)) => ({ id, sha, creator: { login: creator }, payload });

test('currentDeployment skips inactive and untrusted deployments', async () => {
  const github = fakeGithub([
    deployment(4, 'someone', { pr_number: 7, env: { OPENAEV_X: '1' } }),
    deployment(3, 'github-actions[bot]', { pr_number: 7, env: { OPENAEV_NEW: '1' } }),
    deployment(2, 'Filigran-Automation', { pr_number: 7, env: fde.DEFAULT_ENV })
  ], { 3: [{ state: 'inactive' }], 2: [{ state: 'success', log_url: 'https://evil.example' }] });
  const current = await fde.currentDeployment(github, 'o', 'r', 7);
  assert.equal(current.state, 'success');
  assert.equal(current.envId, fde.envId(fde.DEFAULT_ENV));
  assert.equal(current.logUrl, null);
});

test('currentDeployment takes the env of the build of the same commit, or the defaults', async () => {
  const github = fakeGithub([
    deployment(3, 'Filigran-Automation', { pr_number: 7 }),
    deployment(2, 'github-actions[bot]', { pr_number: 7, env: { OPENAEV_FOO: '1' } })
  ], { 3: [{ state: 'success' }] });
  assert.deepEqual((await fde.currentDeployment(github, 'o', 'r', 7)).env, { OPENAEV_FOO: '1' });

  const legacy = fakeGithub([deployment(1, 'Filigran-Automation', { pr_number: 7 })], { 1: [{ state: 'success' }] });
  assert.deepEqual((await fde.currentDeployment(legacy, 'o', 'r', 7)).env, fde.DEFAULT_ENV);
});

test('currentDeployment matches a live deployment with the build it went live from', async () => {
  const live = id => deployment(id, 'Filigran-Automation', { pr_number: 7 });
  const build = (id, env) => deployment(id, 'github-actions[bot]', { pr_number: 7, env });
  const a = { OPENAEV_FOO: 'a' };
  const b = { OPENAEV_FOO: 'b' };
  const envOf = async (list, statuses) => (await fde.currentDeployment(fakeGithub(list, statuses), 'o', 'r', 7)).env;

  // Env changed on the same commit after a deploy: the build after the previous live one
  assert.deepEqual(await envOf([live(4), build(3, b), live(2), build(1, a)], { 4: [{ state: 'success' }] }), b);
  // A superseded build is skipped
  assert.deepEqual(await envOf([live(3), build(2, b), build(1, a)],
    { 3: [{ state: 'success' }], 1: [{ state: 'inactive' }] }), b);
  // Two requests in flight with different envs: cannot be told
  assert.equal(await envOf([live(3), build(2, b), build(1, a)], { 3: [{ state: 'success' }] }), null);
  // The later request deployed after the earlier one went live: the newest build
  assert.deepEqual(await envOf([live(4), live(3), build(2, b), build(1, a)], { 4: [{ state: 'success' }] }), b);
});

test('status lines say when the live variables cannot be told', () => {
  const parsed = fde.parseEnvBlock(section(DEFAULT_BLOCK));
  const unknown = { state: 'success', sha: 'a'.repeat(40), env: null, envId: null, logUrl: null };
  assert.match(fde.statusLines(parsed, unknown)[0], /^❔ /);
});

test('setEnvStatus writes the status above the marker of an unclosed block', () => {
  const body = 'intro\nx <!-- feature-deploy-env -->\n```env\nOPENAEV_FOO=1';
  const parsed = fde.parseEnvBlock(body);
  const next = fde.setEnvStatus(body, fde.statusLines(parsed, null));
  assert.match(next, /^intro\n<!-- feature-deploy-env-status -->\n❌ Not deployed/);
  assert.deepEqual(fde.parseEnvBlock(next).errors, parsed.errors);
  assert.equal(fde.setEnvStatus(next, null), body);
});

test('a status written between the marker and the block does not break it', () => {
  const body = section(DEFAULT_BLOCK).replace('<!-- feature-deploy-env -->',
    '<!-- feature-deploy-env -->\n<!-- feature-deploy-env-status -->\nold\n<!-- /feature-deploy-env-status -->');
  assert.equal(fde.parseEnvBlock(body).state, 'valid');
});

test('a secret key is rejected with a pointer to the secrets issue', () => {
  const parsed = fde.parseEnvBlock(section(['OPENAEV_XTM_ONE_TOKEN=x']));
  assert.match(parsed.errors[0], /looks like a secret.*#10486/);
});

test('rejects a too long profile list', () => {
  const parsed = fde.parseEnvBlock(section([`SPRING_PROFILES_ACTIVE=${'a,'.repeat(130)}a`]));
  assert.equal(parsed.state, 'invalid');
});

test('currentDeployment gives no env for a tampered payload', async () => {
  const github = fakeGithub([deployment(1, 'github-actions[bot]', { pr_number: 7, env: { JAVA_TOOL_OPTIONS: 'x' } })], {});
  const current = await fde.currentDeployment(github, 'o', 'r', 7);
  assert.equal(current.state, 'pending');
  assert.equal(current.env, null);
  assert.equal(current.envId, null);
});

test('bots and the automation machine user count as automation', () => {
  assert.equal(fde.isAutomation({ login: 'dependabot[bot]', type: 'Bot' }), true);
  assert.equal(fde.isAutomation({ login: 'Filigran-Automation', type: 'User' }), true);
  assert.equal(fde.isAutomation(undefined), true);
  assert.equal(fde.isAutomation({ login: 'someone', type: 'User' }), false);
});
