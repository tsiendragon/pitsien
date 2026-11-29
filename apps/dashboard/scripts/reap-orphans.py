#!/usr/bin/env python3
"""Manual backstop for subagent leftovers.

Two kinds of leak accumulate on a busy machine, and neither cleans itself up on
older builds:

1. **Idle subagent sessions.** A subagent `pi` child is kept alive after its job
   ends so the parent can follow up. Cancelling a job only marks it and
   interrupts the run, so the child stays idle forever, keeps its live-session
   row in the sidebar, and holds its memory. The dashboard now reclaims these on
   its own (`PI_SUBAGENT_IDLE_REAP_MS`, see guide/config.md); this script is the
   manual equivalent for machines where that reaper is off, and for a one-time
   cleanup after upgrading.
2. **Orphaned `dbus-daemon` processes.** Commands run inside a subagent shell can
   autolaunch a session bus. After the subagent exits, the daemon lives on with
   pid 1 as its parent. They are harmless but each one costs memory, and hundreds
   of them add up.

Read-only unless `--apply` is passed. `--apply` sends SIGTERM to the daemons it
verified as clientless, and asks the dashboard to close the idle subagent
sessions through the same endpoint the subagent strip's stop button uses.

Usage:
    python3 scripts/reap-orphans.py                 # dry run, both kinds
    python3 scripts/reap-orphans.py --apply         # actually clean both
    python3 scripts/reap-orphans.py --agents-only --apply
    python3 scripts/reap-orphans.py --dbus-only --apply --idle-minutes 60
"""

from __future__ import annotations

import argparse
import collections
import json
import os
import sys
import time
import urllib.error
import urllib.request

DASHBOARD = "http://127.0.0.1:7777"
TOKEN_PATH = os.path.expanduser("~/.pi/agent/run/pi-dashboard/live-control-token")
SUBAGENT_MARKER = "PI_SUBAGENT_WORKBENCH_CHILD=1"


def read_text(path: str) -> str:
    try:
        with open(path, "rb") as handle:
            return handle.read().decode("utf-8", "ignore")
    except OSError:
        return ""


# ---------------------------------------------------------------- subagent sessions


def dashboard_session(token: str) -> str:
    """Authenticate against the local dashboard and return a Cookie header value."""
    request = urllib.request.Request(
        f"{DASHBOARD}/api/live-sessions/auth",
        data=json.dumps({"token": token}).encode(),
        headers={"Content-Type": "application/json", "Origin": DASHBOARD},
        method="POST",
    )
    with urllib.request.urlopen(request, timeout=15) as response:
        cookie = response.headers.get("Set-Cookie") or ""
    if not cookie:
        raise RuntimeError("dashboard 未返回认证 cookie")
    return cookie.split(";")[0]


def live_sessions(cookie: str) -> list[dict]:
    request = urllib.request.Request(
        f"{DASHBOARD}/api/live-sessions",
        headers={"Cookie": cookie, "Origin": DASHBOARD},
    )
    with urllib.request.urlopen(request, timeout=20) as response:
        return json.load(response).get("sessions", [])


def close_session(cookie: str, process_instance_id: str) -> dict:
    request = urllib.request.Request(
        f"{DASHBOARD}/api/live-sessions/{process_instance_id}/close",
        data=b"{}",
        headers={"Cookie": cookie, "Origin": DASHBOARD, "Content-Type": "application/json"},
        method="POST",
    )
    try:
        with urllib.request.urlopen(request, timeout=20) as response:
            return json.load(response)
    except urllib.error.HTTPError as error:
        return {"error": error.read().decode()[:200]}


def reap_agents(idle_minutes: float, apply: bool) -> None:
    if not os.path.exists(TOKEN_PATH):
        print(f"跳过子代理会话：找不到 dashboard 令牌 {TOKEN_PATH}")
        return
    token = read_text(TOKEN_PATH).strip()
    if not token:
        print(f"跳过子代理会话：令牌文件为空 {TOKEN_PATH}")
        return
    cookie = dashboard_session(token)
    sessions = live_sessions(cookie)
    now = time.time() * 1000
    idle_ms = idle_minutes * 60_000
    targets = []
    for session in sessions:
        if session.get("role") != "subagent" or session.get("status") != "idle":
            continue
        last = max(session.get("lastActivityAt") or 0, session.get("startedAt") or 0)
        if last <= 0 or now - last < idle_ms:
            continue
        targets.append(session)
    if not targets:
        print("子代理会话：没有符合条件（空闲且已超过阈值）的会话")
        return
    print(f"子代理会话：{len(targets)} 个可结束（空闲超过 {idle_minutes:g} 分钟）")
    for session in targets:
        print(
            f"  pid {session.get('pid')} | {session.get('subagentWorkId')}"
            f" | 空闲 {(now - max(session.get('lastActivityAt') or 0, session.get('startedAt') or 0)) / 60_000:.0f} 分钟"
        )
    if not apply:
        return
    for session in targets:
        result = close_session(cookie, session["processInstanceId"])
        status = "OK" if result.get("ok") is True else f"失败 {str(result)[:100]}"
        print(f"  结束 pid {session.get('pid')} -> {status}")


