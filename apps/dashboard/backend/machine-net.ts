/**
 * Host network-interface byte counters and short-window throughput samples.
 *
 * Prefer physical interfaces so encapsulated VPN/container traffic is not
 * counted again on a virtual interface. Linux identifies physical interfaces
 * by `/sys/class/net/<if>/device`; macOS excludes known virtual-name prefixes.
 * If Linux exposes no physical interface (some containers/cloud hosts), retain
 * all non-loopback interfaces rather than report no traffic; this fallback can
 * double-count but is the only available measurement without adding topology
 * inference or another response field.
 *
 * The server takes both samples instead of making clients diff counters: mobile
 * polling can be paused or restarted, which does not provide a reliable interval.
 * A counter reset/wrap or an interface-set change makes the affected rate null,
 * never zero; current cumulative totals remain useful when they can be read.
 */
import { execFile } from 'node:child_process'
import { access, readFile } from 'node:fs/promises'
import { performance } from 'node:perf_hooks'
import { promisify } from 'node:util'

const execFileAsync = promisify(execFile)

export interface MachineNetTotals {
  rxTotalBytes: number
  txTotalBytes: number
}

export interface NetworkInterfaceCounters {
  name: string
  rxBytes: number
  txBytes: number
}

export interface NetworkRates {
  rxBytesPerSec: number | null
  txBytesPerSec: number | null
}

export interface MachineNet extends NetworkRates {
  sampledAt: number
  sampleMs: number
  rxTotalBytes: number | null
  txTotalBytes: number | null
}

/** Select physical interfaces, or all non-loopback interfaces when none qualify. */
export function selectPhysicalInterfaces(
  counters: readonly NetworkInterfaceCounters[],
  hasDevice: (name: string) => boolean,
): NetworkInterfaceCounters[] {
  const physical = counters.filter(counter => hasDevice(counter.name))
  return physical.length > 0 ? physical : [...counters]
}

/** Exclude macOS virtual interfaces whose traffic is also carried by a physical NIC. */
export function selectMacPhysicalInterfaces(
  counters: readonly NetworkInterfaceCounters[],
): NetworkInterfaceCounters[] {
  return counters.filter(counter => !isVirtualMacInterface(counter.name))
}

/** Sum non-loopback receive/transmit byte counters from Linux procfs text. */
export function parseProcNetDev(text: string): MachineNetTotals | null {
  const counters = parseProcNetDevInterfaces(text)
  return counters == null ? null : totalBytes(counters)
}

/** Sum each macOS interface once from netstat -ib text; malformed input returns null. */
export function parseNetstatIb(text: string): MachineNetTotals | null {
  const counters = parseNetstatIbInterfaces(text)
  return counters == null ? null : totalBytes(counters)
}

/** Diff matching interfaces; any backwards counter invalidates both rates. */
export function calculateNetworkRates(
  first: readonly NetworkInterfaceCounters[],
  second: readonly NetworkInterfaceCounters[],
  sampleMs: number,
): NetworkRates {
  const unavailable = { rxBytesPerSec: null, txBytesPerSec: null }
  if (sampleMs <= 0 || first.length !== second.length) return unavailable

  const firstByName = new Map(first.map(counter => [counter.name, counter]))
  let rxDelta = 0
  let txDelta = 0
  for (const current of second) {
    const previous = firstByName.get(current.name)
    if (previous == null || current.rxBytes < previous.rxBytes || current.txBytes < previous.txBytes) {
      return unavailable
    }
    rxDelta += current.rxBytes - previous.rxBytes
    txDelta += current.txBytes - previous.txBytes
  }
  return {
    rxBytesPerSec: (rxDelta * 1000) / sampleMs,
    txBytesPerSec: (txDelta * 1000) / sampleMs,
  }
}

/** Read two host snapshots and return totals plus throughput over the measured interval. */
export async function readMachineNet(sampleMs = 500): Promise<MachineNet> {
  if (process.platform !== 'linux' && process.platform !== 'darwin') {
    return {
      sampledAt: Date.now(),
      sampleMs,
      rxBytesPerSec: null,
      txBytesPerSec: null,
      rxTotalBytes: null,
      txTotalBytes: null,
    }
  }

  const startedAt = performance.now()
  const first = await readInterfaceCounters()
  if (sampleMs > 0) await new Promise(resolve => setTimeout(resolve, sampleMs))
  const second = await readInterfaceCounters()
  const elapsedMs = performance.now() - startedAt
  return {
    sampledAt: Date.now(),
    sampleMs: Math.round(elapsedMs),
    ...calculateNetworkRates(first, second, elapsedMs),
    ...totalBytes(second),
  }
}

