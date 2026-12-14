@echo off
chcp 65001 >nul
setlocal
cd /d "%~dp0"

echo ============================================
echo   学习通待办 - 一键更新
echo ============================================
echo.

where python >nul 2>nul
if errorlevel 1 (
    echo [X] 没找到 python，先装 Python 3.10+
    pause & exit /b 1
)

echo [1/3] 抓学习通数据（作业 / 考试）...
python scripts\fetch_xxt.py --via xxt
if errorlevel 1 (
    echo.
    echo [!] 抓取失败。检查：
    echo     1. config.json 里的手机号 / 密码
    echo     2. xxt 补丁是否还在： python scripts\patch_xxt.py --check
    pause & exit /b 1
)

echo.
echo [2/3] 生成手机 App...
python scripts\build_app.py

echo.
echo [3/3] 生成日历文件...
python scripts\run_sync.py

echo.
echo ============================================
echo  完成。下面两种方式在手机上看：
echo    1) 起局域网服务 + 扫码：
echo         python scripts\serve_app.py
echo    2) 直接把 dist\index.html 发到手机打开
echo ============================================
echo.
pause
