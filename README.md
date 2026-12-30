# 短剧自动过广告助手（Android + Shizuku + 离线 OCR）

纯非侵入式（**不逆向、不解包、不修改微信或任何小程序**）的 Android 独立应用，基于 **Shizuku（`uid 2000` ADB 权限直通）** 与 **端侧 100% 离线中文 OCR（ML Kit Bundled Chinese `16.0.1`）**，同时支持两类用户：

- **模式 A：前台看剧辅助模式** — 正片自然播放零打扰，识别底部广告倒计时（如 `3秒后可上滑看短剧 ↑`）归零后在安全区自动上滑下一集，避开底部广告按钮和小米全面屏手势白条；误触跳出自动返回（限次）、手动切回微信聊天自动暂停。
- **模式 B：后台挂机刷时长模式** — 将当前短剧小程序独立 Task 迁入隐藏虚拟副屏（`VirtualDisplay` + `ImageReader`）继续播放，主屏自由使用其他 App（包括微信聊天与语音通话）；支持**单小程序精准禁声**（绝不修改全局媒体音量键）、定时自动停止、低电量保护、窥屏预览、一键拉回主屏与纯黑 AMOLED 防烧屏页。

## 目录结构

- `app/`：Android Kotlin Gradle 工程（编译产物：`app/build/outputs/apk/debug/app-debug.apk`）
- `server/`：开发方轻量自托管匿名兼容性诊断接收服务（Python FastAPI + SQLite）
- `scripts/`：Windows / Linux 一键 ADB 安装与 Shizuku 激活脚本

## 一、手机端安装与激活（PC 仅首次需要）

1. 在手机安装官方开源 **Shizuku** App 并开启开发者选项与 USB 调试。
2. 连接电脑后运行：
   - **Windows**：双击 `scripts/setup_windows.bat`
   - **Linux / WSL**：`bash scripts/setup_linux.sh`
3. 各品牌关键设置提醒：
   - **小米 / 红米（MIUI / HyperOS）**：务必开启「开发者选项 → USB调试（安全设置）」（需登录小米账号）；省电策略设为「无限制」并在多任务界面下拉锁定本 App 与 Shizuku。若本机不支持直接分进程静音，可在「声音设置 → 声音助手」开启「多应用媒体音调节」并单独拉低微信音量。
   - **OPPO / 一加 / 真我（ColorOS）**：开启「禁止权限监控」。
   - **vivo / iQOO（OriginOS）**：开启「USB 模拟点击」。
   - **华为 / 荣耀（HarmonyOS / MagicOS）**：开启「仅充电模式下允许 ADB 调试」。

## 二、零服务器免费在线更新（Gitee / GitHub Releases / 静态 JSON）

无需购买或维护服务器，在本地 `local.properties`（参考 [local.properties.example](local.properties.example)）任填一项或多项即可打包进 APK（自动按顺序容灾切换）：

```properties
# 国内直连推荐：Gitee 仓库（用户名/仓库名）
update.gitee.repo=your-name/your-repo
# GitHub 仓库（用户名/仓库名）
update.github.repo=your-name/your-repo
# 或任意托管的静态 JSON 文件（示例见 release/latest.json.example）
update.manifest.url=https://your-host.example.com/latest.json
```

每次发版只需在 Gitee / GitHub 新建一个更高版本号的 Release（如 `v1.2.0`）并上传 APK，或在 GitHub 推送 `git tag v1.2.0 && git push --tags`（已内置 [.github/workflows/release-apk.yml](.github/workflows/release-apk.yml) 自动编译发布）。所有用户打开 App 或点击「检查更新」即可收到弹窗提醒。

## 三、可选自托管诊断接收服务（对普通用户完全无感）

普通用户界面中**不显示任何服务器地址或 API Key 输入框**。发版前由开发者在本地 `local.properties`（参考 `local.properties.example`，不提交 git）写入两行即可自动打包进 APK：

```properties
telemetry.server.url=https://你的诊断服务地址
telemetry.api.key=可选的API_Key
```

如需在真机上临时切换测试地址，可连续点击 App 顶部标题 **5 次** 打开隐藏的开发者配置弹窗。

用户仅在**明确勾选「遇到问题自动匿名反馈」**后才会静默上传脱敏诊断信息（不含截图、微信聊天、账号或硬件识别码）。

```bash
cd server
# 本地启动（默认端口 8000，SQLite 存储在 server/data/compat_reports.db）
bash start.sh
```

常用接口：
- `POST /api/v1/compat-reports` & `GET /api/v1/compat-reports/export?format=markdown`：设备体检报告
- `POST /api/v1/bug-reports` & `GET /api/v1/bug-reports/export?format=markdown`：运行时异常日志汇总
- `POST /api/v1/app-version/latest`：发布新版本（App 启动时自动检测并弹窗通知用户更新）

发布新版本示例：
```bash
curl -X POST http://127.0.0.1:8000/api/v1/app-version/latest \
  -H "Content-Type: application/json" \
  -H "X-API-Key: 你的API_Key" \
  -d '{"version_code":3,"version_name":"1.2.0","changelog":"优化稳定性","download_url":"https://example.com/app-v1.2.0.apk","force_update":false}'
```