function parseProcNetDevInterfaces(text: string): NetworkInterfaceCounters[] | null {
  const counters = new Map<string, NetworkInterfaceCounters>()
  for (const line of text.split(/\r?\n/)) {
    const colon = line.indexOf(':')
    if (colon < 0) continue
    const name = line.slice(0, colon).trim()
    const fields = line.slice(colon + 1).trim().split(/\s+/)
    if (!name || fields.length < 16) return null
    const rxBytes = byteCounter(fields[0])
    const txBytes = byteCounter(fields[8])
    if (rxBytes == null || txBytes == null || counters.has(name)) return null
    if (!isLoopback(name)) counters.set(name, { name, rxBytes, txBytes })
  }
  return counters.size > 0 ? [...counters.values()] : null
}

function parseNetstatIbInterfaces(text: string): NetworkInterfaceCounters[] | null {
  const counters = new Map<string, NetworkInterfaceCounters>()
  let nameColumn: number | null = null
  let columnCount = 0
  let rxColumn = -1
  let txColumn = -1

  for (const line of text.split(/\r?\n/)) {
    if (!line.trim()) continue
    const fields = line.trim().split(/\s+/)
    if (fields[0] === 'Name') {
      nameColumn = fields.indexOf('Name')
      columnCount = fields.length
      rxColumn = fields.indexOf('Ibytes')
      txColumn = fields.indexOf('Obytes')
      if (nameColumn < 0 || rxColumn < 0 || txColumn < 0) return null
      continue
    }
    if (nameColumn == null) continue
    const lastColumn = Math.max(nameColumn, rxColumn, txColumn)
    if (fields.length !== columnCount || fields.length <= lastColumn) continue
    const name = fields[nameColumn]
    const rxBytes = byteCounter(fields[rxColumn])
    const txBytes = byteCounter(fields[txColumn])
    // Rows without an address shift later columns left; do not guess their counters.
    if (!name || rxBytes == null || txBytes == null) continue
    // IPv4, IPv6 and link rows repeat one interface's cumulative counters.
    if (!isLoopback(name) && !counters.has(name)) {
      counters.set(name, { name, rxBytes, txBytes })
    }
  }
  return counters.size > 0 ? [...counters.values()] : null
}

function byteCounter(value: string): number | null {
  if (!/^\d+$/.test(value)) return null
  const counter = Number(value)
  return Number.isSafeInteger(counter) ? counter : null
}

function isLoopback(name: string): boolean {
  return name === 'lo' || /^lo\d+$/.test(name)
}

function isVirtualMacInterface(name: string): boolean {
  // Exclude VPN, peer-to-peer, tunnel, bridge and VM interfaces; en* and other
  // physical NICs remain. Otherwise encapsulated traffic is counted twice.
  // Prefixes cover lo0/utun*/awdl*/llw*/gif*/stf*/bridge*/ap*/p2p*/anpi*/vmenet*.
  return /^(?:lo|utun|awdl|llw|gif|stf|bridge|ap|p2p|anpi|vmenet)/.test(name)
}

function totalBytes(counters: readonly NetworkInterfaceCounters[]): MachineNetTotals {
  return counters.reduce<MachineNetTotals>((totals, counter) => ({
    rxTotalBytes: totals.rxTotalBytes + counter.rxBytes,
    txTotalBytes: totals.txTotalBytes + counter.txBytes,
  }), { rxTotalBytes: 0, txTotalBytes: 0 })
}

async function readInterfaceCounters(): Promise<NetworkInterfaceCounters[]> {
  if (process.platform === 'linux') {
    const counters = parseProcNetDevInterfaces(await readFile('/proc/net/dev', 'utf8'))
    if (counters == null) throw new Error('unable to parse /proc/net/dev')
    const physicalNames = new Set<string>()
    await Promise.all(counters.map(async counter => {
      if (await linuxInterfaceHasDevice(counter.name)) physicalNames.add(counter.name)
    }))
    return selectPhysicalInterfaces(counters, name => physicalNames.has(name))
  }

  const { stdout } = await execFileAsync('netstat', ['-ib'], {
    timeout: 2000,
    maxBuffer: 1024 * 1024,
    windowsHide: true,
  })
  const counters = parseNetstatIbInterfaces(stdout)
  if (counters == null) throw new Error('unable to parse netstat -ib output')
  return selectMacPhysicalInterfaces(counters)
}

async function linuxInterfaceHasDevice(name: string): Promise<boolean> {
  try {
    // Physical NICs (including virtio) have a device symlink; docker, veth,
    // bridges, WireGuard, Tailscale and tun interfaces do not.
    await access(`/sys/class/net/${name}/device`)
    return true
  } catch (error) {
    const code = (error as NodeJS.ErrnoException).code
    if (code === 'ENOENT') return false
    throw error
  }
}
