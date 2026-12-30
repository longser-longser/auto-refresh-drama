@echo off
chcp 65001 >nul
setlocal
set PKG=com.autorefresh.drama
set APK_SRC=%~dp0..\app\build\outputs\apk\debug\app-debug.apk
if not "%~1"=="" set APK_SRC=%~1
set APK_TMP=%TEMP%\auto-refresh-drama.apk

if not exist "%APK_SRC%" (
    echo [ERROR] 未找到 APK: %APK_SRC%
    pause
    exit /b 1
)

echo === 1. 检查 ADB 设备连接 ===
adb devices

echo === 2. 复制 APK 到本地临时目录并安装到手机 ===
copy /Y "%APK_SRC%" "%APK_TMP%" >nul
if errorlevel 1 (
    echo [ERROR] 复制 APK 失败: %APK_SRC%
    pause
    exit /b 1
)

adb install -r "%APK_TMP%"
if errorlevel 1 (
    echo [ERROR] 安装失败，请确认：
    echo   1) 手机已解锁并允许 USB 调试；
    echo   2) 小米/红米手机已开启「开发者选项 -^> USB安装」并点击手机弹窗「继续安装」。
    del /F /Q "%APK_TMP%" >nul 2>&1
    pause
    exit /b 1
)
del /F /Q "%APK_TMP%" >nul 2>&1

echo === 3. 预授悬浮窗、通知与省电白名单 ===
adb shell appops set %PKG% SYSTEM_ALERT_WINDOW allow
adb shell pm grant %PKG% android.permission.POST_NOTIFICATIONS
adb shell dumpsys deviceidle whitelist +%PKG%

echo === 4. 尝试激活 Shizuku 服务 ===
adb shell sh /sdcard/Android/data/moe.shizuku.privileged.api/start.sh

echo.
echo === 完成！各品牌手机重要提示 ===
echo - 小米/红米 (MIUI/HyperOS): 请在「开发者选项」开启「USB调试（安全设置）」，并将本 App 与 Shizuku 设为省电「无限制」+ 多任务锁定。
echo - OPPO/一加/真我 (ColorOS): 请开启「禁止权限监控」。
echo - vivo/iQOO (OriginOS): 请开启「USB模拟点击」。
echo - 华为/荣耀 (HarmonyOS/MagicOS): 请开启「仅充电模式下允许 ADB 调试」。
pause
