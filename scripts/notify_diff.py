#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
notify_diff.py —— 对比上一次的 ics 快照，只把「新增 / 变动」的截止推到手机

推送通道（环境变量，配哪个用哪个，可同时开）：
    BARK_URL    https://api.day.app/你的KEY        （iOS，Bark App）
    NTFY_TOPIC  https://ntfy.sh/你的topic          （Android/iOS，ntfy App）
    WX_WEBHOOK  https://qyapi.weixin.qq.com/...    （企业微信机器人）
    TG_TOKEN + TG_CHAT                             （Telegram）

用法：
    python scripts/notify_diff.py
    python scripts/notify_diff.py --force          # 忽略快照，全量推一次
"""
from __future__ import annotations

import json
import os
import sys
import urllib.parse
import urllib.request
from pathlib import Path

for _s in (sys.stdout, sys.stderr):
    try:
        _s.reconfigure(encoding="utf-8", errors="replace")  # type: ignore[attr-defined]
    except Exception:                            # noqa: BLE001
        pass

HERE = Path(__file__).resolve().parent.parent
ICS = HERE / "data" / "chaoxing.ics"
SNAP = HERE / "data" / ".snapshot.json"


def parse_vevents(text: str) -> dict[str, dict]:
    """从 ics 里抠出 {uid: {summary, start}}，标准库足够"""
    out: dict[str, dict] = {}
    cur: dict = {}
    for raw in text.splitlines():
        line = raw.strip()
        if line == "BEGIN:VEVENT":
            cur = {}
        elif line == "END:VEVENT":
            if cur.get("uid"):
                out[cur["uid"]] = cur
            cur = {}
        elif line.startswith("UID:"):
            cur["uid"] = line[4:]
        elif line.startswith("SUMMARY:"):
            cur["summary"] = line[8:].replace("\\,", ",").replace("\\;", ";")
        elif line.startswith("DTSTART"):
            cur["start"] = line.split(":", 1)[-1]
    return out


def post(url: str, data: bytes, headers: dict | None = None) -> None:
    req = urllib.request.Request(url, data=data, method="POST",
                                 headers=headers or {"Content-Type": "application/json"})
    with urllib.request.urlopen(req, timeout=15) as r:
        r.read()


def push(title: str, body: str) -> None:
    sent = []

    bark = os.getenv("BARK_URL", "").strip().rstrip("/")
    if bark:
        try:
            u = f"{bark}/{urllib.parse.quote(title, safe='')}/{urllib.parse.quote(body, safe='')}"
            u += "?group=chaoxing&icon=https://www.chaoxing.com/favicon.ico"
            with urllib.request.urlopen(u, timeout=15) as r:
                r.read()
            sent.append("bark")
        except Exception as e:                      # noqa: BLE001
            print(f"[!] bark 推送失败: {e}")

    ntfy = os.getenv("NTFY_TOPIC", "").strip().rstrip("/")
    if ntfy:
        try:
            req = urllib.request.Request(
                ntfy, data=body.encode("utf-8"), method="POST",
                headers={"Title": urllib.parse.quote(title, safe=""),
                         "Tags": "books", "Priority": "high"})
            with urllib.request.urlopen(req, timeout=15) as r:
                r.read()
            sent.append("ntfy")
        except Exception as e:                      # noqa: BLE001
            print(f"[!] ntfy 推送失败: {e}")

    wx = os.getenv("WX_WEBHOOK", "").strip()
    if wx:
        try:
            payload = {"msgtype": "markdown",
                       "markdown": {"content": f"**{title}**\n{body}"}}
            post(wx, json.dumps(payload, ensure_ascii=False).encode("utf-8"))
            sent.append("wecom")
        except Exception as e:                      # noqa: BLE001
            print(f"[!] 企业微信推送失败: {e}")

    tg_token, tg_chat = os.getenv("TG_TOKEN", "").strip(), os.getenv("TG_CHAT", "").strip()
    if tg_token and tg_chat:
        try:
            payload = {"chat_id": tg_chat, "text": f"{title}\n\n{body}",
                       "disable_web_page_preview": True}
            post(f"https://api.telegram.org/bot{tg_token}/sendMessage",
                 json.dumps(payload, ensure_ascii=False).encode("utf-8"))
            sent.append("telegram")
        except Exception as e:                      # noqa: BLE001
            print(f"[!] telegram 推送失败: {e}")

    print(f"[✓] 推送通道: {', '.join(sent) if sent else '（未配置，只更新 ics）'}")


def main() -> int:
    force = "--force" in sys.argv

    if not ICS.exists() or ICS.stat().st_size < 40:
        print("[!] 还没有 data/chaoxing.ics，先跑 run_sync.py")
        return 1

    events = parse_vevents(ICS.read_text(encoding="utf-8", errors="ignore"))
    old = {}
    if SNAP.exists() and not force:
        try:
            old = json.loads(SNAP.read_text(encoding="utf-8"))
        except Exception:                           # noqa: BLE001
            old = {}

    new_uids = [u for u in events if u not in old]
    if not new_uids:
        print(f"[=] 无新增截止（当前共 {len(events)} 条），不打扰")
        SNAP.parent.mkdir(parents=True, exist_ok=True)
        SNAP.write_text(json.dumps(events, ensure_ascii=False, indent=1), encoding="utf-8")
        return 0

    new_uids.sort(key=lambda u: events[u].get("start", "9"))
    head = f"学习通新增 {len(new_uids)} 项待办"

    def fmt(u: str) -> str:
        st = events[u].get("start", "")          # 20261218T220000
        if len(st) >= 15:
            return f"{st[4:6]}/{st[6:8]} {st[9:11]}:{st[11:13]}"
        return st

    body = "\n".join(f"· {fmt(u)}  {events[u].get('summary', '')}" for u in new_uids[:12])
    if len(new_uids) > 12:
        body += f"\n… 另有 {len(new_uids) - 12} 项，打开日历看全部"

    print(f"[+] 新增 {len(new_uids)} 项：\n{body}")
    push(head, body)

    SNAP.parent.mkdir(parents=True, exist_ok=True)
    SNAP.write_text(json.dumps(events, ensure_ascii=False, indent=1), encoding="utf-8")
    return 0


if __name__ == "__main__":
    sys.exit(main())
