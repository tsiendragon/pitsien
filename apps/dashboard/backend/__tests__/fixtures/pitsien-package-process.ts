// Isolated package-command fixture: mutate fixture settings without installing a package.
import { appendFileSync, existsSync, readFileSync, writeFileSync } from 'node:fs'
import { join } from 'node:path'
import { updatePitsienConfigSection } from '../../../../../packages/coding-agent/src/core/pitsien-config/index.ts'

const [action, source] = process.argv.slice(2)
const configPath = process.env['PITSIEN_CONFIG_FILE']
const agentDir = process.env['PI_CODING_AGENT_DIR']
if ((action !== 'install' && action !== 'remove' && action !== 'update') || !source || !configPath || !agentDir) {
  throw new Error('package fixture arguments are incomplete')
}

const readyPath = process.env['PACKAGE_FIXTURE_READY']
const releasePath = process.env['PACKAGE_FIXTURE_RELEASE']
if (readyPath) writeFileSync(readyPath, `${process.pid}\n`)
if (process.env['PACKAGE_FIXTURE_LOG']) {
  appendFileSync(process.env['PACKAGE_FIXTURE_LOG'], `${action}:${source}:${process.pid}\n`)
}
while (releasePath && !existsSync(releasePath)) {
  await new Promise(resolve => setTimeout(resolve, 10))
}

if (process.env['PACKAGE_FIXTURE_LEGACY'] === '1') {
  const path = join(agentDir, 'settings.json')
  const current = existsSync(path) ? JSON.parse(readFileSync(path, 'utf8')) as Record<string, unknown> : {}
  writeFileSync(path, `${JSON.stringify({ ...current, packages: [...(current['packages'] as string[] ?? []), source] }, null, 2)}\n`)
} else {
  await updatePitsienConfigSection('pi', current => {
    if (current === undefined) throw new Error('unified Pi settings section is missing')
    const packages = current['packages']
    const entries = Array.isArray(packages) ? packages.filter((entry): entry is string => typeof entry === 'string') : []
    return {
      ...current,
      packages: action === 'remove' ? entries.filter(entry => entry !== source) : [...entries, source],
      packagePid: process.pid,
    }
  }, { configPath, timeoutMs: 15_000 })
}
process.stdout.write('fixture package completed\n')
