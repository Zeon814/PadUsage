# PadUsage

把安卓平板变成 Windows 电脑的原生监控面板。平板与电脑通过 USB 数据线和 ADB reverse 通信，不需要浏览器、Wi-Fi、spacedesk 或互联网连接。

![PadUsage 真机界面](docs/screenshot.png)

## 功能

- CPU、内存、NVIDIA GPU、网络、磁盘与电脑运行时间
- Codex 工作状态、额度重置倒计时、上下文余量与活动任务
- 平板内置 PowerShell 终端
- 原生 Android 界面，横屏全屏显示
- USB 插入后自动建立连接并打开应用

## 系统要求

电脑：

- Windows 10 或 Windows 11
- [Node.js 18+](https://nodejs.org/)
- 可传输数据的 USB 线

平板：

- Android 6.0（API 23）或更高版本
- 已开启“开发者选项 → USB 调试”
- 部分品牌还需要开启“通过 USB 安装”

NVIDIA GPU 指标依赖显卡驱动附带的 `nvidia-smi`。没有 NVIDIA 显卡时，其他监控功能仍可使用。

## 快速开始

1. 下载仓库，或从 GitHub Actions / Release 获取 `PadUsage.apk`。
2. 用数据线连接平板，在平板上允许这台电脑进行 USB 调试。
3. 在项目目录打开 PowerShell，运行：

```powershell
.\install-usb.ps1
```

脚本会自动：

- 下载 Google 官方 ADB（如果电脑尚未安装）
- 启动本机监控服务
- 安装 APK
- 建立 `adb reverse tcp:8787 tcp:8787` USB 隧道
- 打开 PadUsage

预编译 APK 位于 `android-app\build\PadUsage.apk`。

## 日常使用

运行：

```powershell
.\usb-watcher.ps1
```

保持窗口运行。插入已授权的平板后，脚本会自动建立 USB 隧道并打开 PadUsage。电脑端只监听 `127.0.0.1:8787`，不会把终端暴露到局域网。

也可以仅启动电脑服务：

```powershell
.\start-service.ps1
```

## 从源码构建 APK

需要 JDK 17 或更高版本。运行：

```powershell
.\build-apk.ps1
```

如果未检测到 Android SDK 36，脚本会调用 `setup-android-sdk.ps1`，下载 Google 官方命令行工具并安装所需组件。构建结果为 `android-app\build\PadUsage.apk`。GitHub Actions 也会在每次推送和 PR 时构建 APK artifact。

## 数据与安全

- 所有监控数据都在电脑本机采集，不上传到云端。
- Codex 状态读取当前 Windows 用户的 `.codex/sessions` 本地日志；没有相关日志时显示“未检测到”。
- PowerShell 终端拥有启动电脑服务的 Windows 用户权限。只应将平板授权给可信电脑，并妥善保管已授权设备。
- 服务默认仅绑定环回地址；ADB reverse 让 USB 连接的平板以 `127.0.0.1` 访问它。

## 项目结构

```text
android-app/              原生 Android 源码与预编译 APK
server.js                 Windows 监控与终端服务
install-usb.ps1           首次安装和连接
usb-watcher.ps1           日常 USB 自动连接
setup-adb.ps1             自动准备 ADB
setup-android-sdk.ps1     自动准备 Android 构建工具
build-apk.ps1             无 Gradle APK 构建脚本
```

## 许可

[MIT](LICENSE)
