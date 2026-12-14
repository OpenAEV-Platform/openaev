'use strict';

// Deployment section of a PR description: the checkbox that opts the branch in, the env block
// that is the exact environment of the deployment, and the status line written under that block.
// Used by deploy-feature-branch.yml through actions/github-script. The values come from the PR
// description, so they are validated here before they reach a deployment payload, and again by
// the deployment before they reach the staging platform.

const crypto = require('crypto');

// Keep in sync with the Deployment section of .github/PULL_REQUEST_TEMPLATE.md
const BOX = /^([ \t]*[-*+][ \t]+\[)([ xX])(\][^\n]*<!--\s*feature-deploy\s*-->)/m;
const BOX_LINE = /<!--\s*feature-deploy\s*-->/;
const URL_LINE = /<!--\s*feature-deploy-url\s*-->/;
const LABEL = '🚀 Deploy this branch to a staging environment <!-- feature-deploy -->';
const ENV_MARKER = /<!--\s*feature-deploy-env\s*-->/;
const ENV_INTRO = 'Environment variables of the deployment (public, no secrets): <!-- feature-deploy-env -->';
const STATUS_START = '<!-- feature-deploy-env-status -->';
const STATUS_END = '<!-- /feature-deploy-env-status -->';
const STATUS_BLOCK = /\r?\n<!--\s*feature-deploy-env-status\s*-->[\s\S]*?<!--\s*\/feature-deploy-env-status\s*-->/g;

// Keep in sync with the PR template and with the defaults of the deployment
const DEFAULT_ENV = Object.freeze({
  SPRING_PROFILES_ACTIVE: 'ci,test-feature-branch',
  'OPENAEV_ENABLED-DEV-FEATURES': '*'
});

// Keep the rules below in sync with the validation of the deployment
const MAX_VARIABLES = 20;
const KEY = /^OPENAEV_[A-Z0-9_.-]{1,64}$/;
const PROFILES = /^[a-z0-9-]+(,[a-z0-9-]+)*$/;
// No braces, %, $, quotes, backticks, spaces, ;, < > or line breaks: nothing a template engine, a
// shell, an env file, YAML or Markdown would interpret, even unquoted
const VALUE = /^[A-Za-z0-9_.,:/@*+=-]{0,256}$/;
// Set by the staging platform, or secrets. Spring's relaxed binding reads OPENAEV_BASE_URL,
// OPENAEV_BASEURL and OPENAEV_BASE-URL alike, so keys are compared without separators.
const RESERVED = [
  'OPENAEVADMIN',
  'OPENAEVAPPLICATIONLICENSE',
  'OPENAEVBASEURL',
  'OPENAEVHEALTHCHECKKEY',
  'OPENAEVINSTANCEID',
  'OPENAEVMAILIMAP',
  'OPENAEVMETRICSKEY',
  'OPENAEVRABBITMQ',
  'OPENAEVS3',
  'OPENAEVXTMOPENCTI'
];

// Machine user of the deployment automation, which creates the live deployment and the URL line
const AUTOMATION_USERS = ['Filigran-Automation'];
// The block is public: keys that name a secret are rejected. Secrets for feature branches are not
// supported yet (#10486).
const SECRET_WORDS = ['TOKEN', 'PASSWORD', 'SECRET'];

// Deployments of a PR environment are created by the dispatcher, then by the deployment automation
// once the image is live
const TRUSTED_CREATORS = ['github-actions[bot]', ...AUTOMATION_USERS];
const LOG_URL = /^https:\/\/github\.com\/OpenAEV-Platform\/openaev\/actions\/runs\/\d+(\/attempts\/\d+)?$/;
const SHA = /^[0-9a-f]{40}$/;

const normalize = key => key.toUpperCase().replace(/[-_.]/g, '');

