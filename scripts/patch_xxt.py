#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
patch_xxt.py —— 修 xuexitong-cli 在「学校统一认证」场景下的两个坑

补丁 1  client.py  fetch_courses() 只从 https://i.chaoxing.com/base 抓 fid。
        很多高校（如黑龙江大学）用学校 SSO，访问 /base 会 302 到
        passport2.<学校>.edu.cn，页面里没有 fid → 报「无法从 /base 页面解析 fid」，
        课程/作业/考试全线拿不到。登录 cookie 里本来就有 fid，优先用它。

补丁 2  cli.py     `hw` 子命令的 --course 默认值是空串 ""，而 cmd_hw 的校验是
        `if a.course is not None and not a.course.strip()` —— 不传参数时
        "" is not None 为真 → 直接报「--course 关键词不能为空」退出。
        把默认值改成 None，让「不传」和「传空」区分开。

用法：
    python scripts/patch_xxt.py            # 打补丁（幂等）
    python scripts/patch_xxt.py --check    # 只看状态
    python scripts/patch_xxt.py --revert   # 全部还原
"""
from __future__ import annotations

import argparse
import shutil
import sys
from pathlib import Path

for _s in (sys.stdout, sys.stderr):
    try:
        _s.reconfigure(encoding="utf-8", errors="replace")  # type: ignore[attr-defined]
    except Exception:                            # noqa: BLE001
        pass

MARK = "[patch:chaoxing-mobile]"

PATCHES = [
    # ---------------- 补丁 1：fid 来源 ----------------
    {
        "file": "client.py",
        "desc": "fetch_courses() 优先用 cookie 里的 fid（学校 SSO 场景）",
        "probe": 'self.session.cookies.get("fid")',
        "old": '''        # 复用登录探测拉过的 /base 页取 fid——同一条命令别对同一 URL 请求两次
        base = getattr(self, "_base_html", None) or self.get(URL_BASE).text
        m = (re.search(r'"fid"\\s*:\\s*"?(\\d+)"?', base)
             or re.search(r"var fid = '(\\d+)'", base))
        if not m:   # 以前兜底成作者学校的 427，别人的账号会静默查空课程
            raise RuntimeError(
                "无法从 /base 页面解析 fid（登录态可能已失效或页面改版）")
        fid = m.group(1)''',
        "new": '''        # [patch:chaoxing-mobile] 学校统一认证时 /base 会 302 到学校 SSO，
        # 页面里解析不到 fid；登录响应 cookie 里本来就有 fid，优先用它。
        fid = str(self.session.cookies.get("fid") or "")
        if not fid.isdigit():
            base = getattr(self, "_base_html", None) or self.get(URL_BASE).text
            m = (re.search(r'"fid"\\s*:\\s*"?(\\d+)"?', base)
                 or re.search(r"var fid = '(\\d+)'", base))
            fid = m.group(1) if m else ""
        if not fid.isdigit():
            raise RuntimeError(
                "拿不到 fid（cookie 与 /base 都没有，登录态可能已失效）")''',
    },
    # ---------------- 补丁 2：hw --course 默认值 ----------------
    {
        "file": "cli.py",
        "desc": "hw 子命令 --course 默认值 '' → None（否则不传参数直接报错退出）",
        "probe": 's.add_argument("--course", default=None,   # [patch:chaoxing-mobile]',
        "old": '''    s.add_argument("--course", default="",
                   help="只看课名包含关键词的作业")''',
        "new": '''    s.add_argument("--course", default=None,   # [patch:chaoxing-mobile]
                   help="只看课名包含关键词的作业")''',
    },
]


def pkg_dir() -> Path | None:
    try:
        import xuexitong_mcp
    except ImportError:
        return None
    return Path(xuexitong_mcp.__file__).parent


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--check", action="store_true")
    ap.add_argument("--revert", action="store_true")
    a = ap.parse_args()

    root = pkg_dir()
    if not root:
        print("[!] 找不到 xuexitong_mcp，先装：pip install --no-deps <源码目录>")
        return 2
    print(f"[i] 包目录：{root}\n")

    failed = 0
    for p in PATCHES:
        fp = root / p["file"]
        if not fp.exists():
            print(f"[!] 缺文件 {p['file']}")
            failed += 1
            continue

        src = fp.read_text(encoding="utf-8")
        done = p.get("probe", p["new"]) in src

        state = "已打" if done else ("原版" if p["old"] in src else "未知")
        print(f"[{p['file']}] {p['desc']}")
        print(f"    状态：{state}")

        if a.check:
            continue

        if a.revert:
            if done:
                fp.write_text(src.replace(p["new"], p["old"]), encoding="utf-8")
                print("    → 已还原")
            continue

        if done:
            print("    → 跳过（已打过）")
            continue
        if p["old"] not in src:
            print("    → [!] 源码与预期不一致，跳过（版本可能变了）")
            failed += 1
            continue

        bak = fp.with_suffix(".py.bak")
        if not bak.exists():
            shutil.copy2(fp, bak)
            print(f"    → 备份 {bak.name}")
        fp.write_text(src.replace(p["old"], p["new"]), encoding="utf-8")
        print("    → [✓] 已打补丁")

    if a.check:
        return 0
    return 0 if not failed else 3


if __name__ == "__main__":
    sys.exit(main())
