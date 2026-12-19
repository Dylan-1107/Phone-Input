# 随心控办公室 LAN 修复证据

日期：2026-12-19（UTC+8）
版本：FreeControl 1.4.27
分支：Dylan-1107/suixinkong（未合主线）

## 根因

- 办公室实际运行 `D:\muse\Phone-Input\PhoneInput\PhoneInput.exe`，日志版本 1.4.1，两个实例；不是 `C:\Program Files\FreeControl\FreeControl.exe`。
- 旧版 JVM 参数 `phoneinput.peers=100.71.135.82,100.106.229.121,100.76.53.1,192.168.1.246` 导致发现器不启动，并在 UDP 接收层静默过滤白名单外地址。日志中 02:24:30 旧进程抢占端口，02:25:43 旧 1.4.1 启动。
- 主人手机截图对应地址 `192.168.1.246` 被这个安装实例写成精确许可地址，但实际 Tailscale 设备近期离线；这不能代替 Wi-Fi 局域网入站路径。
- `192.168.1.0/24` 到 `100.100.100.100` 的 Tailscale 路由 metric 0 抢过本地直连，以太网地址 `192.168.1.216` 未变。
- 防火墙配置文件均关闭；已有 UDP 5823 入站 Allow 规则未明确绑定程序。已新增并核验 `FreeControl UDP 5824 LAN discovery`：只允许 `C:\\Program Files\\FreeControl\\FreeControl.exe` 在 Domain/Private/Public 配置接收入站 UDP 5824；未更改防火墙配置文件开关。

## 改动

- `composeApp/src/desktopMain/kotlin/app/phoneinput/desktop/net/OfficeRelay.kt`：发现专用的本机子网判定随 DHCP 地址刷新；精确 `phoneinput.peers` 对音频/控制仍不放宽，回环来源也必须在已配置时精确匹配；拒绝时记录原因。
- `DiscoveryResponder.kt`：局域网内响应 Discover/Announce。
- `UdpListener.kt`、`StreamServer.kt`：监听异常退出后由健康检查重绑；清除旧 UDP 会话，用户要求的控制需新握手；若 socket/线程卡死报清楚，不显示假健康。
- `DesktopController.kt`：监听错误呈现在既有 serverError 横幅。
- `OfficeAccessTest.kt`、`StreamServerTest.kt`：纯数据验证前缀及已配置时 loopback 不绕过白名单、真实 loopback 断线重绑/旧会话清理/重连。
- `composeApp/build.gradle.kts`：默认构建版本升至 1.4.27（收紧 loopback 白名单处理）。
- `docs/office-lan-repair-20261219.md`：设计与完成标准。

## 验证

- `./gradlew :composeApp:desktopTest :composeApp:packageMsi :composeApp:packageExe`（安全修复版）：BUILD SUCCESSFUL；138 tests completed，0 failed；最终 MSI/EXE 为 1.4.27。
- `composeApp/build/compose/binaries/main/msi/FreeControl-1.4.27.msi`、`composeApp/build/compose/binaries/main/exe/FreeControl-1.4.27.exe`：安全修复版构建成功。
- 1.4.27 MSI 标准升级返回 0，Windows Installer 记录 `1.4.27` 安装成功；安装文件 `C:\Program Files\FreeControl\FreeControl.exe` 的 FileVersion/ProductVersion/ProductName 核实为 1.4.27 / FreeControl。
- Run 启动项为 `"C:\Program Files\FreeControl\FreeControl.exe" --tray`；桌面/开始菜单入口已指向此程序。停止旧 PhoneInput 双进程后，1.4.27 两个进程运行，UDP 5823/5824 和 TCP 5825/5826 均监听。
- 办公网段增加持久路由 `192.168.1.0/24` 本地以太网 metric 1，并将 Tailscale 的相同前缀 metric 调至 500；`Find-NetRoute 192.168.1.246` 返回 `192.168.1.216 / 以太网`。其他 Tailscale 100.* 路由未改。
- 最终安装版 1.4.27 实测：向 `192.168.1.216:5824` 发 Discover nonce `0x4f464627`，收到源 `192.168.1.216:5824` 的 Announce，nonce 匹配且音频端口 5823；日志 `04:06` 显示启动版本 1.4.27。
- 进程 `FreeControl.exe` 正常响应，UDP 5823/5824 监听且新版 UDP 5824 规则启用。

## 未验项

- 自动安全复核指出修复提交的 loopback 白名单例外，已收紧并在 1.4.27 增加回归测试。1.4.27 已构建和升级安装到办公室，实际 FileVersion/ProductVersion 已重验为 1.4.27。
- 项目记忆流水：按要求调用 `D:/muse/project-memory/tools/pm.py log`，工具因记忆仓 `main` 与 `origin/main` 分叉而阻止写入（本地 ahead 1、behind 9）。遵守工具停止指令，未手改记忆仓、未 push；log 未写入，需记忆仓总管先收敛分叉后补录。
- 主人手机当前不在 `adb devices` 中，用户标识 Xiaomi 17 显示 offline（last seen 2d ago）。未能抓手机端版本，也未能从真机 Wi-Fi 广播、验证列表显示及 Hello/Ping 全链路。必须主人真机验收，不能宣称手机端已连接成功。
- Windows 防火墙 Domain/Private/Public profiles 当前均关闭。本机协议栈 Discover/Announce 与 5824 专用入站规则已验证，但跨主机到主人手机的 Wi-Fi 发现及连接未验。
- 1.4.27 MSI 是本机未签名构建，没有上传 release；手机端版本/更新暂未同步。防火墙入站规则已为新版 UDP 5824 加白，但电脑当前 Domain/Private/Public profiles 全关闭；电脑和手机所在 Wi-Fi 的接入配置及手机可达暂待真机确认。

## 关键机器证据

- 安装日志：`%LOCALAPPDATA%/FreeControl/logs/freecontrol.log`
- MSI 安装日志：`%LOCALAPPDATA%/FreeControl/logs/install-1.4.27-upgrade.log`
- 测试报告：`composeApp/build/reports/tests/desktopTest/index.html`
- 测试 XML：`composeApp/build/test-results/desktopTest/TEST-app.phoneinput.desktop.net.StreamServerTest.xml`