function keyError(key, value) {
  if (key === 'SPRING_PROFILES_ACTIVE') {
    return PROFILES.test(value) && VALUE.test(value)
      ? null
      : 'SPRING_PROFILES_ACTIVE must be comma-separated profile names, 256 characters at most';
  }
  if (!KEY.test(key)) return 'only SPRING_PROFILES_ACTIVE and OPENAEV_* keys in capitals are allowed';
  const normalized = normalize(key);
  if (RESERVED.some(prefix => normalized.startsWith(prefix))) return `${key} is set by the staging platform`;
  if (SECRET_WORDS.some(word => normalized.includes(word))) {
    return `${key} looks like a secret: this block is public, and secrets cannot be passed to a feature branch yet (#10486)`;
  }
  if (!VALUE.test(value)) return `the value of ${key} has a forbidden character or is too long`;
  return null;
}

// Validates an env object read back from a deployment payload. Returns the list of errors.
function validateEnv(env) {
  if (!env || typeof env !== 'object' || Array.isArray(env)) return ['not an object'];
  const entries = Object.entries(env);
  const errors = [];
  if (entries.length > MAX_VARIABLES) errors.push(`more than ${MAX_VARIABLES} variables`);
  const seen = new Set();
  for (const [key, value] of entries) {
    if (typeof value !== 'string') {
      errors.push('a value is not a string');
      continue;
    }
    const error = keyError(key, value);
    if (error) errors.push(error);
    if (seen.has(normalize(key))) errors.push('duplicate key');
    seen.add(normalize(key));
  }
  return errors;
}

// Short identifier of an env, computed the same way by the deployment:
// sha256 of the sorted KEY=VALUE lines, each ending with a line break.
function envId(env) {
  const canonical = Object.keys(env).sort().map(key => `${key}=${env[key]}\n`).join('');
  return crypto.createHash('sha256').update(canonical).digest('hex').slice(0, 7);
}

