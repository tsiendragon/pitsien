/** Store the repository registry in Dashboard's configuration, with atomic unified mutations. */
import { getDashConfig, mutateDashConfig } from '../pi-env.js'
import { sanitizeEntries, type ConfigIo } from './store.js'

export const dashboardRepoConfigIo: ConfigIo = {
  load: () => sanitizeEntries(getDashConfig().repos),
  save: async entries => { await mutateDashConfig(current => ({ config: { ...current, repos: entries }, value: undefined })) },
  mutate: operation => mutateDashConfig(async current => {
    const mutation = await operation(sanitizeEntries(current.repos))
    return { config: { ...current, repos: mutation.entries }, value: mutation.value }
  }),
}
