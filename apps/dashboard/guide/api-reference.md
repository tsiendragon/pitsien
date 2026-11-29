# Pi Dashboard — API Reference

> **Server:** Express + WebSocket on port `PI_DASH_PORT` (default `7777`)
> **Auth:** None — the server binds to `0.0.0.0` with no authentication or special headers required.

---

## Table of Contents

- [REST API](#rest-api)
  - [Dashboard & System](#dashboard--system)
  - [Services](#services)
  - [Chat Slots](#chat-slots)
  - [Chat Messaging](#chat-messaging)
  - [Session History](#session-history)
  - [Notifications](#notifications)
  - [Models](#models)
  - [Skills](#skills)
  - [Pi Agent Files](#pi-agent-files)
  - [Pi Environment](#pi-environment)
  - [Memory](#memory)
  - [File I/O & Document Collaboration](#file-io--document-collaboration)
  - [File Comments](#file-comments)
  - [File Browser & Path Completion](#file-browser--path-completion)
  - [Workspaces](#workspaces)
  - [Package Management & Gallery](#package-management--gallery)
  - [pi-matrix (read-only)](#pi-matrix-read-only)
  - [Pi Settings](#pi-settings)
  - [Host Sessions (tmux)](#host-sessions-tmux)
  - [Slash Commands](#slash-commands)
  - [Stubs & Placeholders](#stubs--placeholders)
- [WebSocket API](#websocket-api)
  - [Connection](#connection)
  - [Client → Server Messages](#client--server-messages)
  - [Server → Client Messages](#server--client-messages)
  - [Streaming Lifecycle](#streaming-lifecycle)
- [Slot Lifecycle](#slot-lifecycle)
- [Streaming Protocol](#streaming-protocol)
- [PTY Terminal WebSocket](#pty-terminal-websocket)

---

## REST API

All endpoints accept/return JSON unless noted. Request bodies use `Content-Type: application/json` (limit: 50MB).

---

### Dashboard & System

#### `GET /api/status`

Dashboard status summary.

**Response:**
```json
{
  "version": "1.0.0",
  "uptime": 3600,
  "sessions": 3,
  "messages": 142,
  "tool_calls": 28,
  "provider": "pi"
}
```

#### `GET /api/system`

Host system information (CPU, memory, disk, network, process stats).

**Response:**
```json
{
  "hostname": "macbook.local",
  "os": "Darwin 24.1.0",
  "arch": "arm64",
  "cpu_count": 10,
  "cpu_pct": 12.5,
  "load_1m": "1.23",
  "load_5m": "1.45",
  "load_15m": "1.67",
  "mem_total_gb": "32.0",
  "mem_used_gb": "18.5",
  "mem_free_gb": "13.5",
  "disk_total_gb": 500,
  "disk_free_gb": 200,
  "ip": "192.168.1.100",
  "pid": 12345,
  "python": "—",
  "proc_mem_mb": "120.5",
  "proc_cpu_pct": null,
  "child_processes": "3",
  "thread_count": "12",
  "cwd": "/Users/you/pi-dashboard",
  "ollama_running": false,
  "net_rx_kbs": null,
  "net_tx_kbs": null
}
```

#### `POST /api/dashboard/restart`

请求由 systemd 托管的 Dashboard 优雅退出，由 unit 的 `Restart=always` 自动拉起更新后的进程。
需要 Live Pi 的浏览器认证 Cookie 和同源 `Origin`；手动 `./run.sh` 进程会返回 `409`，不会把服务留在离线状态。
成功返回 `202`，调用后 WebUI、手机和当前 API/WS 连接会短暂断开。

**Response:** `{ "ok": true, "restarting": true }`

---

### Services

Registry-backed service panel (`/services` page). The registry lives outside the repo, at `~/.pi/services.json`; see `guide/services.md` for the field table. Commands are never accepted from the request — only an `id`.

#### `GET /api/services`

Registry rows plus a live probe result for each. Does not require browser auth.

**Response:**
```json
{
  "services": [
    {
      "id": "presentation-center",
      "label": "Demo Console",
      "group": "本机",
      "canStart": true,
      "canStop": true,
      "logPath": "/tmp/pc.log",
      "status": { "id": "presentation-center", "status": "up", "httpStatus": 200, "latencyMs": 12, "checkedAt": "2026-10-26T12:00:00.000Z" }
    }
  ],
  "configPath": "/home/you/.pi/services.json",
  "seeded": false
}
```

`status` is `up` (probe matched `okStatus`, default 2xx/3xx; for an `exec` probe: exit code 0), `down` (failed request, unexpected code, or non-zero exit — `error` carries the reason, including the tail of the command's output), or `unknown` (no probe configured). `seeded: true` means the registry file was just created from built-in defaults.

#### `POST /api/services/:id/start` · `stop` · `restart`

Runs the registered command for that id. Detached spawn for `start`; `stop` prefers the registered `stop` command and falls back to signalling the pid listening on the probe port. **Requires browser auth** (Live Pi cookie); otherwise `401`, or `403` for a disallowed origin. Unknown id: `404`.

**Response:**
```json
{ "ok": true, "action": "start", "pid": 12345, "logPath": "~/.pi/logs/services/demo-monitor.log", "status": { "status": "up", "httpStatus": 200 } }
```

#### `GET /api/services/:id/logs?lines=120`

Tail of the registered log file (default 120 lines, max 400).

**Response:**
```json
{ "lines": ["..."], "truncated": true, "logPath": "/tmp/pc.log" }
```

---

### Chat Slots

Slots are named chat sessions, each backed by a `pi --mode rpc` child process. Processes are **lazily started** on first message (via `ensureRunning`).

#### `GET /api/chat/slots`

List all slots.

**Response:**
```json
[
  {
    "key": "chat-1-1713400000000",
    "title": "My Chat",
    "messages": 12,
    "running": true,
    "stopping": false,
    "pending_approval": false,
    "model": "anthropic/claude-opus-4-6-1m",
    "cwd": "/Users/you/project"
  }
]
```

#### `POST /api/chat/slots`

Create a new slot. Pi process is **not** started yet — deferred until first message.

**Request body:**
```json
{
  "name": "My Chat",          // optional, display title
  "agent": "default",         // optional, agent name
  "model": "anthropic/claude-opus-4-6-1m",  // optional, "provider/modelId"
  "cwd": "/Users/you/project"  // optional, working directory
}
```

**Response:**
```json
{
  "key": "chat-1-1713400000000",
  "title": "My Chat",
  "messages": 0,
  "running": false
}
```

#### `GET /api/chat/slots/:key`

Get slot detail with message history.

**Query params:**
- `limit` — max messages to return (default: 200)

**Response:**
```json
{
  "messages": [
    { "role": "user", "content": "Hello", "ts": "2026-04-17T10:00:00.000Z" },
    { "role": "assistant", "content": "Hi there!", "ts": "2026-04-17T10:00:01.000Z" },
    {
      "role": "tool", "content": "🔧 bash",
      "ts": "2026-04-17T10:00:02.000Z",
      "meta": {
        "toolName": "bash",
        "toolCallId": "tc_abc123",
        "args": "{\"command\": \"ls\"}",
        "result": "file1.txt\nfile2.txt",
        "isError": false
      }
    },
    { "role": "thinking", "content": "Let me analyze this...", "ts": "2026-04-17T10:00:03.000Z" }
  ],
  "running": true,
  "stopping": false,
  "pending_approval": false,
  "has_more": false,
  "total": 4,
  "model": "anthropic/claude-opus-4-6-1m",
  "cwd": "/Users/you/project",
  "contextUsage": { "tokens": 5000, "contextWindow": 200000, "percent": 2.5 }
}
```

**Message roles:** `user`, `assistant`, `tool`, `thinking`, `system`

#### `DELETE /api/chat/slots/:key`

Delete a slot and kill its pi process.

**Response:** `{ "ok": true }`

#### `POST /api/chat/slots/:key/stop`

Abort the currently running agent turn (sends `abort` RPC to pi).

**Response:** `{ "ok": true }`

#### `PATCH /api/chat/slots/:key/title`

Rename a slot.

**Request body:** `{ "title": "New Title" }`

**Response:** `{ "ok": true }`
- Broadcasts `slot_title` and `slots` over WebSocket.

#### `POST /api/chat/slots/:key/generate-title`

Auto-generate a title from the first user message (truncated to 60 chars).

**Response:** `{ "ok": true, "title": "Generated Title..." }`

#### `POST /api/chat/slots/:key/model`

Set the model for a slot. If the pi process is running, switches model via RPC.

**Request body:**
```json
{ "provider": "anthropic", "modelId": "claude-opus-4-6-1m" }
```

**Response:** `{ "ok": true }`

#### `POST /api/chat/slots/:key/thinking`

Set the thinking/reasoning level for a slot.

**Request body:** `{ "level": "high" }`

**Response:** `{ "ok": true }`

#### `POST /api/chat/slots/:key/cwd`

Set the working directory for a slot. If the process is running with no messages, restarts it.

**Request body:** `{ "cwd": "/Users/you/project" }`

**Response:** `{ "ok": true }`

#### `POST /api/chat/slots/:key/resume`

Resume a historical session into a new slot. Loads messages from the session JSONL file.

**Request body:**
```json
{
  "name": "Session Name",
  "title": "Session Title"
}
```

**Response:**
```json
{
  "ok": true,
  "key": "chat-2-1713400000000",
  "messages": [ ... ],
  "has_more": false,
  "total": 42
}
```

#### `GET /api/chat/slots/:key/tree`

Get the session tree structure (entries with parent/child relationships for fork visualization).

**Response:**
```json
{
  "entries": [
    {
      "id": "entry-abc",
      "parentId": "entry-xyz",
      "type": "message",
      "timestamp": "...",
      "role": "user",
      "text": "First 200 chars...",
      "fullText": "Full user message text",
      "tools": ["bash", "read"]
    }
  ],
  "leafId": "entry-abc"
}
```

Entry types: `message`, `branch_summary`, `compaction`, `model_change`, `custom_message`

#### `POST /api/chat/slots/:key/fork`

Fork from a specific entry in the session tree. Creates a **new slot** with the forked session.

**Request body:** `{ "entryId": "entry-abc" }`

**Response:**
```json
{
  "ok": true,
  "text": "Forked message text",
  "newSlotKey": "chat-3-1713400000000"
}
```

Or if cancelled: `{ "ok": false, "cancelled": true }`

#### `GET /api/chat/slots/:key/fork-messages`

Get the list of messages that can be forked from (user messages).

**Response:** Pi RPC response (passthrough).

---

### Chat Messaging

#### `POST /api/chat`

Send a message to a slot. Lazily starts the pi process if needed.

**Request body:**
```json
{
  "slot": "chat-1-1713400000000",
  "message": "Hello, help me with...",
  "images": [
    { "data": "<base64>", "mimeType": "image/png" }
  ]
}
```

- `images` is optional. Base64 images are saved to temp files and paths are appended to the message.
- The frontend adds the user message optimistically — the server does **not** broadcast it.
- Slash commands (e.g., `/compact`, `/new`, `/model`) are intercepted and mapped to RPC calls.

**Response:** `{ "ok": true }`

**Slash command → RPC mapping:**

| Slash Command | RPC Type | Notes |
|---|---|---|
| `/compact` | `compact` | Compact conversation context |
| `/new`, `/clear` | `new_session` | Start fresh session |
| `/fork` | `fork` | Fork from current point |
| `/export [path]` | `export_html` | Export session to HTML |
| `/name <text>` | `set_session_name` | Rename session |
| `/reload` | `reload` | Reload extensions/skills |
| `/session` | `get_session_stats` | Returns stats as message |
| `/copy` | `get_last_assistant_text` | Returns last text as message |
| `/usage` | `get_session_stats` | Returns usage stats |
| `/tools` | `get_commands` | Returns available commands |

#### `POST /api/chat/mode`

Approval mode control (stub). Always returns `{ "ok": true }`.

---

### Session History

#### `GET /api/sessions`

List recent pi sessions from `~/.pi/agent/sessions/`.

**Query params:**
- `limit` — max sessions (default: 30)

**Response:**
```json
{
  "sessions": [
    {
      "key": "2026-04-17T10-00-00-000Z",
      "title": "Session title or first user message",
      "project": "Users/sam/project",
      "created": "2026-04-17T10:00:00.000Z",
      "modified": "2026-04-17T11:30:00.000Z",
      "size": 45678
    }
  ],
  "has_more": false
}
```

#### `DELETE /api/sessions/:key`

Stub — returns `{ "ok": true }`.

#### `DELETE /api/sessions`

Stub — returns `{ "ok": true }`.

---

### Usage

#### `GET /api/usage`

Returns the Token Cost ledger report. Optional query parameters: `month=YYYY-MM` and `timezone=IANA timezone`.

#### `GET /api/usage/cache-hit`

Prompt-cache hit ratios for the Live Pi sidebar, streamed straight from the usage ledger (`PI_DASH_USAGE_DIR`) so it does not build the full `UsageReport` in memory.

Optional query parameters:

- `month=YYYY-MM` — the month reported in `monthHit` (defaults to the current month in the dashboard timezone). Anything else returns `400 invalid_usage_query`.
- `sessions=<id,id,…>` — return only these pi `sessionId` entries. Absent, empty, or malformed (over 200 ids, or an id longer than 200 chars) falls back to every session with a record in the last 30 days.

`global` and `monthHit` are always computed over the whole ledger; only the `sessions` map is trimmed. `partial: true` means the first background scan is still running — the numbers are real but incomplete. The sidebar displays only per-session latest and cumulative percentages; `global` and `monthHit` remain in the response for other views. `partial` does not affect sidebar display, but the client uses it to retry every 1.5 seconds up to 3 times before returning to 30-second polling.

```json
{
  "global": { "cacheReadTokens": 14777490649, "promptTokens": 16326000000, "hitPercent": 90.51, "turns": 324862 },
  "month": "2026-11",
  "monthHit": { "cacheReadTokens": 14771515229, "promptTokens": 15568000000, "hitPercent": 94.91, "turns": 74298 },
  "sessions": {
    "01a220af-e43b-70f5-bc65-8d569a4b410c": {
      "sessionId": "01a220af-e43b-70f5-bc65-8d569a4b410c",
      "latest": { "cacheReadTokens": 29400, "promptTokens": 29540, "hitPercent": 99.53, "turns": 1 },
      "cumulative": { "cacheReadTokens": 1155000, "promptTokens": 1200000, "hitPercent": 96.25, "turns": 93 },
      "lastAt": 1795850000000
    }
  },
  "generatedAt": 1795850000000,
  "partial": false,
  "scannedFiles": ["2026-08.jsonl", "2026-09.jsonl", "2026-10.jsonl", "2026-11.jsonl"]
}
```

Hit ratio is `cacheRead ÷ (input + cacheRead + cacheWrite)`; a scope with zero prompt tokens reports `hitPercent: null`, never `0`.

#### `GET /api/usage/limits`

Returns the latest Codex and Claude Code 5-hour / weekly usage windows. Provider statuses are `available`, `unavailable`, or `error`; absent windows are not inferred. The server caches this provider snapshot for five minutes. Values are utilization percentages and reset timestamps, not token ceilings.

```json
{
  "checkedAt": 1780000000000,
  "providers": [
    {
      "provider": "codex",
      "status": "available",
      "windows": [
        { "period": "five-hour", "usedPercent": 24, "resetsAt": 1780001000000, "durationMinutes": 300 },
        { "period": "weekly", "usedPercent": 63, "resetsAt": 1780600000000, "durationMinutes": 10080 }
      ]
    }
  ]
}
```

---

### Notifications

In-memory notification store (max 200, not persisted across restarts).

#### `GET /api/notifications`

**Response:**
```json
{
  "notifications": [
    {
      "kind": "input_needed",
      "title": "Done (120s)",
      "body": "My Chat",
      "ts": "2026-04-17T10:00:00.000Z",
      "acked": false,
      "slot": "chat-1-..."
    }
  ]
}
```

**Notification kinds:**
- `input_needed` — agent turn completed after >60 seconds
- `tool_done` — a non-bash tool took >60 seconds to complete

#### `POST /api/notifications/ack`

**Request body:** `{ "ts": "2026-04-17T10:00:00.000Z" }`

#### `POST /api/notifications/unack`

**Request body:** `{ "ts": "2026-04-17T10:00:00.000Z" }`

#### `POST /api/notifications/ack-all`

Mark all notifications as acknowledged.

#### `POST /api/notifications/clear`

Remove all notifications.

#### `DELETE /api/notifications`

Remove all notifications (alias).

All return `{ "ok": true }`.

---

### Models

#### `GET /api/models`

Get available models (cached for 5 minutes). Queries a running pi process via RPC, or starts a temporary one.

**Response:**
```json
{
  "models": [
    {
      "provider": "anthropic",
      "modelId": "claude-opus-4-6-1m",
      "displayName": "Claude Opus"
    }
  ]
}
```

---

### ASR context

### Compact Live detail

`GET /api/live-sessions/:processInstanceId?compact=1` and the Android WebSocket `/api/live-sessions/ws?compact=1` omit thinking prose and full tool arguments/outputs, while retaining final prose, tool identity/status and `piOmitted` markers. Request the same endpoints without `compact` to switch to full data. This is a session-level on-demand switch; Web clients continue to use full data.

The Android voice client may send a text frame before audio:

```json
{ "type": "context", "text": "技术词：API, session, WebSocket; 最近对话…" }
```

The bridge stores it only for the current WebSocket session and sends it to Qwen as `session.input_audio_transcription.corpus.text`; it is not part of the URL. Maximum retained context is 4,000 characters. The frame is optional and ignored by older bridges.

### Providers & models

#### `GET /api/model-config/providers`

Lists providers from `<agent dir>/models.json`, their model definitions, whether a key/auth is configured, and never returns the key itself. Providers that exist only in pi's `auth.json` are shown read-only with `piAuth: true`.

#### `PUT /api/model-config/providers/:id`

Create or update one provider and its model list. Requires Live browser auth. API Key is optional on update; leaving it blank preserves the existing key. Writes are backed up and atomic; new model names are appended to a non-empty `enabledModels` allowlist. Response: `{ provider, allowlistChanged, requiresSessionRestart }`.

**Body:**
```json
{
  "api": "openai-completions",
  "baseUrl": "https://api.example.com/v1",
  "apiKey": "sk-…",
  "models": [{ "id": "my-model", "name": "My Model", "contextWindow": 32000, "maxTokens": 4096, "reasoning": true, "input": ["text", "image"] }]
}
```

Credentials written by this route live in `models.json` (mode 0600); subscription/OAuth credentials are never edited here.

### Skills

#### `GET /api/skills`

List installed pi skills. Without `cwd` this reads only `~/.pi/agent/skills/`; with `?cwd=/absolute/project` it uses pi's loader to include project `.pi/skills` and `.agents/skills` as well.

**Query params:** `cwd` — optional absolute working directory.

**Response:**
```json
[
  { "name": "gmail", "description": "Read, search, send Gmail..." }
]
```

#### `GET /api/skills/:name/files`

List all files in a skill directory (recursive).

**Response:**
```json
{ "name": "gmail", "files": ["SKILL.md", "lib/helper.js"] }
```

#### `GET /api/skills/:name/file`

Read a file from a skill directory.

**Query params:** `path` — relative path within the skill dir (no `..` allowed)

**Response:** `{ "content": "file contents..." }`

#### `PUT /api/skills/:name/file`

Write a file in a skill directory.

**Request body:**
```json
{ "path": "SKILL.md", "content": "# My Skill\n..." }
```

#### `POST /api/asr/polish`

Optional post-ASR cleanup. The Android client sends a final transcript and a deliberately small context window; the server tries DeepSeek V4.1 Flash, then Claude Haiku 5.5 (when `ANTHROPIC_API_KEY` is configured), then GPT-6 Luna through the OpenAI Codex subscription login, and returns cleaned text. Requests with slash commands bypass the model. Secrets, audio, full history and tool output are not accepted.

**Request body:**
```json
{
  "text": "帮我 check 这个 a p i",
  "context": {
    "title": "修复登录",
    "cwd": "/work/app",
    "draft": "先看 README",
    "recent": [{ "role": "user", "text": "登录在哪里？" }]
  }
}
```

**Response:** `{ "text": "帮我检查这个 API", "polished": true, "model": "deepseek-v4.1-flash-1017", "fallback": false }`

**Response:** `{ "ok": true }`

---

### Pi Agent Files

Browse/read/write files under `~/.pi/agent/` (covers skills, extensions, prompts, AGENTS.md, settings.json).

#### `GET /api/pi/files`

List directory contents.

**Query params:** `dir` — subdirectory path (default: root of `~/.pi/agent/`)

**Response:**
```json
{
  "dir": "extensions",
  "entries": [
    { "name": "auto-session-name.ts", "isDir": false },
    { "name": "skills", "isDir": true }
  ]
}
```

Excludes: `.` files, `node_modules`, `sessions`, `sessions-archive`.

#### `GET /api/pi/file`

Read a file.

**Query params:** `path` — relative to `~/.pi/agent/` (no `..` allowed)

**Response:** `{ "content": "..." }`

#### `PUT /api/pi/file`

Write a file.

**Request body:** `{ "path": "extensions/my-ext.ts", "content": "..." }`

**Response:** `{ "ok": true }`

---

### Pi Environment

#### `GET /api/pi/extensions`

List installed extensions from `~/.pi/agent/extensions/`.

**Response:**
```json
[
  { "name": "auto-session-name", "file": "auto-session-name.ts", "description": "..." }
]
```

#### `GET /api/pi/vault`

Obsidian vault statistics.

**Response:**
```json
{
  "dailyNotes": 150,
  "taskNotes": 42,
  "meetingNotes": 8,
  "persons": 5,
  "recentDaily": "2026-04-17"
}
```

#### `GET /api/pi/vault/daily`

List recent daily notes.

**Query params:** `limit` (default: 7)

**Response:**
```json
[
  { "date": "2026-04-17", "size": 1234 }
]
```

#### `GET /api/pi/vault/daily/:date`

Read a specific daily note.

**Response:** `{ "date": "2026-04-17", "content": "# April 17..." }`

#### `GET /api/pi/crontab`

Parse user's crontab.

**Response:**
```json
[
  { "schedule": "0 5 * * *", "command": "pi run ...", "raw": "0 5 * * * pi run ..." }
]
```

#### `GET /api/pi/memory`

Combined memory view (stats, facts, lessons).

**Response:**
```json
{
  "stats": { "facts": 50, "lessons": 20, "events": 100, "episodic": 30 },
  "facts": [{ "key": "pref.editor", "value": "vim", "confidence": 1.0, "source": "user", "updated_at": "..." }],
  "lessons": [{ "id": 1, "rule": "Always use...", "category": "general", "negative": false, "created_at": "..." }]
}
```

#### `GET /api/crons`

Alias for `/api/pi/crontab`.

#### `GET /api/lessons`

List lessons from memory DB.

#### `GET /api/hooks`

Stub — returns `[]`.

---

### Memory

Memory is owned by the `pi-tsien-memory` Pi extension: it writes `memory.db` under `PI_TSIEN_MEMORY_DIR` (default `~/.pi/tsien-memory`). The dashboard opens that database **read-only** — it never writes to it — and every endpoint below requires the Live Session browser auth (missing auth answers `authentication_required`). All five endpoints return whatever they can read even when the database is absent: `overview` reports `available: false` with a hint, the list endpoints return empty arrays.

#### `GET /api/memory/overview`

**Response:**

```json
{
  "available": true,
  "databasePath": "~/.pi/tsien-memory/memory.db",
  "counts": { "active": 12, "candidate": 3, "stale": 0, "superseded": 1, "rejected": 2, "forgotten": 0, "total": 18 },
  "review": { "total": 3, "conflicts": 1, "unverified": 1, "scopeEscalation": 1 },
  "usage": { "recallRuns": 40, "recallCandidates": 120, "contextInjected": 90, "verified": 6, "corrected": 1, "lastActivityAt": 1790000000000 },
  "health": { "pendingIndexJobs": 0, "failedIndexJobs": 0, "lastEventAt": 1790000000000 },
  "selfManagement": { "autoAccepted": 4, "agentCreated": 9, "userDecided": 5, "rejectedByAgent": 2 },
  "updatedAt": 1790000000123
}
```

`hint` is present when `available` is `false` (no database yet, unreadable file, or an unrecognized schema). `updatedAt` is the database file mtime.

#### `GET /api/memory/items`

**Query params:** `status` (`active` | `candidate` | `stale` | `superseded` | `rejected` | `forgotten`, anything else is ignored), `search` (substring match on content), `limit` (default `50`, clamped to `200`)

**Response:** `{ "items": [...] }` — each item carries `id`, `kind`, `status`, `scopeType`, `scopeKey`, `content`, `confidence`, `version`, `observedCount`, `verifiedCount`, `appliedCount`, `correctedCount`, `createdAt`, `updatedAt`, `conflicts`, and an optional `source` block (`authority`, `verified`, `sourceType`, `sourceUri`).

#### `GET /api/memory/changes`

**Query params:** `limit` (default `40`, clamped to `200`)

**Response:** `{ "changes": [{ "id", "memoryId", "eventType", "fromStatus?", "toStatus?", "actor", "reasonCode", "createdAt", "contentPreview" }] }` — newest first; `contentPreview` is the current revision text cut to 200 characters.

#### `GET /api/memory/review`

**Query params:** `limit` (default `30`, clamped to `200`)

**Response:** `{ "items": [...] }` — candidates only, ranked conflicts first, then unverified source, then global scope, then the rest; newest first inside each group.

#### `GET /api/memory/usage`

**Query params:** `days` (default `7`)

**Response:** `{ "windowDays": 7, "recallRuns": 40, "recallCandidates": 120, "contextInjected": 90, "verified": 6, "corrected": 1, "averageLatencyMs": 18, "lastContextInjectionAt": 1790000000000, "topUsed": [{ "id", "content", "injected", "verified" }] }` — `topUsed` holds at most 10 memories.

#### Retired memory endpoints

`GET` / `PUT` / `POST` on `/api/memory/{preferences,projects,history,settings,stats,embedding-status,semantic,episodic}` answer **410** with `{ "error": "memory_endpoint_retired", "hint": "..." }`. These used to return stubs — the write variants answered `{ "ok": true }` without storing anything — so a 200 there never meant the change happened. Use the extension's `/memory` command and `memory_*` tools to change memory.

---

### File I/O & Document Collaboration

Server tracks file versions in memory (max 50 per file) and suppresses self-write notifications (500ms window).

#### `GET /api/file-read`

Read any file from disk.

**Query params:** `path` — absolute or `~/` prefixed path

**Response:** `text/plain` body with file content.

#### `POST /api/file-write`

Write a file (creates parent dirs). Tracks version.

**Request body:**
```json
{ "path": "~/project/file.txt", "content": "Hello" }
```

**Response:** `{ "ok": true, "version": 3 }`

#### `POST /api/save-image`

Save a base64-encoded image to disk.

**Request body:**
```json
{
  "data": "<base64>",
  "mimeType": "image/png",
  "path": "~/images/screenshot.png"
}
```

**Response:** `{ "ok": true, "path": "/Users/you/images/screenshot.png" }`

#### `GET /api/file-versions`

List saved versions for a file.

**Query params:** `path`

**Response:**
```json
{
  "versions": [
    { "version": 1, "timestamp": "2026-04-17T10:00:00.000Z", "size": 1234 }
  ]
}
```

#### `GET /api/file-version`

Read a specific version of a file.

**Query params:** `path`, `version`

**Response:** `text/plain` body with version content.

#### `GET /api/local-file`

Serve any local file (images from tool results, etc.) for rendering in the frontend.

**Query params:** `path` — absolute, `~/`, or relative path

**Response:** The file content with appropriate MIME type (via `res.sendFile`).

---

### File Comments

Sidecar-based commenting system. Comments stored as `.<filename>.comments.json` alongside the original file.

#### `GET /api/file-comments`

**Query params:** `path`

**Response:** `{ "comments": [...] }`

#### `POST /api/file-comments`

**Request body:**
```json
{
  "path": "~/project/file.txt",
  "comments": [
    { "line": 10, "text": "This needs refactoring", "author": "sam", "ts": "..." }
  ]
}
```

**Response:** `{ "ok": true }`

---

### File Browser & Path Completion

#### `GET /api/browse`

Browse directory contents (for CWD picker / file tree).

**Query params:**
- `path` — directory to browse (default: `$HOME`)
- `hidden` — `"true"` to show hidden files
- `files` — `"true"` to include files (default: directories only)

**Response:**
```json
{
  "path": "/Users/you",
  "parent": "/Users",
  "entries": [
    { "name": "project", "path": "/Users/you/project", "isDir": true },
    { "name": "file.txt", "path": "/Users/you/file.txt", "isDir": false }
  ]
}
```

#### `GET /api/path-complete`

Autocomplete a partial file/directory path.

**Query params:** `input` — partial path (supports `~`)

**Response:**
```json
{
  "dir": "/Users/you",
  "prefix": "pro",
  "entries": [
    { "name": "project", "path": "/Users/you/project", "isDir": true }
  ]
}
```

Max 30 entries returned.

---

### Workspaces

#### `GET /api/workspaces`

List workspace directories.

**Response:**
```json
{
  "workspaces": [
    { "name": "~", "path": "/Users/you" },
    { "name": "pi-dashboard", "path": "/Users/you/pi-dashboard" }
  ]
}
```

Also includes entries from `$WORKSPACE_DIR` if set.

---

### Package Management & Gallery

#### `POST /api/pi/packages/install`

Install a pi package (runs `pi install <source>`).

**Request body:** `{ "source": "npm-package-name" }`

**Response:** `{ "ok": true, "output": "..." }`

#### `POST /api/pi/packages/remove`

Remove a pi package (runs `pi remove <source>`).

**Request body:** `{ "source": "npm-package-name" }`

**Response:** `{ "ok": true, "output": "..." }`

#### `GET /api/pi/gallery`

Search npm registry for pi packages (keyword: `pi-package`).

**Response:**
```json
{
  "packages": [
    {
      "name": "@example/pi-ext",
      "description": "A pi extension",
      "version": "1.0.0",
      "author": "author",
      "date": "2026-04-01",
      "links": {}
    }
  ]
}
```

---

### pi-matrix (read-only)

Read-only proof views for [pi-matrix](https://github.com/tsiendragon/pi-matrix). The Python kernel computes all proof
status. The routes never append ledger events or start certificate/audit runs. The CLI may create or acquire a project
transaction lock file; these views do not guarantee compatibility with read-only mounts.

All five routes require the existing Live Pi browser authentication and use `Cache-Control: private, no-store`.
`slot` and `path` are alternative selectors (`slot` wins). Both resolve to a canonical proof project and enforce the same
[configured roots](config.md) (see §4.7). A slot cannot grant access to a new root. The service
runs only its own configured or globally installed kernel, never a checkout selected by the project. A new kernel read
has a timeout (status/log/solver 15 s, doctor 30 s, board 5 s per project); same-version status calls can share an
in-flight read. A process-wide limit applies across all five routes.

#### `GET /api/pimatrix/status`

**Query:** `slot=<slotKey>` or `path=<dir>`; optional `refresh=1` to bypass the 4 s cache.

**Response:**
```json
{
  "ok": true,
  "status": {
    "project": "pimatrix-cqc-2x3",
    "ledger": { "events": 36, "head": "sha256:…", "chain_ok": true },
    "review_rule": { "passes_required": 3, "families_required": 2 },
    "targets": [{ "id": "T", "status": "open", "tier": "conjecture", "aligned": false, "statement": "…" }],
    "claims": [],
    "low_yield": { "flag": false, "events_since_progress": 5, "window": 12 },
    "warnings": ["target T: statement alignment not confirmed …"]
  },
  "meta": { "root": "/home/you/repos/pimatrix-…", "readAt": "…", "elapsedMs": 86, "ledgerStamp": "…", "stale": false, "busy": false }
}
```

When the kernel is busy (a long `certify`/`audit` holds the ledger transaction lock), the last cached value is returned
with `meta.stale=true` and `meta.busy=true`; if there is no cached value the route returns **503** with
`code: "kernel_busy"`. A saturated kernel process pool has the same behavior. If the ledger changes during a status
read, the response is marked stale and is not stored as a fresh snapshot.

#### `GET /api/pimatrix/log`

**Query:** `slot` or `path`; optional `last` (1–200, default 50).

Projects the ledger to `{seq, ts, type, claim?, route?, verdict?, adapter?, outcome?, model?, family?, summary, detail?}`.
Large `findings`/`statement`/`quote` fields are already trimmed by `pimatrix log`.

#### `GET /api/pimatrix/solver`

**Query:** `slot` or `path`, plus `run=<solver-run-id>`.

Returns a trimmed `pimatrix solve-run show` record (phase, stop reason, budget/used counters, operation count,
remaining obligations, certificate verdict). The candidate source is intentionally omitted. An unknown run id is a 404
(`solver_run_not_found`); a timeout or missing runtime is a 503 (`kernel_busy`/`kernel_unavailable`).

#### `GET /api/pimatrix/projects`

Scans `pimatrix.roots` from `~/.pi/dashboard.json` and `PIMATRIX_PROJECT_ROOTS`. If neither configures roots, falls back
to registered `repos` and `liveSessions.repoRoots`. A root may be a proof project or a directory whose immediate children
are proof projects. Symlinked child directories are not scanned; their real projects can be configured explicitly.
Returns compact summaries plus `kernel` (`packageRoot`, `python`) and the scanned `roots`. `refresh=1` skips completed
status cache entries.

#### `GET /api/pimatrix/doctor`

Runs `pimatrix doctor` and returns its JSON plus `kernel` and `meta` (read time, elapsed). A capability failure (missing
Lean/mathlib/sympy) is a successful diagnostic response with `doctor.ok=false`; only a timeout or missing runtime is a
503 (also returned when the process pool is saturated). Successful reports are cached for 60 s; `refresh=1` bypasses
completed results. `doctor.ok` covers the Python core only — Lean/mathlib/provider-role status
is under `doctor.capabilities`.

**Errors:** `{ "ok": false, "error": "…", "code": "not_a_pimatrix_project" | "path_not_found" | "kernel_busy" | … }`.
An unauthenticated same-origin request returns **401**; a rejected origin or a project outside the configured roots
returns **403** (`project_not_allowed` for the project check).

---

### Pi Settings

#### `GET /api/pi/settings`

Read `~/.pi/agent/settings.json`.

**Response:** The settings JSON object.

#### `PUT /api/pi/settings`

Write `~/.pi/agent/settings.json`.

**Request body:** The full settings object.

**Response:** `{ "ok": true }`

---

### Host Sessions (tmux)

#### `GET /api/host-sessions`

Scan tmux for running pi processes (excludes the `pi-dash` session itself).

**Response:**
```json
{
  "sessions": [
    {
      "tmuxSession": "main",
      "tmuxWindow": 0,
      "tmuxPane": 0,
      "pid": 12345,
      "cwd": "/Users/you/project",
      "windowName": "pi",
      "size": "120x30",
      "model": "claude-opus-4-6-1m",
      "contextPct": "45%",
      "uptime": "2h30m",
      "lastOutput": "Last line of output...",
      "attachCmd": "tmux attach -t main",
      "sessionFile": "/Users/you/.pi/agent/sessions/--Users-sam-project--/2026-04-17.jsonl"
    }
  ]
}
```

---

### Slash Commands

#### `GET /api/slash-commands`

Get available slash commands. First attempts RPC to a running pi process, then falls back to file scanning.

**Response:**
```json
[
  { "name": "/compact", "description": "Compact conversation to free context", "source": "builtin" },
  { "name": "/gmail", "description": "Read, search, send Gmail...", "source": "skill" },
  { "name": "/custom-cmd", "description": "From extension", "source": "extension" }
]
```

**Sources:** `builtin`, `extension`, `skill`

**Builtin commands:** `/clear`, `/compact`, `/model`, `/export`, `/copy`, `/name`, `/session`, `/fork`, `/new`, `/reload`, `/tools`, `/mcp`, `/usage`

---

### Stubs & Placeholders

These endpoints exist for frontend compatibility but return minimal/empty data:

| Endpoint | Response |
|---|---|
| `GET /api/agent/config` | `{}` |
| `PUT /api/agent/config` | `{ "ok": true }` |
| `GET /api/config/default-agent` | `{ "agent": "default" }` |
| `PUT /api/config/default-agent` | `{ "ok": true }` |
| `GET /api/agents/installed` | `[]` |
| `GET /api/mcp` | `[]` |
| `GET /api/mcp/active` | `[]` |
| `GET /api/mcp/probe` | `{ "results": {} }` |
| `POST /api/mcp/probe` | `{ "results": {} }` |
| `GET /api/taskrunner` | `{ "tasks": [] }` |
| `GET /api/logs/level` | `{ "level": "info" }` |
| `POST /api/logs/level` | `{ "ok": true }` |
| `GET /api/update/check` | `{ "available": false }` |
| `GET /api/changelog` | `{ "content": "" }` |
| `GET /api/sessions/context` | `{}` |
| `GET /api/sessions/usage` | `{}` |
| `GET /api/spawn` | `[]` |
| `GET /api/approvals` | `[]` |
| `GET /api/aim/mcp` | `[]` |
| `GET /api/aim/skills` | `[]` |
| `GET /api/aim/agents` | `[]` |
| `GET /api/aim/mcp/registry` | `[]` |

#### `POST /api/sessions/restart`

Gracefully restart the server: persists slot state, shuts down all pi processes and PTY shells, then exits (relies on external process manager to restart).

**Response:** `{ "ok": true }` (then server exits after 500ms)

---

## WebSocket API

### Connection

Connect to `ws://<host>:7777/api/ws`.

On connection, the server immediately sends:
1. `dashboard` — current dashboard status
2. `slots` — current slot list

The server also pushes `dashboard` status every **5 seconds** automatically.

### Client → Server Messages

All messages are JSON: `{ "type": "...", ... }`

#### `subscribe_logs`

Start receiving `log` messages from pi stderr.

```json
{ "type": "subscribe_logs" }
```

#### `unsubscribe_logs`

Stop receiving log messages.

```json
{ "type": "unsubscribe_logs" }
```

#### `watch_file`

Subscribe to file change notifications (uses `fs.watch`). Multiple clients can watch the same file.

```json
{ "type": "watch_file", "path": "/absolute/path/to/file.txt" }
```

#### `unwatch_file`

Stop watching a file.

```json
{ "type": "unwatch_file", "path": "/absolute/path/to/file.txt" }
```

---

### Server → Client Messages

All messages are JSON: `{ "type": "...", "data": { ... } }`

#### `dashboard`

Periodic dashboard status (every 5 seconds + on connect).

```json
{
  "type": "dashboard",
  "data": {
    "version": "1.0.0",
    "uptime": 3600,
    "sessions": 3,
    "messages": 142,
    "tool_calls": 28,
    "provider": "pi"
  }
}
```

#### `slots`

Full slot list. Sent on connect and whenever slots change (create, delete, agent start/end).

```json
{
  "type": "slots",
  "data": [
    {
      "key": "chat-1-...",
      "title": "My Chat",
      "messages": 12,
      "running": true,
      "stopping": false,
      "pending_approval": false,
      "model": "anthropic/claude-opus-4-6-1m",
      "cwd": "/Users/you/project"
    }
  ]
}
```

#### `chat_chunk`

Streaming text delta from the assistant. Sent for each `text_delta` in the RPC stream.

```json
{
  "type": "chat_chunk",
  "data": {
    "slot": "chat-1-...",
    "content": "partial text...",
    "seq": 42
  }
}
```

`seq` is a **global monotonic counter** across all slots — use it to detect ordering/drops.

#### `chat_done`

Agent turn completed (or pi process exited).

```json
{
  "type": "chat_done",
  "data": { "slot": "chat-1-..." }
}
```

#### `chat_message`

Complete message ready to display (used for thinking blocks, slash command results, custom messages).

```json
{
  "type": "chat_message",
  "data": {
    "slot": "chat-1-...",
    "role": "thinking",
    "content": "Let me think about this...",
    "ts": "2026-04-17T10:00:00.000Z",
    "meta": { "customType": "meeting-transcript" }
  }
}
```

Roles: `thinking`, `assistant`, `system`

#### `tool_call`

Tool execution started.

```json
{
  "type": "tool_call",
  "data": {
    "slot": "chat-1-...",
    "tool": "bash",
    "id": "tc_abc123",
    "args": { "command": "ls -la" }
  }
}
```

#### `tool_result`

Tool execution completed.

```json
{
  "type": "tool_result",
  "data": {
    "slot": "chat-1-...",
    "tool": "bash",
    "id": "tc_abc123",
    "result": "file1.txt\nfile2.txt\n...",
    "isError": false
  }
}
```

Result text is capped at **5000 characters** for WebSocket transport.

#### `slot_title`

Slot title changed (manual rename or auto-generated by extension).

```json
{
  "type": "slot_title",
  "data": { "key": "chat-1-...", "title": "New Title" }
}
```

#### `context_usage`

Context window usage update (sent after each agent turn).

```json
{
  "type": "context_usage",
  "data": {
    "slot": "chat-1-...",
    "tokens": 5000,
    "contextWindow": 200000,
    "percent": 2.5
  }
}
```

#### `notification`

New notification (long tool completion, agent done after >60s).

```json
{
  "type": "notification",
  "data": {
    "kind": "input_needed",
    "title": "Done (120s)",
    "body": "My Chat",
    "ts": "2026-04-17T10:00:00.000Z",
    "acked": false,
    "slot": "chat-1-..."
  }
}
```

#### `extension_status`

Extension status bar update (ANSI codes stripped).

```json
{
  "type": "extension_status",
  "data": {
    "slot": "chat-1-...",
    "key": "statusKey",
    "text": "Processing..."
  }
}
```

#### `extension_widget`

Extension widget content update.

```json
{
  "type": "extension_widget",
  "data": {
    "slot": "chat-1-...",
    "key": "widgetKey",
    "lines": ["Line 1", "Line 2"]
  }
}
```

#### `log`

Pi process stderr output (only sent to clients that called `subscribe_logs`).

```json
{
  "type": "log",
  "data": { "level": "warn", "msg": "stderr text..." }
}
```

#### `file_changed`

External file modification detected (for clients watching the file).

```json
{
  "type": "file_changed",
  "data": {
    "path": "/absolute/path/to/file.txt",
    "content": "new file content...",
    "version": 5
  }
}
```

Self-writes (within 500ms of a `POST /api/file-write`) are suppressed.

#### `file_deleted`

Watched file was deleted or renamed.

```json
{
  "type": "file_deleted",
  "data": { "path": "/absolute/path/to/file.txt" }
}
```

---

## Slot Lifecycle

```
1. CREATE     POST /api/chat/slots  → slot created, pi process NOT started
                                      (allows setting CWD/model before first message)

2. CONFIGURE  POST /api/chat/slots/:key/cwd      → set working directory
              POST /api/chat/slots/:key/model    → set model
              POST /api/chat/slots/:key/thinking → set thinking level

3. SEND       POST /api/chat  { slot, message }  → ensureRunning() spawns pi process
              - pi starts with: pi --mode rpc [--session FILE] [--agent NAME] [--model PROVIDER/MODEL]
              - On first start, sends get_state RPC to confirm readiness
              - Wires slot events (streaming, tool calls, etc.) to WebSocket broadcast

4. STREAMING  Server receives RPC events from pi process:
              - agent_start    → marks slot as running
              - message_update → broadcasts chat_chunk (text deltas)
              - thinking_update → accumulates thinking text
              - tool_start     → broadcasts tool_call
              - tool_end       → broadcasts tool_result
              - agent_end      → broadcasts chat_done, replaces partial messages with final,
                                 fetches context_usage and session name

5. STOP       POST /api/chat/slots/:key/stop  → sends abort RPC to pi
              - Sets stopping flag, pi will emit agent_end

6. SWITCH     GET /api/chat/slots/:key  → load messages for a different slot
              - No process lifecycle change, just fetch stored messages

7. RESUME     POST /api/chat/slots/:key/resume
              - Reads historical session JSONL file
              - Creates NEW slot with loaded messages and sessionFile path
              - Pi process started on next message with --session flag

8. FORK       POST /api/chat/slots/:key/fork  { entryId }
              - Sends fork RPC to running pi process
              - Creates new slot with forked session
              - Original slot's pi process is killed (will restart on next message)

9. DELETE     DELETE /api/chat/slots/:key  → kills pi process, removes slot
```

**State persistence:** Slot state (messages, model, CWD, session file) is saved to `~/.pi/agent/pi-web-sessions.json` on every state change. On startup, saved slots are restored (without starting pi processes).

---

## Streaming Protocol

The streaming protocol bridges pi's RPC event stream to WebSocket clients:

### Text Streaming

```
Pi RPC: message_update { type: "text_delta", delta: "..." }
   ↓
Server: Appends to streamBuf, creates/updates partial message in pi.messages
   ↓
WebSocket: { type: "chat_chunk", data: { slot, content: "delta text", seq: N } }
```

- `seq` is a **global monotonically increasing counter** (shared across all slots)
- Partial messages are marked with `_partial: true` in `pi.messages`
- Persistence is throttled to every 2 seconds during streaming

### Thinking Blocks

```
Pi RPC: message_update { type: "thinking_delta", delta: "..." }
   ↓
Server: Accumulates in thinkingBuf, creates partial thinking message
   ↓
(On thinking_end event):
WebSocket: { type: "chat_message", data: { slot, role: "thinking", content: "full text" } }
```

### Tool Calls

```
Pi RPC: tool_execution_start { toolName, toolCallId, args }
   ↓
Server: Adds partial tool message to pi.messages, finalizes any partial text
   ↓
WebSocket: { type: "tool_call", data: { slot, tool, id, args } }

Pi RPC: tool_execution_end { toolName, toolCallId, result, isError }
   ↓
Server: Updates tool message with result, removes _partial flag
   ↓
WebSocket: { type: "tool_result", data: { slot, tool, id, result (≤5000 chars), isError } }
```

### Agent Turn Completion

```
Pi RPC: agent_end { messages: [...] }
   ↓
Server:
  1. Splices out all partial messages (from _streamIdx onward)
  2. Replaces with final messages from agent_end event (preserving interleaved order:
     thinking → toolCall → text → toolResult)
  3. Broadcasts chat_done
  4. Broadcasts updated slots
  5. Persists state
  6. Asynchronously fetches context_usage and session name
  7. If agent ran >60s, creates notification
```

### Custom Messages

```
Pi RPC: message_end { message: { role: "custom", customType: "...", content: "..." } }
   ↓
Server: Adds as system message with [customType] prefix
   ↓
WebSocket: { type: "chat_message", data: { slot, role: "system", content: "[type] text", meta } }
```

### Extension UI Events

Pi extensions can trigger UI interactions via RPC:

- **confirm** → auto-approved (sends `extension_ui_response { confirmed: true }`)
- **select** → auto-selects first option
- **setStatus** → broadcasts `extension_status` (ANSI stripped)
- **setWidget** → broadcasts `extension_widget`

---

## PTY Terminal WebSocket

> **Note:** Currently disabled in production (node-pty crashes under launchd). Connection attempts to `/api/terminal/ws` receive `503 Service Unavailable`.

When enabled:

**Connect:** `ws://<host>:7777/api/terminal/ws?cwd=/path&cols=120&rows=30`

**Client → Server:**
- Raw text: forwarded as keyboard input to the PTY shell
- JSON: `{ "type": "resize", "cols": 120, "rows": 30 }` — resize the terminal

**Server → Client:**
- Raw text: terminal output data

---

## Tasks

Task planning panel (`/tasks`). Facts come from pluggable providers — a read-only
"task journal" repo (auto-detected, e.g. my-task-journal) plus a built-in local source —
while the planning overlay (pin / priority / note / lane) is stored separately and
never writes back to the source.

| Method | Path | Description |
|---|---|---|
| GET | `/api/tasks` | `{ tasks, planning, providers, sessionRefs, warnings, lanes, defaultView }` |
| GET | `/api/tasks/providers` | Provider descriptors + availability |
| GET | `/api/tasks/:uid` | Single task fact |
| GET | `/api/tasks/planning` | Planning overlay + version |
| GET | `/api/tasks/history` | Daily count snapshots `{ points: [{ date, total, todo, doing, done, paused, archived }] }` (`?days=` 1–365, default 30) |
| PUT | `/api/tasks/planning` | Merge `{ patch: { <uid>: entry } }`; `409` on version conflict; non-plannable uids returned in `rejected` |
| POST | `/api/tasks` | Create a task in the writable local inbox (`{ title, description?, status?, path?, tags? }`) |
| PATCH | `/api/tasks/:uid` | Update a writable (local) task; `409 read_only_source` for journal tasks; local-only |
| DELETE | `/api/tasks/:uid` | Delete a local task |

Config: `~/.pi/dashboard.json` → `tasks` (see `docs/tasks-page-design.md`).
Planning overlay: `~/.pi/tasks/planning.json`. Local tasks: `~/.pi/tasks/tasks.json`.

---

## Environment Variables

| Variable | Default | Description |
|---|---|---|
| `PI_DASH_PORT` | `7777` | Server listen port |
| `WORKSPACE_DIR` | — | Additional workspace directory to scan |
| `PI_RUNTIME` | `dashboard` | Set in pi subprocess environment |
| `PI_TASK_JOURNAL_ROOT` | — | Overrides `tasks.journal.roots` (nothing is auto-detected by default) |

---

## Notes

- **No authentication** — designed for local/trusted network use only.
- **Slot state persistence** — `~/.pi/agent/pi-web-sessions.json` stores all slot data, auto-saved on changes.
- **Lazy process start** — pi processes only spawn when the first message is sent, allowing pre-configuration.
- **Version tracking** — file versions are in-memory only (max 50 per file), lost on server restart.
- **Self-write suppression** — file change notifications are suppressed for 500ms after a dashboard-initiated write.
- **Tool result cap** — tool results are truncated to 5000 chars for WebSocket/message storage.
- **Image handling** — base64 images from chat are saved to `$TMPDIR/pi-dashboard-images/` and referenced by path. Tool result images are also saved there and served via `/api/local-file`.
- **Notification threshold** — notifications are created when agent turns exceed 60 seconds or non-bash tools exceed 60 seconds.
