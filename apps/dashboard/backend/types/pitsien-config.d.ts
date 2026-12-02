/** Dashboard's consumed surface of the coding-agent unified config package. */
declare module '@earendil-works/pi-coding-agent/pitsien-config' {
  type ConfigRecord = Record<string, unknown>
  type SectionName = 'pi' | 'dashboard'
  interface Section { version: number, settings: ConfigRecord }
  export function resolvePitsienConfigPaths(options?: { configPath?: string }): { configPath: string, lockPath: string }
  export function readPitsienConfigSection(path: string, section: SectionName): Promise<Section | undefined>
  export function readPitsienConfigSectionSync(path: string, section: SectionName): Section | undefined
  export function updatePitsienConfigSection(
    section: SectionName,
    mutate: (current: ConfigRecord | undefined) => ConfigRecord | undefined | Promise<ConfigRecord | undefined>,
    options: { configPath: string, lockPath?: string, timeoutMs?: number, staleMs?: number, heartbeatMs?: number },
  ): Promise<Section | undefined>
  export function updatePitsienConfigSectionSync(
    path: string,
    section: SectionName,
    mutate: (current: ConfigRecord | undefined) => ConfigRecord | undefined,
  ): unknown
}
