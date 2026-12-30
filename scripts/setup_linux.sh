#!/usr/bin/env bash
set -euo pipefail

APK_PATH="app/build/outputs/apk/debug/app-debug.apk"
PKG="com.autorefresh.drama"

if [ ! -f "$APK_PATH" ]; then
  echo "[ERROR] 未找到 APK: $APK_PATH"
  exit 1
fi

echo "=== 1. 检查 ADB 设备连接 ==="
adb devices

echo "=== 2. 安装短剧自动过广告助手 APK ==="
adb install -r "$APK_PATH"

echo "=== 3. 预授悬浮窗、通知与省电白名单 ==="
adb shell appops set "$PKG" SYSTEM_ALERT_WINDOW allow || true
adb shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS || true
adb shell dumpsys deviceidle whitelist +"$PKG" || true

echo "=== 4. 尝试激活 Shizuku 服务 ==="
adb shell sh /sdcard/Android/data/moe.shizuku.privileged.api/start.sh || {
  echo "[提示] 若提示找不到 start.sh，请先在手机安装并打开一次 Shizuku App，或使用 Android 11+ 无线调试直接启动。"
}

echo ""
echo "=== 完成！各品牌手机重要提示 ==="
echo "- 小米/红米 (MIUI/HyperOS)：请务必在「开发者选项」开启「USB调试（安全设置）」，并将本 App 与 Shizuku 省电策略设为「无限制」+ 多任务锁定。"
echo "- OPPO/一加/真我 (ColorOS)：请开启「禁止权限监控」。"
echo "- vivo/iQOO (OriginOS)：请开启「USB模拟点击」。"
echo "- 华为/荣耀 (HarmonyOS/MagicOS)：请开启「仅充电模式下允许 ADB 调试」。"
