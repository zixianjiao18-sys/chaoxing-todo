#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
build_app.py —— 把 data/*.json 打包成一个单文件 App（dist/index.html）

打开就是一个全屏应用：顶部两个 tab「作业 / 考试」，列表按截止时间从近到远。
数据内嵌在 HTML 里，所以离线可看；重新跑一次就更新。

用法：
    python scripts/build_app.py
    python scripts/build_app.py --out dist/index.html
"""
from __future__ import annotations

import argparse
import base64
import json
import sys
from datetime import datetime
from pathlib import Path

for _s in (sys.stdout, sys.stderr):
    try:
        _s.reconfigure(encoding="utf-8", errors="replace")  # type: ignore[attr-defined]
    except Exception:                            # noqa: BLE001
        pass

HERE = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(Path(__file__).resolve().parent))

from run_sync import TZ, build_rows, load_items  # noqa: E402

TEMPLATE = r"""<!doctype html>
<html lang="zh-CN">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1,viewport-fit=cover">
<meta name="theme-color" content="#0b0d12">
<meta name="apple-mobile-web-app-capable" content="yes">
<meta name="apple-mobile-web-app-status-bar-style" content="black-translucent">
<meta name="apple-mobile-web-app-title" content="小酱学习帮">
<link rel="apple-touch-icon" href="data:image/png;base64,__ICON__">
<link rel="icon" type="image/png" href="data:image/png;base64,__ICON__">
<title>小酱学习帮</title>
<style>
  *{box-sizing:border-box;-webkit-tap-highlight-color:transparent}
  :root{
    --bg:#0b0d12; --card:#161a22; --card2:#1d222c; --line:#242a36;
    --tx:#e8eaed; --dim:#8b93a3; --hw:#5b9dff; --exam:#a78bfa;
    --red:#ff4d4f; --orange:#ff9f0a; --yellow:#ffd60a; --green:#4ade80;
  }
  html,body{margin:0;height:100%;width:100%;max-width:100vw;overflow-x:hidden}
  body{
    background:var(--bg); color:var(--tx);
    font:16px/1.45 -apple-system,BlinkMacSystemFont,"PingFang SC","Segoe UI",Roboto,"Helvetica Neue",sans-serif;
    padding:env(safe-area-inset-top) env(safe-area-inset-right) env(safe-area-inset-bottom) env(safe-area-inset-left);
    display:flex; flex-direction:column; min-height:100vh;
  }
  header{padding:20px 20px 12px}
  .brand{display:flex; align-items:center; gap:10px}
  .brand img{width:42px; height:42px; border-radius:12px; object-fit:cover}
  h1{margin:0; font-size:22px; letter-spacing:.5px; font-weight:700}
  .sub{margin-top:6px; font-size:12px; color:var(--dim)}
  nav{display:flex; gap:10px; padding:0 16px 14px; min-width:0}
  nav button{
    flex:1; appearance:none; border:1px solid var(--line); background:var(--card);
    color:var(--dim); border-radius:14px; padding:12px 8px; font-size:15px; font-weight:600;
    font-family:inherit; cursor:pointer; transition:.16s; position:relative;
  }
  nav button.on{background:var(--card2); color:var(--tx); border-color:#3a4254}
  nav button.on::after{
    content:""; position:absolute; left:50%; transform:translateX(-50%);
    bottom:-1px; width:36px; height:3px; border-radius:3px; background:currentColor;
  }
  nav button[data-tab="hw"].on{color:var(--hw)}
  nav button[data-tab="exam"].on{color:var(--exam)}
  nav .n{
    display:inline-block; min-width:20px; padding:0 6px; margin-left:6px;
    border-radius:10px; background:#2a3040; font-size:12px; line-height:20px;
    color:var(--tx); vertical-align:2px;
  }
  nav button.on[data-tab="hw"] .n{background:rgba(91,157,255,.22); color:var(--hw)}
  nav button.on[data-tab="exam"] .n{background:rgba(167,139,250,.22); color:var(--exam)}
  main{flex:1; min-width:0; padding:4px 16px 32px; overflow-x:hidden}
  .empty{text-align:center; color:var(--dim); padding:60px 20px; font-size:15px}
  .empty .big{font-size:44px; margin-bottom:14px}
  .grp{margin:18px 0 8px; font-size:12px; font-weight:700; letter-spacing:1px; color:var(--dim);
       display:flex; align-items:center; gap:8px}
  .grp::after{content:""; flex:1; height:1px; background:var(--line)}
  .card{
    display:block; text-decoration:none; color:inherit; min-width:0;
    background:var(--card); border:1px solid var(--line); border-radius:16px;
    padding:14px 14px 13px 16px; margin-bottom:10px; position:relative; overflow:hidden;
    transition:.15s; cursor:pointer;
  }
  .card:active{transform:scale(.985); background:var(--card2)}
  .card::before{content:""; position:absolute; left:0; top:0; bottom:0; width:4px; background:var(--ac)}
  .r1{display:flex; align-items:baseline; gap:8px; justify-content:space-between; min-width:0}
  .course{font-size:12px; font-weight:700; color:var(--ac); letter-spacing:.3px;
          overflow:hidden; text-overflow:ellipsis; white-space:nowrap; flex:1; min-width:0}
  .left{font-size:13px; font-weight:700; color:var(--ac); white-space:nowrap;
        font-variant-numeric:tabular-nums; flex:none}
  .title{margin-top:7px; font-size:16px; font-weight:600; line-height:1.35;
         display:-webkit-box; -webkit-line-clamp:2; -webkit-box-orient:vertical; overflow:hidden}
  .r3{margin-top:9px; display:flex; align-items:center; gap:8px; font-size:12.5px; color:var(--dim)}
  .r3 .due{font-variant-numeric:tabular-nums}
  .tag{border-radius:6px; padding:1px 6px; font-size:11px; font-weight:600}
  .tag.exp{background:rgba(255,77,79,.16); color:var(--red)}
  .tag.st{background:#232936; color:var(--dim)}
  footer{padding:0 20px 24px; font-size:11.5px; color:#5d6474; text-align:center; line-height:1.7}
  .refresh{position:fixed; right:16px; bottom:calc(16px + env(safe-area-inset-bottom));
    width:46px; height:46px; border-radius:50%; border:1px solid var(--line);
    background:var(--card2); color:var(--tx); font-size:19px; display:none;
    align-items:center; justify-content:center; cursor:pointer}
</style>
</head>
<body>
<header>
  <div class="brand">
    <img src="data:image/png;base64,__LOGO__" alt="小酱">
    <h1>小酱学习帮</h1>
  </div>
  <div class="sub" id="sub">—</div>
</header>
<nav>
  <button data-tab="hw" class="on">作业<span class="n" id="n-hw">0</span></button>
  <button data-tab="exam">考试<span class="n" id="n-exam">0</span></button>
</nav>
<main id="list"></main>
<footer id="foot"></footer>

<script id="payload" type="application/json">__DATA__</script>
<script>
(function(){
  var D = JSON.parse(document.getElementById('payload').textContent);
  var NOW = new Date();
  var tab = 'hw';

  function target(it){
    return new Date((it.end || it.due).replace(' ','T'));
  }
  function sec(it){ return target(it) - NOW; }

  function human(s){
    var past = s < 0; s = Math.abs(s);
    var d = Math.floor(s/86400000), h = Math.floor(s%86400000/3600000), m = Math.floor(s%3600000/60000);
    var t;
    if (d === 0) t = h ? h+' 小时' : m+' 分钟';
    else t = h ? d+' 天 '+h+' 小时' : d+' 天';
    return (past ? '逾期 ' : '剩 ') + t;
  }

  function color(s, over){
    if (over) return 'var(--red)';
    if (s < 86400000) return 'var(--orange)';
    if (s < 259200000) return 'var(--yellow)';
    return tab === 'exam' ? 'var(--exam)' : 'var(--hw)';
  }

  function groupOf(s, over){
    if (over) return '已过期';
    if (s < 86400000) return '今天之内';
    if (s < 259200000) return '3 天内';
    if (s < 604800000) return '一周内';
    return '更远';
  }

  function fmt(due){
    var p = due.split(' ');
    var md = p[0].slice(5).replace('-', '/');
    return md + ' ' + (p[1] || '');
  }

  function render(){
    var rows = (D[tab] || []).slice().sort(function(a,b){
      return new Date(a.due.replace(' ','T')) - new Date(b.due.replace(' ','T'));
    });
    var host = document.getElementById('list');
    if (!rows.length){
      host.innerHTML = '<div class="empty"><div class="big">🎉</div>'
        + (tab === 'hw' ? '没有没交的作业' : '没有要考的试') + '</div>';
      return;
    }
    var order = ['已过期','今天之内','3 天内','一周内','更远'];
    var buckets = {};
    rows.forEach(function(r){
      var s = sec(r), over = s < 0;
      var g = groupOf(s, over);
      (buckets[g] = buckets[g] || []).push({r:r, s:s, over:over});
    });

    var html = '';
    order.forEach(function(g){
      var b = buckets[g];
      if (!b) return;
      html += '<div class="grp">'+g+'（'+b.length+'）</div>';
      b.forEach(function(o){
        var r = o.r, ac = color(o.s, o.over);
        var tag = o.over ? '<span class="tag exp">已过期</span>' : '';
        var st = (r.status && r.status !== r.kind) ? '<span class="tag st">'+r.status+'</span>' : '';
        var href = r.url ? ' href="'+r.url+'"' : '';
        var cls = r.url ? 'card' : 'card no-link';
        html += '<a class="'+cls+'"'+href+' style="--ac:'+ac+'">'
          + '<div class="r1"><div class="course">'+(r.course || (tab==='exam' ? '考试' : '作业'))+'</div>'
          + '<div class="left">'+human(o.s)+'</div></div>'
          + '<div class="title">'+r.title+'</div>'
          + '<div class="r3"><span class="due">'+(r.kind==='考试'?'考试 ':'截止 ')+fmt(r.due)+'</span>'
          + tag + st + '</div></a>';
      });
    });
    host.innerHTML = html;
  }

  function boot(){
    document.getElementById('n-hw').textContent = (D.hw||[]).length;
    document.getElementById('n-exam').textContent = (D.exam||[]).length;
    document.getElementById('sub').textContent = '更新于 ' + D.updated +
      ' · 共 ' + ((D.hw||[]).length + (D.exam||[]).length) + ' 项待办';
    document.getElementById('foot').innerHTML = '数据来自学习通只读查询<br>重新生成即可刷新';
    render();
  }

  document.querySelectorAll('nav button').forEach(function(b){
    b.addEventListener('click', function(){
      document.querySelectorAll('nav button').forEach(function(x){ x.classList.remove('on'); });
      b.classList.add('on');
      tab = b.dataset.tab;
      render();
    });
  });

  boot();
})();
</script>
</body>
</html>
"""


def make_icon(size: int = 180) -> bytes:
    """优先用小酱形象 web-assets/xiaojian_icon.png；没有才画默认清单图标。"""
    import io

    from PIL import Image

    asset = HERE / "web-assets" / "xiaojian_icon.png"
    if asset.exists():
        img = Image.open(asset).convert("RGBA").resize((size, size), Image.LANCZOS)
        buf = io.BytesIO()
        img.save(buf, "PNG", optimize=True)
        return buf.getvalue()

    from PIL import ImageDraw

    S = 512                      # 先按大尺寸画，再缩，边缘更干净
    img = Image.new("RGBA", (S, S), (0, 0, 0, 0))
    d = ImageDraw.Draw(img)
    d.rounded_rectangle([0, 0, S - 1, S - 1], radius=112, fill=(22, 26, 34, 255))
    d.rounded_rectangle([3, 3, S - 4, S - 4], radius=110,
                        outline=(36, 42, 54, 255), width=4)

    rows = [(168, 300), (256, 370), (344, 250)]
    for y, w in rows:
        d.ellipse([96, y - 20, 136, y + 20], fill=(91, 157, 255, 255))
        d.rounded_rectangle([176, y - 18, 176 + w, y + 18],
                            radius=18, fill=(91, 157, 255, 255))

    if size != S:
        img = img.resize((size, size), Image.LANCZOS)
    buf = io.BytesIO()
    img.save(buf, "PNG", optimize=True)
    return buf.getvalue()


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--data", default=str(HERE / "data"))
    ap.add_argument("--out", default=str(HERE / "dist" / "index.html"))
    a = ap.parse_args()

    items = load_items(Path(a.data))
    if not items:
        print("[!] data/ 下没有数据，先跑 fetch_xxt.py")
        return 1

    rows = build_rows(items, days=365, past_days=60)

    hw, exam = [], []
    for r in rows:
        is_exam = r["kind"] == "考试"
        rec = {
            "course": r["course"],
            "title": r["title"],
            "due": r["begin"].strftime("%Y-%m-%d %H:%M"),
            # 考试用结束时间算「还剩多久」，作业看截止点
            "end": r["finish"].strftime("%Y-%m-%d %H:%M") if is_exam else "",
            "kind": r["kind"],
            "status": r["status"],
            "url": r["url"],
        }
        (exam if is_exam else hw).append(rec)

    payload = {
        "updated": datetime.now(TZ).strftime("%Y-%m-%d %H:%M"),
        "hw": hw,
        "exam": exam,
    }
    blob = json.dumps(payload, ensure_ascii=False).replace("</", "<\\/")

    icon_b64 = base64.b64encode(make_icon(180)).decode()
    logo_b64 = icon_b64
    try:
        import io
        from PIL import Image
        la = HERE / "web-assets" / "xiaojian_avatar.png"
        if la.exists():
            img = Image.open(la).convert("RGBA").resize((96, 96), Image.LANCZOS)
            ib = io.BytesIO()
            img.save(ib, "PNG", optimize=True)
            logo_b64 = base64.b64encode(ib.getvalue()).decode()
    except Exception:                            # noqa: BLE001
        pass
    html = (TEMPLATE.replace("__DATA__", blob)
            .replace("__ICON__", icon_b64)
            .replace("__LOGO__", logo_b64))
    out = Path(a.out)
    out.parent.mkdir(parents=True, exist_ok=True)
    out.write_text(html, encoding="utf-8")

    # 原生 App 读这个（比解析 HTML 干净）
    (out.parent / "data.json").write_text(
        json.dumps(payload, ensure_ascii=False, indent=1), encoding="utf-8")

    # 顺手落一份图标，单独部署时也能用
    try:
        (out.parent / "icon.png").write_bytes(make_icon(512))
    except Exception:                            # noqa: BLE001
        pass

    size = out.stat().st_size / 1024
    print(f"[✓] {out}  ({size:.0f} KB)")
    print(f"    作业 {len(hw)} 项 / 考试 {len(exam)} 项")
    return 0


if __name__ == "__main__":
    sys.exit(main())
