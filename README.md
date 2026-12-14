# 学习通 → 手机（日历订阅 + 推送 + App）

把「学习通上还没交的作业 / 没考的试 / 没做完的任务点」搬到手机上：
**系统日历里自动出现截止日期 + 手机锁屏推送提醒**，另附签到类 App 的直装包。

目标：手机端**零安装**也能用（第一条路线），想签到的再装 App（第二条路线）。

---

## 路线总览

| 路线 | 手机端要装什么 | 能看到什么 | 提醒方式 | 折腾度 |
|---|---|---|---|---|
| **A. 日历订阅**（推荐先做） | 不用装，用系统日历 | 作业/考试/任务点截止时间，自动刷新 | 推送（Bark/ntfy）+ 日历事件 | ⭐ |
| **B. 装 App** | 1 个 APK / IPA | 签到、随堂练习、课程活动 | App 内通知 | ⭐⭐ |
| **C. 两个都上** | 1 个 APK | 全部 | 双通道 | ⭐⭐⭐ |

> **为什么签到塞不进日历**：签到是老师当场发起的实时活动，没有「未来某天要签到」这个数据存在，所以只能实时监听 + 立刻推送。作业和考试才有截止时间，才进得了日历。

---

## 路线 A：手机日历订阅（不用装任何 App）

### 原理

```
GitHub Actions（免费机器，每 8 小时跑一次）
   └─ fetch_xxt.py   抓学习通作业/考试/任务点
   └─ run_sync.py    生成 data/chaoxing.ics
   └─ commit 回仓库
                      ↓
手机日历订阅  https://cdn.jsdelivr.net/gh/<你>/<仓库>@main/data/chaoxing.ics
                      ↓
           截止日期自动出现在日历里 + 锁屏提醒
```

### 一次性配置（约 10 分钟）

**1. 建仓库**

在 GitHub 新建一个**私有**仓库，名字随便（比如 `chaoxing-mobile`），把本目录整个推上去：

```bash
cd chaoxing-mobile
git init && git add . && git commit -m "init"
git remote add origin https://github.com/<你的用户名>/chaoxing-mobile.git
git branch -M main && git push -u origin main
```

> 私有仓库也能订阅日历，但 jsDelivr 对私有仓库支持不好。**想省事就直接建公开仓库**——ics 里只有课程名和作业名，没有账号密码。真要私有，就用 `https://raw.githubusercontent.com/<你>/<仓库>/main/data/chaoxing.ics`（国内可能慢）。

**2. 配 Secrets**（仓库 → Settings → Secrets and variables → Actions → New repository secret）

| Name | 值 | 说明 |
|---|---|---|
| `XXT_PHONE` | 手机号 | 学习通登录用 |
| `XXT_PASSWORD` | 密码 | |
| `BARK_URL` | `https://api.day.app/你的KEY` | 可选，iOS 推送 |
| `NTFY_TOPIC` | `https://ntfy.sh/你的自定义topic` | 可选，安卓推送 |

**3. 手动跑一次**

仓库 → Actions → `sync-chaoxing` → Run workflow。跑完 `data/chaoxing.ics` 会出现在仓库里，打开确认里面有你的作业。

**4. 手机加订阅日历**

- **iPhone**：设置 → 日历 → 账户 → 添加账户 → 其他 → **添加已订阅的日历** → 粘贴
  `https://cdn.jsdelivr.net/gh/<你>/<仓库>@main/data/chaoxing.ics`
  → 再进 设置 → 日历 → 账户 → 获取新数据 → **每 15 分钟**
- **Android（Google 日历）**：日历 App → 左上菜单 → 设置 → 添加日历 → **来自网址** → 粘贴同一链接
- **Android（国产 ROM）**：多数系统日历支持"订阅日历/URL 导入"；不支持的话用 Google 日历挂着。

### 5. 配推送（真正叫醒你的那一环）

日历订阅的提醒偏弱，**推送才是主力**：

- **iOS**：App Store 装 **Bark**，把 App 里给的 `https://api.day.app/xxxx` 填进 `BARK_URL`
- **Android**：装 **ntfy**，订阅一个只有你知道的 topic（比如 `chaoxing-8f3k2m`），填 `https://ntfy.sh/chaoxing-8f3k2m`

之后每次有新作业/新考试，`notify_diff.py` 只推**新增的那几条**，不刷屏。

---

## 路线 B：装 App（要签到 / 要看随堂练习就走这条）

### Android —— 直接装，开箱能用

