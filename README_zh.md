<p align="center">
  <img src="https://socialify.dev/walden-oss/app/image?name=0&amp;owner=0&amp;language=1&amp;custom_language=Kotlin&amp;description=1&amp;custom_description=Walden&amp;font=Inter&amp;pattern=Overlapping%20Hexagons&amp;theme=Auto&amp;logo=data%3Aimage%2Fsvg%2Bxml%3Bbase64%2CPHN2ZyB4bWxucz0iaHR0cDovL3d3dy53My5vcmcvMjAwMC9zdmciIHZpZXdCb3g9IjAgMCAxMDggMTA4Ij48cmVjdCB3aWR0aD0iMTA4IiBoZWlnaHQ9IjEwOCIgcng9IjI1IiBmaWxsPSIjMTkyMDM5Ii8%2BPHBhdGggZD0iTTI1IDQzVjMyYzAtNSA0LTkgOS05aDI3YTkgOSAwIDAgMSA5IDl2NGgtN3YtNGEyIDIgMCAwIDAtMi0ySDM0YTIgMiAwIDAgMC0yIDJ2MTFaIiBmaWxsPSIjNzdkOGM4Ii8%2BPHBhdGggZmlsbD0iI2M1ZDFmZiIgZmlsbC1ydWxlPSJldmVub2RkIiBkPSJNNDIgMzhoMzRhOCA4IDAgMCAxIDggOHYyOWE4IDggMCAwIDEtOCA4SDQyYTggOCAwIDAgMS04LThWNDZhOCA4IDAgMCAxIDgtOFptMCA3Yy0uNiAwLTEgLjQtMSAxdjI5YzAgLjYuNCAxIDEgMWgzNGMuNiAwIDEtLjQgMS0xVjQ2YzAtLjYtLjQtMS0xLTFaIi8%2BPHBhdGggZD0ibTQ4IDU1IDQtNCAxMCA5LTEwIDktNC00IDYtNVptMTYgOWg4djVoLThaIiBmaWxsPSIjZWZmM2ZmIi8%2BPC9zdmc%2B" alt="Walden 与 Kotlin" width="820">
</p>

<p align="center"><a href="README.md">English</a> &nbsp; 简体中文</p>

<p align="center">
  <a href=".github/workflows/dev.yml"><img src="https://img.shields.io/badge/CI-Android%20build-5856D6?style=for-the-badge" alt="构建流程"></a>
  <img src="https://img.shields.io/badge/Android-14%2B-3DDC84?style=for-the-badge&amp;logo=android&amp;logoColor=white" alt="Android 14 及以上">
  <img src="https://img.shields.io/badge/ABI-4%20targets-5865F2?style=for-the-badge" alt="ARM64、ARMv7、x86 和 x86-64">
  <a href="LICENSE"><img src="https://img.shields.io/badge/License-GPL--2.0--or--later-blue?style=for-the-badge" alt="GPL-2.0-or-later"></a>
</p>

Walden 在 Android 上运行 Linux 终端和 Wayland 应用。可以从最小镜像起步，
按预设安装桌面，也可以接入已有的 Chroot。

> 名字来自梭罗的《瓦尔登湖》。Walden 让 Android 平板也能运行专业课所需的 Linux 工具。

## 功能

### 容器与预设

- 下载经过 SHA-256 校验的 Fedora、Alpine、Ubuntu、Debian 等发行版镜像，
  也可以导入本地归档或接入已有 Chroot。
- 使用免 root 的 Termux PRoot，或在 ARM64 上授权使用 Chroot。兼容的托管
  rootfs 可在两种运行方式之间切换。容器可单独覆盖全局设置，并分别进入普通用户和
  管理终端。PRoot 二进制可在内置版本与更新版本间切换。
- 用预设安装软件包、写入配置文件，并在工作台添加终端或 Wayland 启动按钮。
  在应用里编辑启动动作、查看未通过的就绪检查，或按安装清单重置托管容器。

### Wayland 与 GPU 驱动

- 在 Android Surface 上运行 Niri 等完整 Wayland 桌面，也可直连单个
  Wayland 应用。可调客户端分辨率、方向、目标刷新率、帧率上限和缓冲区。
- 支持共享内存输出。兼容的 PanVK 构建可将渲染用的 Android Hardware Buffer
  直接交给 Android 显示。可按发行版与 ABI 匹配 Mesa 发布包、手动导入驱动，
  或沿用容器里的驱动。
- 在调试页对比 SHM、AHB、EGL 和 Vulkan 路径，查看帧耗时和缓冲区计数，
  并将探针配置导出为 JSON。

### 键盘、触控与输入法

- 在完整的 ANSI 104 键布局上重映射实体键盘，也能配置媒体键和系统键。
  按下实体键即可定位，再指定输出或忽略该键。可选的无障碍转发能捕获 Android
  交给应用的更多快捷键。
