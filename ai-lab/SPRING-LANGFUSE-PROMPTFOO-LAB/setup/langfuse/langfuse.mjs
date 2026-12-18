import { spawnSync } from 'node:child_process';
import { randomBytes, randomUUID } from 'node:crypto';
import { existsSync, linkSync, mkdirSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { homedir } from 'node:os';
import { join } from 'node:path';
import { setTimeout as delay } from 'node:timers/promises';
import { fileURLToPath } from 'node:url';
import { parseEnv } from 'node:util';

const project = 'spring-langfuse-promptfoo-tutorial';
const settingsDir = join(homedir(), '.' + project);
const settingsFile = join(settingsDir, 'langfuse.properties');
const composeFile = fileURLToPath(new URL('compose.yaml', import.meta.url));

function initSettings() {
  if (existsSync(settingsFile)) return;
  mkdirSync(settingsDir, { recursive: true, mode: 0o700 });
  const secret = () => randomBytes(32).toString('hex');
  const settings = {
    LANGFUSE_PORT: '3001',
    MINIO_PORT: '9091',
    LANGFUSE_USER_EMAIL: 'learner@tutorial.local',
    LANGFUSE_USER_PASSWORD: 'Tutorial1!' + secret(),
    LANGFUSE_PUBLIC_KEY: 'pk-lf-' + randomUUID(),
    LANGFUSE_SECRET_KEY: 'sk-lf-' + randomUUID(),
    POSTGRES_PASSWORD: secret(),
    CLICKHOUSE_PASSWORD: secret(),
    REDIS_PASSWORD: secret(),
    MINIO_PASSWORD: secret(),
    LANGFUSE_SALT: secret(),
    LANGFUSE_ENCRYPTION_KEY: secret(),
    NEXTAUTH_SECRET: secret(),
  };
  const contents = Object.entries(settings).map(([key, value]) => key + '=' + value).join('\n') + '\n';
  const temporary = join(settingsDir, randomUUID() + '.tmp');
  try {
    writeFileSync(temporary, contents, { flag: 'wx', mode: 0o600 });
    // Publish a complete file once, even if two checkouts start at the same time.
    try {
      linkSync(temporary, settingsFile);
    } catch (error) {
      if (error.code !== 'EEXIST') throw error;
    }
  } finally {
    rmSync(temporary, { force: true });
  }
}

function compose(args, settings) {
  const result = spawnSync('docker', [
    'compose', '--project-name', project, '--env-file', settingsFile, '-f', composeFile, ...args,
  ], { stdio: 'inherit', env: { ...process.env, ...settings } });
  if (result.error) throw result.error;
  if (result.status !== 0) throw new Error('Docker Compose failed. Check the message above and that Docker Desktop is running.');
}

async function waitForProject(settings) {
  const url = 'http://localhost:' + settings.LANGFUSE_PORT;
  const credentials = Buffer.from(settings.LANGFUSE_PUBLIC_KEY + ':' + settings.LANGFUSE_SECRET_KEY).toString('base64');
  const deadline = Date.now() + 600_000;
  console.log('Waiting for Langfuse to initialize the tutorial project at ' + url);
  let lastStatus = '';
  while (Date.now() < deadline) {
    try {
      const response = await fetch(url + '/api/public/projects', {
        headers: { Authorization: 'Basic ' + credentials },
        redirect: 'error',
        signal: AbortSignal.timeout(5000),
      });
      lastStatus = 'HTTP ' + response.status;
      if (response.ok && (await response.json()).data.some(item => item.id === project)) {
        console.log('Langfuse is ready at ' + url);
        return;
      }
    } catch (error) {
      lastStatus = error.message;
    }
    await delay(2000);
  }
  throw new Error('The tutorial project did not become ready (' + lastStatus + '). Check the Langfuse web and worker logs in Docker Desktop.');
}

async function main() {
  const action = process.argv[2] || 'up';
  if (!['init', 'up', 'status', 'stop'].includes(action) || process.argv.length > 3) {
    throw new Error('Usage: langfuse.cmd [init | up | status | stop]');
  }
  if (action === 'init' || action === 'up') {
    initSettings();
    console.log('Local sign-in details (LANGFUSE_USER_EMAIL and LANGFUSE_USER_PASSWORD) are in ' + settingsFile);
    if (action === 'init') return;
  }
  if (!existsSync(settingsFile)) throw new Error('Run langfuse.cmd to initialize this tutorial.');
  const settings = parseEnv(readFileSync(settingsFile, 'utf8'));
  if (action === 'up') {
    compose(['up', '-d', '--pull', 'missing'], settings);
    await waitForProject(settings);
  } else {
    compose([action === 'status' ? 'ps' : 'stop'], settings);
  }
}

try {
  await main();
} catch (error) {
  console.error(error.message);
  process.exitCode = 1;
}