| App | 直装包 | 干什么 |
|---|---|---|
| **CourseHelper 1.2.6** | [`arm64-v8a.apk`](https://github.com/AneryCoft/course_helper/releases/download/v1.2.6/CourseHelper_1.2.6_arm64-v8a.apk)（99% 的手机用这个）<br>[`armeabi-v7a.apk`](https://github.com/AneryCoft/course_helper/releases/download/v1.2.6/CourseHelper_1.2.6_armeabi-v7a.apk)（老机型） | 学习通 + 雨课堂课程管理、**签到、随堂练习** |
| **ChaoxingSignFaker 1.20.1** | [`app-release.apk`](https://github.com/aquamarine5/ChaoxingSignFaker/releases/download/1.20.1-stable/app-release.apk) | 全类型签到：滑动验证码、人脸、位置、二维码、拍照，支持多账号 |

装之前把「未知来源安装」打开。两个都开源、GPL/AGPL，装完用学习通账号登录即可。

> 想让作业/考试截止直接弹系统通知（不用日历）：[dev.chaoxingdeadline](https://github.com/Xposed-Modules-Repo/dev.chaoxingdeadline) 是 LSPosed 模块，需要 **root**，普通人别折腾。

### iOS —— 能装，但要自签

CourseHelper 官方发的是**未签名 IPA**：
[`CourseHelper_1.2.6_unsigned.ipa`](https://github.com/AneryCoft/course_helper/releases/download/v1.2.6/CourseHelper_1.2.6_unsigned.ipa)

签名方式三选一：

1. **Sideloadly / AltStore**（Windows 上装，免费 Apple ID，7 天到期要重签）
2. **TrollStore**（仅特定 iOS 版本，装了就能永久用，最舒服）
3. 有开发者账号就 Xcode 直接跑

不想折腾签名 → **iOS 就走路线 A**，日历订阅 + Bark 推送，效果其实更好。

---

## 手机 App

`dist/index.html` 是一个 **29 KB 单文件应用**（数据 + 图标全内嵌，可离线）：
顶部两个 tab「作业 / 考试」，点开就是没完成的那几项，**按截止时间从近到远**，
带「剩 8 小时 / 剩 17 天」倒计时，逾期标红置顶，点卡片直接跳学习通页面。

### 装到手机（推荐：局域网 + 添加到主屏幕）

```powershell
python scripts\serve_app.py
```

终端会打印一个地址和二维码：

```
手机（同一 WiFi）打开：  http://192.168.1.3:8080/
```

手机扫码 → 浏览器打开 → 菜单里选「**添加到主屏幕 / 添加到主屏**」→
桌面多一个蓝色清单图标，点开是全屏无地址栏的，跟原生 App 一样。

> Windows 第一次启动会弹防火墙，选「允许访问」。
> 电脑关机/断网后这个地址失效——想 7×24 就把它丢到任意静态托管上（数据里只有课程名和作业名）。

### 装到手机（备用：直接传文件）

把 `dist/index.html` 用微信/QQ 传给自己 → 手机点开 → 选「用浏览器打开」。
能看，但没法加到桌面（因为 `file://` 不允许）。

### 更新数据

```powershell
python scripts\fetch_xxt.py --via xxt   # 重新抓
python scripts\build_app.py             # 重新打包 App
```

或者直接双击 `run-local.bat`，一次做完抓取 + App + 日历三件事。

App 顶部会显示 `更新于 2026-12-14 12:56`，看到时间旧了就跑一次。

## 输出长什么样

一条命令看清「还有什么没干、哪个最急」，**按截止时间从近到远排，逾期单独置顶**：

```
共 7 项没完成 —— 24 小时内 1 项，7 天内 4 项，已逾期 1 项

🔴 已过期（1）
   12-10 23:59  📝 【中国近现代史纲要】第5章 章节测验          逾期 3 天 12 小时

🟠 24 小时内（1）
   12-14 23:00  📝 【高等数学A】第7章 定积分应用               剩 10 小时

🟡 3 天内（2）
   12-16 09:00  🎓 高等数学A 期末考试                          剩 1 天 22 小时
   12-16 14:00  📝 【线性代数】期中测试（补交）                剩 2 天 1 小时

🟢 7 天内（1）
   12-18 22:00  📝 【大学英语】Unit 8 Writing Task             剩 4 天 9 小时

⚪ 更晚（2）
   12-26 14:00  🎓 大学英语 口语测试                           剩 12 天 1 小时
   01-08 23:59  📝 【计算机基础】课程设计大作业                剩 25 天 11 小时
```

排序规则：

- **分 5 档**：已过期 / 24 小时内 / 3 天内 / 7 天内 / 更晚。档内一律按时间升序。
- **已过期单独置顶**，而且「刚过期的」排最前（还能补救的先看到）。
- 倒计时精确到小时，`12-16 09:00` 和 `12-16 14:00` 会显示成「1 天 22 小时 / 2 天 1 小时」，差 5 小时一眼能看出来，不会被抹成「都是 1 天」。
- 作业看到「截止」，考试看到「考完」才算过。
- 生成的 `chaoxing.ics` 里 `VEVENT` 也是同一个顺序，日历打开就是最早到期的在最上面。

## 首次安装（Windows，约 3 分钟）

```powershell
# 1) 装依赖（只要 CLI，PySide6/windows-toasts 那些桌面 GUI 依赖不用装）
python -m pip install requests pycryptodome

# 2) 装 xuexitong-cli（从 GitHub 拉 zip 解压后）
python -m pip install --no-deps <解压出来的 xuexitong-cli 目录>

# 3) 打两个必需的补丁 ← 不打的话一条数据都拿不到
python scripts\patch_xxt.py

# 4) 配凭据
copy config.example.json config.json    # 打开填手机号 / 密码
```

### 为什么必须打补丁

| 补丁 | 不打会怎样 |
|---|---|
| `client.py`：fid 来源 | 学校走统一认证时（黑龙江大学、以及大量 985/211），`i.chaoxing.com/base` 会 302 到 `passport2.<学校>.edu.cn`，页面里没有 fid → 报「无法从 /base 页面解析 fid」，课程/作业/考试**全线死掉**。其实登录响应的 cookie 里本来就带 fid，直接用就行。 |
| `cli.py`：`--course` 默认值 | 默认值是空串 `""`，而 `cmd_hw` 的校验是 `if a.course is not None and not a.course.strip()` → **不传参数反而报「--course 关键词不能为空」直接退出**。改成 `None` 即可。 |

两个补丁都是幂等的，`--check` 看状态，`--revert` 还原，改之前会留 `.py.bak`。

## 本地跑

```bash
# 一次性：装抓取器（已在本机验证可用）
#   python -m pip install requests pycryptodome
#   python -m pip install --no-deps <xuexitong-cli 源码目录>

# 1) 配凭据（二选一）
#    A. 环境变量（推荐）
#       set CHAOXING_PHONE=138xxxxxxxx
#       set CHAOXING_PASSWORD=你的密码
#    B. 项目根目录放 config.json（照 config.example.json 填）

# 2) 抓数据
python scripts/fetch_xxt.py --via xxt      # 走 xuexitong-cli，最稳
python scripts/fetch_xxt.py --via clip     # 兜底：网页复制表格，永不失效

# 3) 看结果（只打印，不写文件）
python scripts/run_sync.py --list

# 4) 生成手机订阅用的日历
python scripts/run_sync.py --days 120 --alarms 24,2

# 5) 推一次
set BARK_URL=https://api.day.app/你的KEY
python scripts/notify_diff.py --force
```

不想敲命令就双击 `run-local.bat`。

常用参数：

| 参数 | 作用 |
|---|---|
| `--days 120` | 往后看多少天 |
| `--past-days 30` | 逾期多少天内还继续列出来（默认 30） |
| `--alarms 24,2` | 日历里提前几小时提醒 |
| `--list` | 只在终端看，不生成文件 |

---

## 文件说明

```
chaoxing-mobile/
├─ .github/workflows/sync.yml   定时抓取（每天 3 次）
├─ scripts/
│  ├─ fetch_xxt.py              抓取层：xxt 命令行 / HTTP / 剪贴板
│  ├─ run_sync.py               → .ics（自动过滤已完成、去重、多级提醒）
│  └─ notify_diff.py            只推新增项：Bark / ntfy / 企业微信 / Telegram
├─ data/                        运行时产物（已 gitignore 掉快照）
│  ├─ homework.json  exam.json  tasks.json     抓下来的原始数据
│  ├─ chaoxing.ics                            手机订阅这个
│  └─ clipboard.txt                           --via clip 用
├─ docs/sample/                 示例数据 + 生成好的 ics，可直接打开看效果
└─ run-local.bat                Windows 一键
```

先想看看成品长什么样：用浏览器打开 `docs/sample/chaoxing.demo.ics` 就是最终效果（4 条未完成、2 条已完成被自动过滤掉）。

## 已知边界

1. 学习通接口的 `enc`/`_d` 是 AES 加密的，官方改版就会断。断了的典型表现：`data/*.json` 是空数组。修复顺序：先试 `--via xxt`（作者跟得最勤），再 `--via clip`。
2. `run_sync.py` 会**跳过状态含「已完成/已提交/已批阅」**的条目，所以日历里只剩你要干的活。
3. ics 的 `VALARM` 在订阅日历里不一定被系统完全尊重（iOS 尤其挑），所以别指望日历提醒，**推送才是准的**。
4. `jsDelivr` 有缓存，最长约 12 小时；急的话看 `raw.githubusercontent.com` 的链接，或加 `?v=$(date)`。