// Reads the env block of a PR description:
//   { state: 'missing' }                              no marker
//   { state: 'invalid', errors, raw, end? }           marker without a valid block
//   { state: 'valid', env, id, raw, end }             end: line index of the closing fence
// Errors never quote the description, only line numbers and keys that passed the key pattern.
// The status block written under the env block is ignored.
function parseEnvBlock(body) {
  const lines = (body || '').replace(STATUS_BLOCK, '').split(/\r?\n/);
  const marker = lines.findIndex(line => ENV_MARKER.test(line));
  if (marker < 0) return { state: 'missing' };

  let open = marker + 1;
  while (open < lines.length && lines[open].trim() === '') open++;
  if (open >= lines.length || !/^\s*```(env)?\s*$/.test(lines[open])) {
    return { state: 'invalid', errors: ['the variables must be in a ```env block right under the marker'], raw: '' };
  }
  let end = open + 1;
  while (end < lines.length && !/^\s*```\s*$/.test(lines[end])) end++;
  const content = lines.slice(open + 1, end);
  const raw = content.join('\n');
  if (end >= lines.length) return { state: 'invalid', errors: ['the ```env block is not closed'], raw };

  const env = {};
  const errors = [];
  const seen = new Set();
  content.forEach((line, index) => {
    const text = line.trim();
    if (text === '' || text.startsWith('#')) return;
    const where = `line ${index + 1}`;
    const eq = text.indexOf('=');
    if (eq <= 0) {
      errors.push(`${where}: expected KEY=VALUE`);
      return;
    }
    const key = text.slice(0, eq).trim();
    const value = text.slice(eq + 1).trim();
    const error = keyError(key, value);
    if (error) {
      errors.push(`${where}: ${error}`);
      return;
    }
    if (seen.has(normalize(key))) {
      errors.push(`${where}: duplicate key ${key}`);
      return;
    }
    seen.add(normalize(key));
    env[key] = value;
  });
  if (seen.size > MAX_VARIABLES) errors.push(`more than ${MAX_VARIABLES} variables`);
  if (errors.length > 0) return { state: 'invalid', errors, raw, end };
  return { state: 'valid', env, id: envId(env), raw, end };
}

// Compares two descriptions: true when the env they define differs
function envChanged(before, after) {
  const key = parsed => {
    if (parsed.state === 'valid') return `valid:${parsed.id}`;
    if (parsed.state === 'invalid') return `invalid:${parsed.raw}`;
    return 'missing';
  };
  return key(parseEnvBlock(before)) !== key(parseEnvBlock(after));
}

// Bots and the automation's machine user never deploy, whatever their permission
const isAutomation = user => !user || user.type === 'Bot' || AUTOMATION_USERS.includes(user.login);

const hasBox = body => BOX.test(body || '');
const isChecked = body => {
  const match = (body || '').match(BOX);
  return !!match && match[2].toLowerCase() === 'x';
};

function envSection(env) {
  const lines = Object.entries(env).map(([key, value]) => `${key}=${value}`);
  return [ENV_INTRO, '', '```env', ...lines, '```'];
}

// Ticks or unticks the box, appending the whole Deployment section, env block included, when the
// description has no box
function setBox(body, checked) {
  if (hasBox(body)) return body.replace(BOX, `$1${checked ? 'x' : ' '}$3`);
  const section = ['### Deployment', '', `- [${checked ? 'x' : ' '}] ${LABEL}`, '', ...envSection(DEFAULT_ENV)];
  return `${(body || '').trimEnd()}\n\n${section.join('\n')}\n`;
}

// Adds the default env block under the box (and its URL line) of a description that has none
function ensureEnvBlock(body) {
  if (!body || ENV_MARKER.test(body) || !hasBox(body)) return body;
  const eol = body.includes('\r\n') ? '\r\n' : '\n';
  const lines = body.split(/\r?\n/);
  let at = lines.findIndex(line => BOX_LINE.test(line)) + 1;
  if (at < lines.length && URL_LINE.test(lines[at])) at++;
  lines.splice(at, 0, '', ...envSection(DEFAULT_ENV));
  return lines.join(eol);
}

function envFence(env) {
  return ['```env', ...Object.entries(env).map(([key, value]) => `${key}=${value}`), '```'];
}

// Status lines for the env block, from the latest active deployment of the PR (null if none).
// Returns null when there is nothing to say.
function statusLines(parsed, top) {
  if (parsed.state === 'missing') return null;
  if (parsed.state === 'invalid') {
    const shown = parsed.errors.slice(0, 5).join('; ');
    const more = parsed.errors.length > 5 ? `; and ${parsed.errors.length - 5} more` : '';
    return [`❌ Not deployed, invalid variables: ${shown}${more}.`];
  }
  if (!top) return null;

  const tag = `\`${top.sha.slice(0, 7)}\` · env \`${top.envId ?? 'unknown'}\``;
  if (!top.envId) {
    return [`❔ The variables of the latest deployment (\`${top.sha.slice(0, 7)}\`, ${top.state}) cannot be told.`];
  }
  const same = top.envId === parsed.id;
  switch (top.state) {
    case 'success':
      if (same) return [`✅ Live with these variables (${tag}).`];
      return [
        `⚠️ Not live: the staging environment runs other variables (${tag}). Tick the box to deploy these.`,
        ...(top.env ? ['', '<details><summary>Variables live</summary>', '', ...envFence(top.env), '', '</details>'] : [])
      ];
    case 'failure':
    case 'error': {
      const logs = top.logUrl ? `: [logs](${top.logUrl})` : '';
      const other = same ? '' : ' It used other variables than these.';
      return [`❌ The deploy of ${tag} failed${logs}.${other}`];
    }
    default:
      return same
        ? [`⏳ Deploying these variables (${tag}).`]
        : [`⏳ Deploying other variables (${tag}); these ones are not deployed. Tick the box to deploy them.`];
  }
}

// Replaces the status written under the env block, or removes it when lines is null. When the
// block has no closing fence, the status goes above the marker line instead.
function setEnvStatus(body, lines) {
  const eol = (body || '').includes('\r\n') ? '\r\n' : '\n';
  const without = (body || '').replace(STATUS_BLOCK, '');
  if (!lines) return without;
  const parsed = parseEnvBlock(without);
  if (parsed.state === 'missing') return without;
  const all = without.split(/\r?\n/);
  const at = parsed.end === undefined ? all.findIndex(line => ENV_MARKER.test(line)) : parsed.end + 1;
  all.splice(at, 0, STATUS_START, ...lines, STATUS_END);
  return all.join(eol);
}

// The env a deployment ran with, or null when it cannot be told. Deployments created before env
// blocks existed carry none and ran with the defaults. A live deployment created by the automation
// without the env takes the one of the build deployment it went live from: a build of the same
// commit created after the previous live deployment of that commit and not superseded (inactive).
// The deploys of a PR run one at a time in request order, so with none in that range it is the
// newest build.
// all: the trusted deployments of the PR, newest first.
async function deploymentEnv(deployment, all, latestState) {
  const own = deployment.payload?.env;
  if (own !== undefined) return validateEnv(own).length === 0 ? own : null;
  const sameSha = all.filter(d => d.id < deployment.id && d.sha === deployment.sha);
  const builds = sameSha.filter(d => d.creator?.login === 'github-actions[bot]' && d.payload?.env !== undefined);
  if (builds.length === 0) return DEFAULT_ENV;
  const previousLive = sameSha.find(d => d.creator?.login !== 'github-actions[bot]');
  let candidates = builds.filter(d => !previousLive || d.id > previousLive.id);
  if (candidates.length === 0) candidates = builds.slice(0, 1);
  const active = [];
  for (const build of candidates) {
    if ((await latestState(build)) !== 'inactive') active.push(build);
  }
  if (active.length === 0 || active.some(d => validateEnv(d.payload.env).length > 0)) return null;
  const id = envId(active[0].payload.env);
  return active.every(d => envId(d.payload.env) === id) ? active[0].payload.env : null;
}

// Latest deployment of the PR that is not inactive (superseded, retired or PR closed)
async function currentDeployment(github, owner, repo, prNumber) {
  const { data } = await github.rest.repos.listDeployments({
    owner, repo, environment: `feature-pr-${prNumber}`, per_page: 30
  });
  const deployments = data.filter(d =>
    TRUSTED_CREATORS.includes(d.creator?.login) && Number(d.payload?.pr_number) === prNumber && SHA.test(d.sha));
  const latestStatus = async d => (await github.rest.repos.listDeploymentStatuses({
    owner, repo, deployment_id: d.id, per_page: 1
  })).data[0];
  for (const deployment of deployments) {
    const status = await latestStatus(deployment);
    const state = status?.state ?? 'pending';
    if (state === 'inactive') continue;
    const env = await deploymentEnv(deployment, deployments, async d => (await latestStatus(d))?.state);
    const logUrl = LOG_URL.test(status?.log_url ?? '') ? status.log_url : null;
    return { state, sha: deployment.sha, env, envId: env ? envId(env) : null, logUrl };
  }
  return null;
}

// Applies change to the description, re-read right before writing so a concurrent edit is kept
async function updateBody(github, owner, repo, prNumber, change) {
  const { data: pr } = await github.rest.pulls.get({ owner, repo, pull_number: prNumber });
  const body = pr.body || '';
  const next = change(body);
  if (next !== body) await github.rest.pulls.update({ owner, repo, pull_number: prNumber, body: next });
  return next;
}

module.exports = {
  DEFAULT_ENV,
  currentDeployment,
  envChanged,
  envId,
  ensureEnvBlock,
  hasBox,
  isAutomation,
  isChecked,
  parseEnvBlock,
  setBox,
  setEnvStatus,
  statusLines,
  updateBody,
  validateEnv
};
