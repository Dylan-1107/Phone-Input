# 随心控（FreeControl）1.4.25

正式更名「随心控 / FreeControl」，并换上主人拍板的新图标（悬浮半球语音球）。

## 本次更新

- **正式更名**：应用名、窗口标题、托盘、安装包名、关于页和更新提示统一为随心控 / FreeControl；不再合并或跟随官方 1.5.0 更新。
- **新图标全尺寸**：桌面端、手机端、平板端、托盘、安装包和快捷方式全部换成新图标。
- **更新链路修复**：继续走 OuO1107/Phone-Input 的 Release；更新器支持 `FreeControl-*` 新附件名并兼容旧 `PhoneInput-*` / `suixinkong-*` 命名，下载后按 `SHA256SUMS.txt` 校验，固定落到用户更新目录。GitHub API 限流或不可用时自动从 Release 页面兜底；Windows 版跟随系统代理，避免直连 GitHub 过慢。
- **自动连接电脑**：已配对电脑并行探测，谁先应答连谁；单台短超时，不阻塞其他电脑；优先当前局域网设备，并按网络记住上次成功连接的电脑。回家自动连家里、到办公室自动连办公室，无需手动打断。
- **版本**：1.4.25。旧的 1.4.23 APK 是 debuggable 构建（自更新关闭），需要手动覆盖安装一次 1.4.25；之后可在软件内自动更新。

## 下载

| 平台 | 文件 |
|---|---|
| Android 8.0+ | `FreeControl-1.4.25.apk` |
| Windows 10/11 | `FreeControl-1.4.25.msi` 或 `FreeControl-1.4.25.exe` |
| Linux (Debian / Ubuntu) — beta | `freecontrol_1.4.25_amd64.deb` |
| Linux (Fedora / openSUSE) — beta | `freecontrol-1.4.25.x86_64.rpm` |

校验文件：`SHA256SUMS.txt`。安装包未签名，Windows 如提示“Windows 已保护你的电脑”，请点“更多信息 → 仍要运行”。

## 兼容说明

用户可见处统一为随心控 / FreeControl；`app.phoneinput` 包名、`phoneinput://` 链接、`PhoneInputProtocol`、协议魔数、`X-PhoneInput-Path`、旧升级 UUID、Windows 注册表值名 `PhoneInput` 等内部标识保留，确保旧版能检测到新版、覆盖安装保留设置且新旧设备可互通。旧日志目录 `%LOCALAPPDATA%\PhoneInput` 仅作兼容回退，新日志在 `%LOCALAPPDATA%\FreeControl\logs\freecontrol.log`。
