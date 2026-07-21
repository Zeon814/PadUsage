# PadUsage

把安卓平板变成 Windows 电脑的原生监控面板。平板与电脑通过 USB 数据线和 ADB reverse 通信，不需要浏览器、Wi-Fi、spacedesk 或互联网连接。

![PadUsage 真机界面](docs/screenshot.png)

![PadUsage Codex 控制台](docs/codex-console.png)

![PadUsage Apple Music 窗口](docs/apple-music.png)

## 功能

- CPU、内存、NVIDIA GPU、网络、磁盘与电脑运行时间
- 独立 Apple Music 窗口：客户端封面、当前歌曲、歌手、平滑播放进度和播放控制
- 自动匹配并滚动高亮时间同步歌词
- 独立 Codex 控制台：查看和切换对话、切换模型、发送消息、停止任务
- 平板审批中心：允许一次、本次会话允许或拒绝命令、文件修改与权限请求
- Codex 额度与上下文余量
- 原生 Android 界面，横屏全屏显示
- USB 插入后自动建立连接并打开应用

## 系统要求

电脑：

- Windows 10 或 Windows 11
- [Node.js 18+](https://nodejs.org/)
- 可传输数据的 USB 线
- 使用 Codex 控制台时，需要已安装并登录 [Codex CLI](https://developers.openai.com/codex/cli/)
- 使用音乐窗口时，需要 Windows 版 Apple Music；系统媒体会话不可用时会自动从 Apple Music 窗口读取歌曲、进度和控制状态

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

保持窗口运行。插入已授权的平板后，脚本会自动建立 USB 隧道并打开 PadUsage。电脑端只监听 `127.0.0.1:8787`，不会向局域网开放监控接口。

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
- Codex 控制台通过电脑上已登录的 Codex CLI 与实验性 `codex app-server` 通信，不需要在 APK 内保存 API Key。
- Apple Music 歌词由 [LRCLIB](https://www.lrclib.net/) 匹配；查询时会向 LRCLIB 发送歌曲名、歌手名和时长。封面优先从客户端读取；窗口最小化且系统媒体会话不可用时，会按歌曲名、歌手名和时长严格匹配 Apple 公共目录封面。
- 只有从 PadUsage 控制台发起的 Codex 回合，其审批请求才会出现在平板审批中心；Codex 桌面应用中已经运行的独立回合仍由桌面应用审批。
- `codex app-server` 仍是实验性接口，升级 Codex CLI 后如果协议变化，需要同步更新 PadUsage。
- 服务默认仅绑定环回地址；ADB reverse 让 USB 连接的平板以 `127.0.0.1` 访问它。

## 项目结构

```text
android-app/              原生 Android 源码与预编译 APK
server.js                 Windows 本地监控服务
codex-bridge.js           Codex app-server 本地桥接器
apple-music.ps1           Windows Apple Music 媒体会话读取与控制
apple-music-uia.ps1       Apple Music 窗口直读与控制降级通道
install-usb.ps1           首次安装和连接
usb-watcher.ps1           日常 USB 自动连接
setup-adb.ps1             自动准备 ADB
setup-android-sdk.ps1     自动准备 Android 构建工具
build-apk.ps1             无 Gradle APK 构建脚本
```

## 许可

[MIT](LICENSE)
