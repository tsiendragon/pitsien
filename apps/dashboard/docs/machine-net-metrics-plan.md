# 机器网卡吞吐（方案 A）

## 目标

Android「机器 / Dashboard」列表每行能看出这台机器当前的网卡收发速率，用来判断
「哪台机器传输量还很大」。

回答的是**机器自身网卡**的吞吐（可能是 pi-dashboard 的会话流，也可能是该机器上别的
进程），不是「手机和这台机器之间的链路速度」。链路 RTT / 客户端字节差分是方案 B，
不在本次范围。

## 现状

- `backend/machine-load.ts` 已提供 CPU / 负载 / 内存 / GPU / 磁盘，经
  `GET /api/system/load`（`backend/routes/system.ts`）给 Android 机器列表。
- Android 每 20s 轮询一次（`ui/sessions/MachinesScreen.kt` 的 `LaunchedEffect`），
  渲染在 `MachineLoadSummary()`。
- 网络指标完全没有：`rg -i 'latency|rtt|throughput|rxBytes'` 在 android 源码零命中。

不复用 `/api/system/load`：它含 100ms CPU 采样窗和可能 1.5s 的 `nvidia-smi`，
无法支撑 2s 级轮询。

## 契约（两侧按此实现，不各自发明）

### `GET /api/system/net`

服务端自己读累计值、自己差分，速率在服务端算好——不受手机进程暂停/后台限制影响。

```json
{
  "sampledAt": 1730000000000,
  "sampleMs": 500,
  "rxBytesPerSec": 12345.6,
  "txBytesPerSec": 6789.0,
  "rxTotalBytes": 123456789,
  "txTotalBytes": 9876543
}
```

- `rx*` = 机器接收（down），`tx*` = 机器发送（up），与网卡口径一致。
- 所有数值可为 `null`：平台不支持、读取失败、或两次采样间计数器回绕/重置
  （`null`，不要用 0 冒充）。累计 totals 的 `null` 与速率一样必须原样传到客户端。
- 失败：`500 { "error": "net_load_unavailable", "message": "无法读取网卡流量" }`，
  与 `/api/system/load` 的失败形状一致。
- `Cache-Control: no-store`。
- 鉴权：与 `/api/system/load` 保持一致（同一路由文件、同一处理方式），不自行加严或放宽。

### 实现约束

- 新文件 `backend/machine-net.ts`，一个概念一个文件；不要塞进 `machine-load.ts`。
- Linux：读 `/proc/net/dev`，解析时先取得所有非 loopback 接口，再在读取层按
  `/sys/class/net/<if>/device` 是否存在筛选**物理网卡**。enp1s0、wlo1 和云端
  virtio 的 eth0 都有 device；docker0/veth*/br-*/wg0/tailscale0/tun* 没有。
  VPN/容器封装流量最终也经过物理网卡，因此物理口径完整且不会重复计入。
- Linux 找不到任何物理网卡时（部分容器或特殊云主机），回退到全部非 loopback 接口，
  避免误报为零。此时仍可能重复计入，但不额外增加 JSON 字段；不推断网络拓扑。
- macOS：`netstat -ib` 解析并按接口去重（同一接口会有 IPv4/IPv6/link 多行），
  同样先得到所有非 loopback 接口，再在读取层按前缀排除 lo、utun、awdl、llw、gif、stf、bridge、ap、p2p、anpi、vmenet 虚拟
  接口，保留 en* 等物理网卡，避免 VPN、点对点、隧道、网桥和虚拟机流量重复计入。
  解析失败返回 `null`，不猜。
- Windows / 其他：返回 `null` 字段（`rxBytesPerSec` 等为 null），不编造。
- 解析函数做成纯函数（输入文本、输出计数），便于单测：
  `parseProcNetDev(text)`、`parseNetstatIb(text)`。
- 采样间隔参数化，默认 500ms；两次采样必须来自同一组接口集合，接口增删时速率退化为
  `null` 而累计值照常返回。
- 计数器回绕/重启（本次 < 上次）→ 速率为 `null`。

## Android

- `domain/model/MachineLoad.kt`：新增

  ```kotlin
  @Serializable
  data class MachineNet(
      val sampledAt: Long = 0,
      val sampleMs: Int = 0,
      val rxBytesPerSec: Double? = null,
      val txBytesPerSec: Double? = null,
      val rxTotalBytes: Long? = null,
      val txTotalBytes: Long? = null,
  )
  ```

- `data/remote/LiveSessionClient.kt`：`suspend fun machineNet(): MachineNet`，
  照 `machineLoad()`（第 209 行）的写法加。
- `data/repo/LivePiRepository.kt`：照 `_machineLoads` / `refreshMachineLoads()`
  （第 639 行起）加 `_machineNets` / `refreshMachineNets()`，同样并行、失败保留上次读数、
  清理已删除 backend 的条目。
- `ui/sessions/MachinesScreen.kt`：在 `MachineLoadSummary()` 之后加
  `MachineNetSummary()`，独立 2s 轮询 `LaunchedEffect`（离开屏幕即取消），不并入 20s 的负载循环。
  一行 `↓ 3.4 MB/s · ↑ 1.2 MB/s`；`>= 10 MB/s` 用 error tint（定义为常量并注释理由：
  持续 10 MB/s 对会话流来说已经异常，正常稳态是 KB 级）。
  两个方向都为 0 时显示「静默」。接口不可用时显示「网卡流量不可用」，不显示 0。
- 速率格式化加在 `MachinesScreen.kt` 底部现有的 `formatPercent/formatGb` 附近，
  沿用同一风格（`Format.kt` 里没有合适的现成函数就不硬塞过去）。

## 验收

后端：

- `cd apps/dashboard && npx tsc -p backend/tsconfig.json --noEmit` 无错误。
- `npx vitest run --config vitest.backend.config.js backend/__tests__/machine-net.test.ts`
  通过；覆盖：`/proc/net/dev` 解析（含 lo 排除、多接口求和、字段错位）、
  `netstat -ib` 去重、计数器回绕 → 速率 null、空/畸形输入 → null 不抛。
- 手工：`curl -s localhost:<port>/api/system/net` 返回契约字段；本机 `curl` 大文件时
  `rxBytesPerSec` 明显抬升，静默时趋于 0。

Android：

- `cd apps/dashboard/android && JAVA_HOME=$HOME/jdk-17.0.19+10 ./gradlew :app:compileDebugKotlin`
  通过。
- 若有既有单测覆盖 `refreshMachineLoads` 同类逻辑，补一个 `refreshMachineNets` 的用例。
- 不清空既有行为：机器列表原有 CPU/内存/GPU/磁盘与 20s 轮询保持不变。

## 不做

- 不做「一键测速」（需推大块数据，代价与副作用都大）。
- 不做客户端侧 RTT / 解压后字节差分（方案 B）。