# ---------------------------------------------------------------- orphan dbus daemons


def unix_table() -> dict[str, list[str]]:
    """inode -> [bus path, ...] from /proc/net/unix."""
    table: dict[str, list[str]] = collections.defaultdict(list)
    for line in read_text("/proc/net/unix").splitlines()[1:]:
        parts = line.split()
        if len(parts) < 8:
            continue
        table[parts[6]].append(parts[7])
    return table


def bus_paths(pid: int, table: dict[str, list[str]]) -> list[str]:
    inodes = set()
    try:
        for fd in os.listdir(f"/proc/{pid}/fd"):
            try:
                target = os.readlink(f"/proc/{pid}/fd/{fd}")
            except OSError:
                continue
            if target.startswith("socket:[") and target.endswith("]"):
                inodes.add(target[8:-1])
    except OSError:
        return []
    paths = []
    for inode in inodes:
        for path in table.get(inode, []):
            if path.startswith(("@", "/")):
                paths.append(path)
    return paths


def parent_pid(pid: int) -> int:
    stat = read_text(f"/proc/{pid}/stat")
    tail = stat.rsplit(")", 1)[-1].split() if ")" in stat else []
    try:
        return int(tail[1])
    except (IndexError, ValueError):
        return 0


def rss_mb(pid: int) -> float:
    stat = read_text(f"/proc/{pid}/stat")
    tail = stat.rsplit(")", 1)[-1].split() if ")" in stat else []
    try:
        return int(tail[21]) * 4096 / 1024 / 1024
    except (IndexError, ValueError):
        return 0.0


def reap_dbus(apply: bool) -> None:
    table = unix_table()
    targets, skipped = [], []
    for name in os.listdir("/proc"):
        if not name.isdigit():
            continue
        pid = int(name)
        if SUBAGENT_MARKER not in read_text(f"/proc/{pid}/environ").split("\0"):
            continue
        cmdline = read_text(f"/proc/{pid}/cmdline")
        if "dbus-daemon" not in cmdline or "/run/user" in cmdline:
            continue
        if parent_pid(pid) not in (1, 0):
            skipped.append((pid, f"父进程 {parent_pid(pid)} 仍在"))
            continue
        # A connected client appears in /proc/net/unix as its own row with the
        # same bus path; a lone listening socket means nobody is using it.
        if any(sum(1 for row in table.values() if bus in row) > 1 for bus in bus_paths(pid, table)):
            skipped.append((pid, "仍有进程连着它"))
            continue
        targets.append(pid)
    total = sum(rss_mb(pid) for pid in targets)
    print(f"dbus 孤儿：{len(targets)} 个可结束（约 {total:.0f} MB），跳过 {len(skipped)} 个")
    for pid, reason in skipped[:5]:
        print(f"  跳过 pid {pid}: {reason}")
    if not apply:
        return
    for pid in targets:
        try:
            os.kill(pid, 15)
        except OSError as error:
            print(f"  pid {pid} 结束失败: {error}")
    deadline = time.time() + 10
    while time.time() < deadline and any(os.path.exists(f"/proc/{pid}") for pid in targets):
        time.sleep(0.2)
    hard = [pid for pid in targets if os.path.exists(f"/proc/{pid}")]
    for pid in hard:
        try:
            os.kill(pid, 9)
        except OSError:
            pass
    left = [pid for pid in targets if os.path.exists(f"/proc/{pid}")]
    print(f"  已结束 {len(targets) - len(left)} 个，其中强杀 {len(hard)} 个，仍未退出 {len(left)} 个")


def main() -> int:
    parser = argparse.ArgumentParser(description="清理空闲子代理会话与其遗留的 dbus 孤儿")
    parser.add_argument("--apply", action="store_true", help="真正执行结束动作（默认只报告）")
    parser.add_argument("--idle-minutes", type=float, default=30, help="子代理空闲多少分钟后算可清理（默认 30）")
    parser.add_argument("--agents-only", action="store_true", help="只清理子代理会话")
    parser.add_argument("--dbus-only", action="store_true", help="只清理 dbus 孤儿")
    args = parser.parse_args()

    if args.agents_only and args.dbus_only:
        parser.error("--agents-only 与 --dbus-only 不能同时使用")
    if not args.dbus_only:
        reap_agents(args.idle_minutes, args.apply)
    if not args.agents_only:
        reap_dbus(args.apply)
    if not args.apply:
        print("\n（dry-run，未改动任何进程；加 --apply 才真正执行）")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())