- 切换直接触控、模拟触屏和触控板模式，可配置鼠标捕获、滚动方向、手写笔和
  Android 返回键。兼容的 Wayland 应用可通过 Android 输入法进行文字组合输入。

### 终端与外观

- 内置 256 色 PTY 终端，可运行交互式命令和 TUI，支持鼠标事件、Kitty 键盘协议、
  双指缩放和全屏。程序可通过 OSC 设置背景和上报进度。历史会话日志保留 ANSI 颜色，
  也可以导出。
- 终端配色可跟随应用的 Monet 主题、预览在线 iTerm2 配色，或保存自定义方案，分别编辑
  16 个 ANSI 颜色、背景色和光标色。可下载 Nerd Fonts，并为中日韩文字和符号
  安排字体回退顺序。

### Android 设备桥接

- Walden 窗口获得焦点时可同步纯文本剪贴板。Linux 会话可使用 Android 音频路由、
  麦克风和相机，也能向支持的程序传递已授权 USB 设备的文件描述符。
- 在会话独立的 System D-Bus 上，通过只读的 NetworkManager、BlueZ 和 UPower
  接口提供 Android 的 Wi-Fi、蓝牙与电池状态。授权 Shizuku 后，免 root 的
  PRoot 也可读取 CPU 统计。

### 实机截图

<table>
  <tr>
    <td width="50%"><a href="assets/screenshots/terminal-appearance.png"><img src="assets/screenshots/terminal-appearance.png" alt="终端外观页的 ANSI 调色板与 Nerd Font 实时预览" width="420"></a><br>终端配色与字体</td>
    <td width="50%"><a href="assets/screenshots/terminal-neovim.png"><img src="assets/screenshots/terminal-neovim.png" alt="Fedora 工作台终端内运行的 Neovim" width="420"></a><br>Fedora 内运行 Neovim</td>
  </tr>
  <tr>
    <td width="50%"><a href="assets/screenshots/keyboard-mapping.png"><img src="assets/screenshots/keyboard-mapping.png" alt="实体键盘映射页选中了左 Super 键" width="420"></a><br>实体键盘映射</td>
    <td width="50%"><a href="assets/screenshots/container-preset.png"><img src="assets/screenshots/container-preset.png" alt="Fedora 与 Niri 预设的安装预览，已选择 PRoot" width="420"></a><br>Fedora 桌面预设</td>
  </tr>
</table>

## 快速开始

1. 从仓库的 Actions 页面找到成功的 **Dev** 构建并
   下载对应设备架构的调试 APK 或 universal APK，也可参照[开发文档](docs/development.md)自行构建。
   设备需运行 Android 14 或更新版本。
2. 在 ARM64 设备上可用「容器 → 客户端预设 → Fedora 45 (Niri)」安装桌面。
   选择「下载发行版」可安装本机架构的 Shell 环境。
3. 选中容器后回到工作台。点「Niri」进入桌面，或点「启动终端」进入 Shell。
   点击就绪状态可以查看每项检查。

## 开发与文档

在装好 Android SDK 和 NDK 的 Linux 主机上运行 `gradle :app:assembleDebug`。
构建环境和源码路径见[开发文档](docs/development.md)。

| 文档 | 内容 |
| --- | --- |
| [容器与首次启动](docs/containers.md) | 导入、连接、运行方式、重置和删除 |
| [编写预设](docs/presets.md) | 清单、启动动作与安装恢复 |
| [显示、图形和输入](docs/display-and-input.md) | Wayland、Mesa、键位映射与帧率测量 |
| [设备桥接](docs/device-bridges.md) | 音视频、USB、剪贴板和 Android 状态 |
| [兼容性](docs/compatibility.md) | 实测命令、运行时能力与设备条件 |
| [实机验证记录](docs/release-audit.md) | 已验证的图形及设备场景 |

## 致谢

- [Termux:X11](https://github.com/termux/termux-x11) 为输入处理和 Android 显示提供了参考。
- 默认免 root 后端使用 [Termux PRoot](https://github.com/termux/proot)。
  Linux 会话环境参考 [PRoot-Distro](https://github.com/termux/proot-distro)。
- [LFDev 的 Mesa for Android Container](https://github.com/lfdevs/mesa-for-android-container)
  提供驱动管理器可下载的 Mesa 构建。
- [Piperella](https://github.com/Piperella/Piperella-Wayland-Compositor)
  为早期 Wayland 架构研究提供了参考。
- [Shizuku](https://github.com/RikkaApps/Shizuku) 提供可选的 Android 服务访问和服务图标。
  终端模拟使用 [libvterm](https://www.leonerd.org.uk/code/libvterm/)，页首图片由
  [Socialify](https://socialify.dev/) 生成。

## 许可证

Walden 源码采用 [GPL-2.0-or-later](LICENSE)。打包的依赖和可下载的驱动遵循各自的上游许可证。
参见[第三方源码](docs/development.md#third-party-sources)。
