import type WebSocket from 'ws'

export const perMessageDeflate = {
  // Skip small commands/notifications: framing and CPU can cost more than the savings.
  threshold: 1024,
  // Favor latency on the server's outbound JSON. RFC 7692 leaves inbound compression
  // up to the client; there is no server option to disable only that direction.
  zlibDeflateOptions: { level: 1 },
  // Keep context for successive versions of the same message by default. Leave
  // serverNoContextTakeover unset so clients can still request a context reset.
}

export function sendTextFrame(ws: WebSocket, text: string, bytes = Buffer.byteLength(text)): void {
  // ws only applies its own threshold when context takeover is disabled.
  ws.send(text, { compress: bytes >= perMessageDeflate.threshold })
}
