#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
fetch_xxt.py —— 抓「学习通还有什么作业没交、什么试没考」，落到 data/*.json

只做两件事：作业未交清单 + 考试安排。不碰签到、不碰任务点。

通道（按可靠性排序）：

  1) --via xxt   调用 xuexitong-cli（作者维护，接口有实测保障）      ← 默认
      需要：python -m pip install requests pycryptodome
            python -m pip install --no-deps <xuexitong-cli 目录>
      凭据：环境变量 CHAOXING_PHONE / CHAOXING_PASSWORD
            或放一份 config.json（{"phone": "...", "password": "..."}）

  2) --via clip  解析你从学习通网页上复制下来的表格文本
      把复制内容粘到 data/clipboard.txt，纯离线、不碰接口、永不失效

示例：
    python scripts/fetch_xxt.py
    python scripts/fetch_xxt.py --via clip
"""
from __future__ import annotations

import argparse
import json
import os
import re
import shutil
import subprocess
import sys
from pathlib import Path

for _s in (sys.stdout, sys.stderr):
    try:
        _s.reconfigure(encoding="utf-8", errors="replace")  # type: ignore[attr-defined]
    except Exception:                            # noqa: BLE001
        pass

HERE = Path(__file__).resolve().parent.parent
DATA = HERE / "data"


def log(msg: str) -> None:
    print(msg, flush=True)


def save(name: str, rows: list) -> None:
    DATA.mkdir(parents=True, exist_ok=True)
    fp = DATA / f"{name}.json"
    fp.write_text(json.dumps(rows, ensure_ascii=False, indent=1), encoding="utf-8")
    log(f"[✓] {fp.name}: {len(rows)} 条")


def _extract_json(text: str):
    """从混杂输出里抠出最外层 JSON 数组/对象"""
    text = text.strip()
    if not text:
        return None
    try:
        return json.loads(text)                  # 绝大多数情况：纯 JSON
    except json.JSONDecodeError:
        pass
    for pat in (r"\[.*\]", r"\{.*\}"):
        m = re.search(pat, text, re.S)
        if m:
            try:
                return json.loads(m.group(0))
            except json.JSONDecodeError:
                continue
    return None


# ══════════════════════ 通道 1：xuexitong-cli ══════════════════════
def _xxt_base() -> list[str] | None:
    """优先 `python -m xuexitong_mcp.cli`，不依赖 PATH 里有没有 xxt"""
    base = [sys.executable, "-m", "xuexitong_mcp.cli"]
    try:
        r = subprocess.run([*base, "--version"], capture_output=True,
                           timeout=90, encoding="utf-8", errors="replace")
        if r.returncode == 0:
            return base
    except Exception:                            # noqa: BLE001
        pass

    for cand in ("xxt", "xuexitong-cli"):
        exe = shutil.which(cand)
        if exe:
            return [exe]
    return None


def via_xxt() -> int:
    base = _xxt_base()
    if not base:
        log("[!] 没装 xuexitong-cli：")
        log("    python -m pip install requests pycryptodome")
        log("    然后从 GitHub 拉源码： python -m pip install --no-deps <源码目录>")
        return 2

    log(f"[+] 用 {' '.join(base)}")

    plans = [
        ("homework", ["hw", "--json"]),
        ("exam", ["exam", "--json"]),
    ]

    ok = 0
    for name, argv in plans:
        try:
            r = subprocess.run([*base, *argv], capture_output=True, timeout=900,
                               encoding="utf-8", errors="replace")
        except subprocess.TimeoutExpired:
            log(f"[!] {name}: 超时（课程太多或网络慢）")
            continue

        data = _extract_json(r.stdout or "")
        if data is None:
            err = ((r.stderr or "") + (r.stdout or "")).strip()
            log(f"[!] {name}: 没拿到 JSON。原始输出：{err[:400]}")
            log(f"    先手动跑一次 `{' '.join(base)} {' '.join(argv)}` 看报什么错")
            continue

        rows = data if isinstance(data, list) else [data]
        save(name, rows)
        ok += 1

    return 0 if ok else 3


# ══════════════════════ 通道 2：复制粘贴 ══════════════════════
DATE_RE = re.compile(r"20\d{2}[-/年]\d{1,2}[-/月]\d{1,2}|\d{1,2}月\d{1,2}日")


def via_clip() -> int:
    fp = DATA / "clipboard.txt"
    if not fp.exists():
        log(f"[!] 把学习通网页上的表格复制进这个文件：{fp}")
        log("    做法：浏览器打开学习通「作业」列表 → Ctrl+A → Ctrl+C → 粘进去 → 存成 UTF-8")
        return 2

    text = fp.read_text(encoding="utf-8-sig", errors="ignore")
    jobs, exams = [], []

    for line in text.splitlines():
        line = line.strip()
        if len(line) < 4:
            continue
        m = DATE_RE.search(line)
        if not m:
            continue

        cols = [c.strip() for c in re.split(r"\t+|\s{3,}|\|", line) if c.strip()]
        title = max(cols, key=len)[:80] if cols else line[:80]
        due = m.group(0)

        # 后面跟的时间（22:00）也算进截止
        tail = re.search(r"(\d{1,2}[:：]\d{2})", line[m.end():m.end() + 12])
        if tail:
            due = f"{due} {tail.group(1).replace('：', ':')}"

        row = {"title": title, "course": cols[0][:30] if cols else "",
               "deadline": due, "status": " ".join(cols)[-40:], "url": ""}
        (exams if "考试" in line else jobs).append(row)

    if jobs:
        save("homework", jobs)
    if exams:
        save("exam", exams)
    if not jobs and not exams:
        log("[!] 没解析到带日期的行，检查复制的内容是否包含「截止时间」列")
        return 3
    return 0


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--via", choices=["xxt", "clip", "auto"], default="auto")
    a = ap.parse_args()

    if a.via == "xxt":
        return via_xxt()
    if a.via == "clip":
        return via_clip()

    rc = via_xxt()
    if rc == 0:
        return 0
    log("\n[→] xxt 通道没成功，退回复制粘贴通道")
    return via_clip()


if __name__ == "__main__":
    sys.exit(main())
