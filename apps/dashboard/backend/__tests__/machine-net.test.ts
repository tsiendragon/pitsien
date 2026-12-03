import { describe, expect, it } from 'vitest'
import {
  calculateNetworkRates,
  parseNetstatIb,
  parseProcNetDev,
  selectMacPhysicalInterfaces,
  selectPhysicalInterfaces,
} from '../machine-net.js'

describe('parseProcNetDev', () => {
  it('still sums every non-loopback interface before host filtering', () => {
    const result = parseProcNetDev(`
Inter-|   Receive                                                |  Transmit
 face |bytes    packets errs drop fifo frame compressed multicast|bytes    packets errs drop fifo colls carrier compressed
    lo: 9999  99    0    0    0     0          0         0     9999  99    0    0    0     0       0          0
  eth0: 1000  10    0    0    0     0          0         0     2000  20    0    0    0     0       0          0
docker0:  300   3    0    0    0     0          0         0      400   4    0    0    0     0       0          0
tailscale0: 50  1    0    0    0     0          0         0       60   1    0    0    0     0       0          0
`)
    expect(result).toEqual({ rxTotalBytes: 1350, txTotalBytes: 2460 })
  })

  it('uses the fixed receive and transmit column offsets despite alignment', () => {
    const result = parseProcNetDev(`
    eth0: 100 1 2 3 4 5 6 7 200 8 9 10 11 12 13 14
veth123:   7 0 0 0 0 0 0 0 11 0 0 0 0 0 0 0
`)
    expect(result).toEqual({ rxTotalBytes: 107, txTotalBytes: 211 })
  })

  it('returns null without throwing for empty or malformed input', () => {
    for (const text of [
      '',
      'Inter-| Receive | Transmit\n face | bytes packets',
      'eth0: 100 0 0 0 0 0 0 0',
      'eth0: 100 0 0 0 0 0 0 0 nope 0 0 0 0 0 0 0',
      'not a proc net dev file',
    ]) {
      expect(() => parseProcNetDev(text)).not.toThrow()
      expect(parseProcNetDev(text)).toBeNull()
    }
  })
})

describe('selectPhysicalInterfaces', () => {
  it('keeps only interfaces with a device while retaining the original order', () => {
    const counters = [
      { name: 'enp1s0', rxBytes: 1000, txBytes: 2000 },
      { name: 'wg0', rxBytes: 800, txBytes: 900 },
      { name: 'docker0', rxBytes: 300, txBytes: 400 },
      { name: 'vethX', rxBytes: 200, txBytes: 100 },
      { name: 'br-8186ddf81708', rxBytes: 100, txBytes: 50 },
    ]
    expect(selectPhysicalInterfaces(counters, name => name === 'enp1s0'))
      .toEqual([{ name: 'enp1s0', rxBytes: 1000, txBytes: 2000 }])
  })

  it('falls back to all parsed non-loopback interfaces when none has a device', () => {
    const counters = [
      { name: 'eth0', rxBytes: 1000, txBytes: 2000 },
      { name: 'wg0', rxBytes: 800, txBytes: 900 },
    ]
    expect(selectPhysicalInterfaces(counters, () => false)).toEqual(counters)
  })
})

describe('selectMacPhysicalInterfaces', () => {
  it('excludes all known virtual prefixes without relying on interface numbers', () => {
    const counters = [
      ...['lo0', 'utun3', 'awdl0', 'llw0', 'gif0', 'stf0', 'bridge100', 'ap1', 'p2p0', 'anpi0', 'vmenet0']
        .map(name => ({ name, rxBytes: 10, txBytes: 20 })),
      { name: 'en0', rxBytes: 1000, txBytes: 2000 },
      { name: 'en1', rxBytes: 3000, txBytes: 4000 },
    ]
    expect(selectMacPhysicalInterfaces(counters)).toEqual([
      { name: 'en0', rxBytes: 1000, txBytes: 2000 },
      { name: 'en1', rxBytes: 3000, txBytes: 4000 },
    ])
  })
})

describe('parseNetstatIb', () => {
  it('deduplicates address rows and sums every non-loopback interface', () => {
    const result = parseNetstatIb(`
Name  Mtu   Network       Address            Ipkts Ierrs     Ibytes    Opkts Oerrs     Obytes  Coll
lo0   16384 <Link#1>                        1000    0      90000      1000    0      90000     0
lo0   16384 127           localhost         1000    -      90000      1000    -      90000     -
en0   1500  <Link#6>    aa:bb:cc:dd:ee:ff   100    0      10000      200    0      20000     0
en0   1500  192.168.1     machine           100    -      10000      200    -      20000     -
en0   1500  fe80::        machine           100    -      10000      200    -      20000     -
utun3 1380  <Link#15>                        10    0        300       20    0        400     0
`)
    // A row with an empty Address column is skipped; en0 is still deduplicated.
    expect(result).toEqual({ rxTotalBytes: 10000, txTotalBytes: 20000 })
  })

  it('uses a complete address row when an interface first row has no address', () => {
    const result = parseNetstatIb(`
Name  Mtu   Network       Address            Ipkts Ierrs     Ibytes    Opkts Oerrs     Obytes  Coll
utun3 1380  <Link#15>                        10    0        300       20    0        400     0
utun3 1380  fe80::        machine              10    -        300       20    -        400     -
en0   1500  192.168.1     machine             100    -      10000      200    -      20000     -
`)
    expect(result).toEqual({ rxTotalBytes: 10300, txTotalBytes: 20400 })
  })

  it('returns null without throwing for empty or malformed input', () => {
    for (const text of [
      '',
      'Name Mtu Network Address Ipkts Ierrs Opkts Oerrs Coll\nen0 1500 link 1 1 0 1 0 0',
      'Name Mtu Network Address Ipkts Ierrs Ibytes Opkts Oerrs Obytes Coll\nen0 1500 link 1 1 0 nope 1 0 100 0',
    ]) {
      expect(() => parseNetstatIb(text)).not.toThrow()
      expect(parseNetstatIb(text)).toBeNull()
    }
  })
})

describe('calculateNetworkRates', () => {
  it('returns null rates for a reset or wrapped counter', () => {
    const first = [{ name: 'eth0', rxBytes: 5000, txBytes: 1000 }]
    const second = [{ name: 'eth0', rxBytes: 100, txBytes: 1500 }]
    expect(calculateNetworkRates(first, second, 500)).toEqual({
      rxBytesPerSec: null,
      txBytesPerSec: null,
    })
  })

  it('returns null rates when the interface set changes', () => {
    const first = [{ name: 'eth0', rxBytes: 1000, txBytes: 2000 }]
    const second = [
      { name: 'eth0', rxBytes: 2000, txBytes: 3000 },
      { name: 'veth0', rxBytes: 100, txBytes: 100 },
    ]
    expect(calculateNetworkRates(first, second, 500)).toEqual({
      rxBytesPerSec: null,
      txBytesPerSec: null,
    })
  })

  it('sums interface deltas over the elapsed sample interval', () => {
    const first = [
      { name: 'eth0', rxBytes: 1000, txBytes: 2000 },
      { name: 'tailscale0', rxBytes: 500, txBytes: 100 },
    ]
    const second = [
      { name: 'eth0', rxBytes: 2000, txBytes: 2500 },
      { name: 'tailscale0', rxBytes: 1000, txBytes: 600 },
    ]
    expect(calculateNetworkRates(first, second, 500)).toEqual({
      rxBytesPerSec: 3000,
      txBytesPerSec: 2000,
    })
  })
})
