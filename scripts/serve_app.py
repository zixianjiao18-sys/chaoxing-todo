#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
serve_app.py —— 把 dist/index.html 挂到局域网，手机扫码打开，添加到主屏幕

用法：
    python scripts/serve_app.py              # 起服务（默认 8080）
    python scripts/serve_app.py --build      # 先重新抓数据+构建再起服务
    python scripts/serve_app.py --port 9000

手机和电脑连同一个 WiFi，然后用手机浏览器打开终端里显示的地址，
浏览器菜单里选「添加到主屏幕 / 添加到主屏」，就有独立图标了。
"""
from __future__ import annotations

import argparse
import http.server
import socket
import socketserver
import subprocess
import sys
from pathlib import Path

for _s in (sys.stdout, sys.stderr):
    try:
        _s.reconfigure(encoding="utf-8", errors="replace")  # type: ignore[attr-defined]
    except Exception:                            # noqa: BLE001
        pass

HERE = Path(__file__).resolve().parent.parent
DIST = HERE / "dist"


def lan_ip() -> str:
    """拿本机在局域网里的 IP（不会真的发包）"""
    s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    try:
        s.connect(("8.8.8.8", 80))
        return s.getsockname()[0]
    except OSError:
        return "127.0.0.1"
    finally:
        s.close()


def show_qr(text: str) -> None:
    try:
        import qrcode
        qr = qrcode.QRCode(border=1, box_size=1)
        qr.add_data(text)
        qr.make(fit=True)
        qr.print_ascii(invert=True)
    except Exception:                            # noqa: BLE001
        pass


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--port", type=int, default=8080)
    ap.add_argument("--build", action="store_true", help="先抓最新数据再构建")
    a = ap.parse_args()

    if a.build:
        print("[1/2] 抓学习通数据…")
        subprocess.run([sys.executable, str(HERE / "scripts" / "fetch_xxt.py")],
                       cwd=HERE, check=False)
        print("[2/2] 构建 App…")
        subprocess.run([sys.executable, str(HERE / "scripts" / "build_app.py")],
                       cwd=HERE, check=False)

    index = DIST / "index.html"
    if not index.exists():
        print("[!] 还没有 dist/index.html，先跑：python scripts/build_app.py")
        return 1

    ip = lan_ip()
    port = a.port
    while port < a.port + 20:
        try:
            handler = lambda *args, **kw: http.server.SimpleHTTPRequestHandler(
                *args, directory=str(DIST), **kw)
            httpd = socketserver.ThreadingTCPServer(("0.0.0.0", port), handler)
            break
        except OSError:
            port += 1
    else:
        print("[!] 端口都被占用了")
        return 1

    url = f"http://{ip}:{port}/"
    print()
    print("=" * 52)
    print("  学习通待办 App 已就绪")
    print("=" * 52)
    print(f"  手机（同一 WiFi）打开：  {url}")
    print("  浏览器菜单 → 添加到主屏幕")
    print()
    print("  提示：第一次启动 Windows 可能弹防火墙，选「允许访问」")
    print("  停止：Ctrl + C")
    print()
    show_qr(url)
    print()

    try:
        httpd.serve_forever()
    except KeyboardInterrupt:
        print("\n[=] 已停止")
    finally:
        httpd.server_close()
    return 0


if __name__ == "__main__":
    sys.exit(main())
