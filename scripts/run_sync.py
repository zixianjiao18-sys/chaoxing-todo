#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
run_sync.py —— 把「没交的作业 / 没考的试」变成手机日历订阅的 .ics

用法：
    python scripts/run_sync.py --list                # 直接在终端看还剩什么（最快）
    python scripts/run_sync.py                       # 生成 data/chaoxing.ics
    python scripts/run_sync.py --days 60 --alarms 24,2

读 data/homework.json（xxt hw --json）和 data/exam.json（xxt exam --json）。

作业字段：  course / title / status / deadline / url
考试字段：  name / start / end / durationMin / status
"""
from __future__ import annotations

import argparse
import hashlib
import json
import re
import sys
import unicodedata
from datetime import datetime, timedelta, timezone
from pathlib import Path

TZ = timezone(timedelta(hours=8))

for _s in (sys.stdout, sys.stderr):
    try:
        _s.reconfigure(encoding="utf-8", errors="replace")  # type: ignore[attr-defined]
    except Exception:                            # noqa: BLE001
        pass

HERE = Path(__file__).resolve().parent.parent

# ---------- 字段容错（不同版本/不同来源的键名不一样，逐个试） ----------
K_TITLE = ("title", "name", "workName", "examName", "taskName", "标题")
K_COURSE = ("course", "courseName", "course_name", "className", "课程")
K_DUE = ("deadline", "due", "deadLine", "endTime", "end_time", "endtime",
         "ddl", "截止时间", "截止", "end")
K_START = ("start", "startTime", "beginTime", "begin", "开始时间")
K_DUR = ("durationMin", "duration", "时长")
K_DONE = ("done", "submitted", "finished", "isSubmit", "completed")
K_STATUS = ("status", "submitStatus", "state", "状态")
K_URL = ("url", "link", "href", "detailUrl")
K_KIND = ("_kind", "kind", "type")

# 这些状态说明不用管了；注意别把「已截止」误判成完成
DONE_WORDS = ("已完成", "已提交", "已批阅", "已通过", "已交", "已参加",
              "submitted", "finished", "graded")


def pick(d: dict, keys, default=None):
    for k in keys:
        v = d.get(k)
        if v not in (None, "", [], {}):
            return v
    low = {str(k).lower(): v for k, v in d.items()}
    for k in keys:
        v = low.get(k.lower())
        if v not in (None, "", [], {}):
            return v
    return default


CN_DATE = re.compile(r"(\d{4})\s*[年\-/\.]\s*(\d{1,2})\s*[月\-/\.]\s*(\d{1,2})\s*日?"
                     r"(?:\s*(\d{1,2})\s*[:：]\s*(\d{1,2}))?")
SHORT_CN = re.compile(r"(\d{1,2})\s*月\s*(\d{1,2})\s*日?"
                      r"(?:\s*(\d{1,2})\s*[:：]\s*(\d{1,2}))?")


def parse_dt(raw) -> datetime | None:
    """把各种时间写法吃掉：'2026-12-20 23:59' / '12月18日 22:00' / 时间戳 / datetime"""
    if raw in (None, ""):
        return None
    if isinstance(raw, datetime):
        return raw if raw.tzinfo else raw.replace(tzinfo=TZ)
    if isinstance(raw, (int, float)):
        v = float(raw)
        if v > 1e11:
            v /= 1000
        try:
            return datetime.fromtimestamp(v, TZ)
        except (OSError, ValueError, OverflowError):
            return None

    s = str(raw).strip()
    if not s:
        return None
    if re.fullmatch(r"\d{13}", s):
        return datetime.fromtimestamp(int(s) / 1000, TZ)
    if re.fullmatch(r"\d{10}", s):
        return datetime.fromtimestamp(int(s), TZ)

    s = s.replace("T", " ").replace("/", "-")
    for fmt in ("%Y-%m-%d %H:%M:%S", "%Y-%m-%d %H:%M", "%Y-%m-%d",
                "%Y%m%d%H%M%S", "%Y%m%d"):
        try:
            d = datetime.strptime(s[:19].strip(), fmt)
            if fmt in ("%Y-%m-%d", "%Y%m%d"):
                d = d.replace(hour=23, minute=59)
            return d.replace(tzinfo=TZ)
        except ValueError:
            continue

    m = CN_DATE.search(s)
    if m:
        y, mo, d = int(m.group(1)), int(m.group(2)), int(m.group(3))
        hh = int(m.group(4) or 23)
        mi = int(m.group(5) or 59)
        try:
            return datetime(y, mo, d, hh, mi, tzinfo=TZ)
        except ValueError:
            return None

    m = SHORT_CN.search(s)
    if m:
        now = datetime.now(TZ)
        try:
            c = datetime(now.year, int(m.group(1)), int(m.group(2)),
                         int(m.group(3) or 23), int(m.group(4) or 59), tzinfo=TZ)
        except ValueError:
            return None
        if c < now - timedelta(days=180):
            c = c.replace(year=now.year + 1)
        return c
    return None


def is_done(it: dict) -> bool:
    v = pick(it, K_DONE)
    if isinstance(v, bool):
        return v
    if isinstance(v, (int, float)):
        return bool(v)

    st = str(pick(it, K_STATUS, "") or "")
    low = st.lower()
    return any(w.lower() in low for w in DONE_WORDS)


def flatten(obj) -> list:
    if isinstance(obj, list):
        return [x for x in obj if isinstance(x, dict)]
    if isinstance(obj, dict):
        for key in ("data", "list", "works", "items", "result", "rows",
                    "records", "exams"):
            if key in obj:
                got = flatten(obj[key])
                if got:
                    return got
        if pick(obj, K_TITLE):
            return [obj]
    return []


def load_items(data_dir: Path) -> list[dict]:
    items: list[dict] = []
    for fp in sorted(data_dir.glob("*.json")):
        if fp.name.startswith("."):
            continue
        try:
            raw = json.loads(fp.read_text(encoding="utf-8-sig"))
        except Exception as e:                   # noqa: BLE001
            print(f"[!] 跳过 {fp.name}: {e}")
            continue

        kind = "考试" if "exam" in fp.stem.lower() else "作业"
        rows = flatten(raw)
        print(f"[+] {fp.name}: {len(rows)} 条 → {kind}")
        for r in rows:
            r = dict(r)
            r.setdefault("_kind", kind)
            items.append(r)
    return items


def schedule_of(it: dict) -> tuple[datetime, datetime] | None:
    """把一条记录算成 (开始, 结束)。作业=截止点，考试=起止区间。"""
    kind = str(pick(it, K_KIND, "作业"))
    is_exam = "考试" in kind

    if is_exam:
        begin = parse_dt(pick(it, K_START)) or parse_dt(pick(it, K_DUE))
        if not begin:
            return None
        finish = parse_dt(pick(it, ("end", "endTime", "end_time")))
        if not finish:
            try:
                mins = int(pick(it, K_DUR) or 90)
            except (TypeError, ValueError):
                mins = 90
            finish = begin + timedelta(minutes=mins)
        return begin, finish

    due = parse_dt(pick(it, K_DUE))
    if not due:
        return None
    return due, due + timedelta(minutes=15)


def build_rows(items: list[dict], days: int, past_days: int = 30) -> list[dict]:
    now = datetime.now(TZ)
    horizon = now + timedelta(days=days)
    floor = now - timedelta(days=past_days)
    out, seen = [], set()

    for it in items:
        if is_done(it):
            continue
        sched = schedule_of(it)
        if not sched:
            continue
        begin, finish = sched
        # 逾期未交的也要留着（该补交还是得补），只砍太久以前的
        if begin > horizon or finish < floor:
            continue

        title = str(pick(it, K_TITLE, "未命名")).strip()
        course = str(pick(it, K_COURSE, "")).strip()
        kind = str(pick(it, K_KIND, "作业"))
        url = str(pick(it, K_URL, "") or "").strip()
        status = str(pick(it, K_STATUS, "") or "").strip()
        if not status and kind == "考试":
            # 考试的 status 常为空，真正的状态在 answer 里（未开始/已完成/得分）
            status = str(pick(it, ("answer",), "") or "").strip()

        uid_src = f"{course}|{title}|{begin:%Y%m%d%H%M}"
        uid = hashlib.md5(uid_src.encode()).hexdigest()[:24] + "@chaoxing"
        if uid in seen:
            continue
        seen.add(uid)

        out.append({"uid": uid, "begin": begin, "finish": finish, "kind": kind,
                    "title": title, "course": course, "url": url, "status": status})

    out.sort(key=lambda r: r["begin"])
    return out


def _w(s: str) -> int:
    """字符串显示宽度（中文算 2，这样才能对齐）"""
    return sum(2 if unicodedata.east_asian_width(ch) in ("W", "F") else 1 for ch in s)


def _pad(s: str, width: int) -> str:
    return s + " " * max(0, width - _w(s))


def _clip(s: str, width: int) -> str:
    if _w(s) <= width:
        return s
    out, cur = "", 0
    for ch in s:
        w = 2 if unicodedata.east_asian_width(ch) in ("W", "F") else 1
        if cur + w > width - 1:
            break
        out += ch
        cur += w
    return out + "…"


def _left(r: dict, now: datetime) -> float:
    """离手上这项还剩多少秒：作业看到截止，考试看到考完"""
    end = r["begin"] if r["kind"] == "作业" else r["finish"]
    return (end - now).total_seconds()


def _left_text(sec: float) -> str:
    """剩余时间说人话：差 5 小时能看出来，不是都糊成「1 天」"""
    if sec < 0:
        s, tag = -sec, "逾期"
    else:
        s, tag = sec, "剩"

    d, rem = divmod(int(s), 86400)
    h, m = rem // 3600, (rem % 3600) // 60
    if d == 0:
        return f"{tag} {h} 小时" if h else f"{tag} {m} 分钟"
    return f"{tag} {d} 天 {h} 小时" if h else f"{tag} {d} 天"


def print_list(rows: list[dict]) -> None:
    now = datetime.now(TZ)
    if not rows:
        print("\n🎉 没有未完成的作业 / 考试\n")
        return

    # 分组：逾期的单独提出来，其余按远近切档
    overdue = [r for r in rows if _left(r, now) < 0]
    rest = [r for r in rows if _left(r, now) >= 0]

    # 排序核心：逾期的「刚过期的」在前，其余「最近的」在前
    overdue.sort(key=lambda r: r["begin"], reverse=True)
    rest.sort(key=lambda r: r["begin"])

    groups = [
        ("🔴 已过期", overdue),
        ("🟠 24 小时内", [r for r in rest if _left(r, now) < 86400]),
        ("🟡 3 天内", [r for r in rest if 86400 <= _left(r, now) < 3 * 86400]),
        ("🟢 7 天内", [r for r in rest if 3 * 86400 <= _left(r, now) < 7 * 86400]),
        ("⚪ 更晚", [r for r in rest if _left(r, now) >= 7 * 86400]),
    ]

    soon = sum(1 for r in rest if _left(r, now) < 86400)
    week = sum(1 for r in rest if _left(r, now) < 7 * 86400)
    print(f"\n共 {len(rows)} 项没完成 —— 24 小时内 {soon} 项，"
          f"7 天内 {week} 项，已逾期 {len(overdue)} 项")
    print()

    for name, bucket in groups:
        if not bucket:
            continue
        print(f"{name}（{len(bucket)}）")

        for r in bucket:
            icon = "🎓" if r["kind"] == "考试" else "📝"
            who = f"【{r['course']}】" if r["course"] else ""
            head = f"{icon} {who}{r['title']}"
            when = f"{r['begin']:%m-%d %H:%M}"
            if r["kind"] == "考试":
                when = f"{r['begin']:%m-%d %H:%M}"
            print(f"   {when}  {_pad(_clip(head, 52), 52)} "
                  f"{_left_text(_left(r, now))}")
        print()


def esc(s: str) -> str:
    return (str(s or "").replace("\\", "\\\\").replace(";", "\\;")
            .replace(",", "\\,").replace("\r\n", "\\n").replace("\n", "\\n"))


def fold(line: str) -> str:
    """RFC5545：单行 ≤75 字节，超了按字节折"""
    parts, cur = [], b""
    for ch in line:
        b = ch.encode("utf-8")
        if len(cur) + len(b) > 73:
            parts.append(cur)
            cur = b" " + b
        else:
            cur += b
    parts.append(cur)
    return "\r\n".join(p.decode("utf-8", "ignore") for p in parts)


def build_ics(rows: list[dict], lead_hours: list[int]) -> str:
    now = datetime.now(TZ)
    lines = [
        "BEGIN:VCALENDAR",
        "VERSION:2.0",
        "PRODID:-//chaoxing-mobile//xxt2ics//CN",
        "CALSCALE:GREGORIAN",
        "METHOD:PUBLISH",
        "X-WR-CALNAME:学习通待办",
        "X-WR-TIMEZONE:Asia/Shanghai",
        "REFRESH-INTERVAL;VALUE=DURATION:PT1H",
        "X-PUBLISHED-TTL:PT1H",
    ]

    for r in rows:
        summary = f"【{r['course']}】{r['title']}" if r["course"] else r["title"]
        summary = f"[{r['kind']}] {summary}"
        lines += [
            "BEGIN:VEVENT",
            f"UID:{r['uid']}",
            f"DTSTAMP:{now:%Y%m%dT%H%M%SZ}",
            f"DTSTART;TZID=Asia/Shanghai:{r['begin']:%Y%m%dT%H%M%S}",
            f"DTEND;TZID=Asia/Shanghai:{r['finish']:%Y%m%dT%H%M%S}",
            f"SUMMARY:{esc(summary)}",
        ]
        desc = [f"类型：{r['kind']}"]
        if r["course"]:
            desc.append(f"课程：{r['course']}")
        if r["status"]:
            desc.append(f"状态：{r['status']}")
        if r["kind"] == "考试":
            desc.append(f"考试时间：{r['begin']:%Y-%m-%d %H:%M} – {r['finish']:%H:%M}")
        else:
            desc.append(f"截止：{r['begin']:%Y-%m-%d %H:%M}")
        if r["url"]:
            desc.append(r["url"])
        lines.append(f"DESCRIPTION:{esc(chr(10).join(desc))}")
        if r["url"].startswith("http"):
            lines.append(f"URL:{r['url']}")

        for h in lead_hours:
            lines += ["BEGIN:VALARM", f"TRIGGER:-PT{int(h)}H", "ACTION:DISPLAY",
                      f"DESCRIPTION:{esc(summary)}", "END:VALARM"]
        lines.append("END:VEVENT")

    lines.append("END:VCALENDAR")
    return "\r\n".join(fold(x) for x in lines) + "\r\n"


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--data", default=str(HERE / "data"))
    ap.add_argument("--out", default=str(HERE / "data" / "chaoxing.ics"))
    ap.add_argument("--days", type=int, default=120)
    ap.add_argument("--past-days", type=int, default=30,
                    help="逾期多少天内还继续列出（默认 30）")
    ap.add_argument("--alarms", default="24,2")
    ap.add_argument("--list", action="store_true", help="只在终端列出，不写文件")
    a = ap.parse_args()

    leads = [int(x) for x in str(a.alarms).split(",") if str(x).strip().isdigit()] or [24]
    items = load_items(Path(a.data))
    if not items:
        print("\n[!] 没读到数据。先跑：python scripts/fetch_xxt.py")
        return 1

    rows = build_rows(items, a.days, a.past_days)
    print_list(rows)

    if a.list:
        return 0

    out = Path(a.out)
    out.parent.mkdir(parents=True, exist_ok=True)
    out.write_text(build_ics(rows, leads), encoding="utf-8")
    print(f"[✓] 写出 {out}（{len(rows)} 项）\n")
    return 0


if __name__ == "__main__":
    sys.exit(main())
