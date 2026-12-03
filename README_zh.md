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

Walden 在 Android 上运行 Linux 终端和 Wayland 应用。

> 名字来自梭罗的《瓦尔登湖》。我想用 Android 平板跑专业课需要的 Linux 工具，省得每天背着游戏本。

## 功能

- **容器与预设**
  - SHA-256 校验的发行版下载、tar 导入和接入已有 rootfs
  - Termux PRoot 与混合模式
  - Chroot 与实验性免 root 后端（ARM64）
  - PRoot 二进制更新与导入、QEMU 用户态模拟
  - 声明式预设与可视化启动动作编辑
  - 社区配置目录与便携配置包
  - 安装进度、恢复与容器重置
  - 可选安装运行所需的软件包
  - 容器独立设置、普通与管理终端
- **Wayland 显示**
  - Linux 应用搜索、网格与列表布局、Android 主屏幕快捷方式
  - 桌面会话与应用直连，支持 Android 自由窗口和分屏
  - 跟随窗口分辨率、渲染比例与容器界面缩放。[自动缩放规则](docs/display-scale.md)
  - 启动日志叠层与首帧状态
  - 等比适应、等比填满与原尺寸呈现
  - 目标刷新率、帧率上限与缓冲设置
  - 沉浸式全屏、画中画与屏幕开孔避让
  - FPS、1% low 与帧率曲线叠层，支持调整位置、透明度和模糊
- **图形与驱动**
  - PanVK 与 Turnip 驱动目录，按 GPU、ABI 和发行版匹配
  - 历史发布、驱动导入与 Android 驱动包导出
  - 会话级只读驱动注入与备用 Vulkan 加载器
  - Chroot GPU 与 DMA heap 设备白名单
  - SHM 损伤区域更新、AHB 直出与 Vulkan DMA-BUF 导入
  - Android FrameTimeline、Mesa FIFO 节奏控制与 SIMD SHM 拷贝
- **键盘与触控**
  - ANSI 104 键重映射、实体按键检测与无障碍转发
  - 直接触控、模拟触屏与触控板
  - 指针捕获、手写笔与 Android 输入法
  - 可配置的返回与双返回手势
  - 浮动侧栏与快捷键栏、贴边吸附和位置记忆
  - 自定义桌面控制图标
  - 会话内切换屏幕方向、触控模式和媒体桥接
- **终端**
  - 256 色 PTY、双指缩放与 TUI 鼠标输入
  - 全屏与屏幕开孔避让
  - Android Canvas 与 OpenGL ES 渲染器
  - Kitty 键盘与图像协议
  - 多样式下划线与下划线配色
  - OSC 8 超链接、OSC 52 剪贴板、OSC 背景色与进度
  - 可编辑的点按和长按快捷键、可选换行与实体键盘隐藏
  - 终端与桌面共享或独立的快捷键
- **外观**
  - Material 3 Expressive 与 Monet 配色
  - 导航动画、自适应设置布局与预见性返回
  - 自定义 ANSI 配色与在线 iTerm2 配色
  - Nerd Font 下载与中日韩字体回退顺序
- **Android 设备桥接**
  - 纯文本剪贴板同步
  - Android 音频路由、麦克风与相机
  - USB 授权与文件描述符转发
  - 独立 System D-Bus 上的只读 NetworkManager、BlueZ 与 UPower
  - Shizuku 辅助获取 PRoot CPU 统计
- **诊断与更新**
  - 工作台就绪检查与失败详情
  - ANSI 会话日志历史与导出
  - SHM、AHB、EGL 与 Vulkan 探针和 JSON 配置
  - 关于页、启动时检查更新、发布说明与 APK 下载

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

1. 在 Android 14 或更新版本上安装通用 APK 或与设备 ABI 对应的 APK。[最新发布](https://github.com/walden-oss/app/releases/latest)
2. 在「容器」中选择「下载发行版」安装 Shell 环境，或在 ARM64 设备上用「浏览配置 → Fedora 45 (Niri)」安装桌面。
3. 选中容器后回到工作台，点「启动终端」或「Niri」。

## 开发与文档

在 Linux 上运行 `gradle :app:assembleDebug`。[开发文档](docs/development.md)

- [容器与首次启动](docs/containers.md)
- [编写预设](docs/presets.md)
- [显示、图形与输入](docs/display-and-input.md)
- [设备桥接](docs/device-bridges.md)
- [兼容性](docs/compatibility.md)
- [实机验证记录](docs/release-audit.md)

## 致谢

- 默认免 root 后端使用 [Termux PRoot](https://github.com/termux/proot)
- 容器与显示参考 [PRoot-Distro](https://github.com/termux/proot-distro)、[Termux:X11](https://github.com/termux/termux-x11) 和 [Piperella](https://github.com/Piperella/Piperella-Wayland-Compositor)
- 驱动构建来自 [LFDev 的 Mesa for Android Container](https://github.com/lfdevs/mesa-for-android-container)
- 终端、Android 服务和页首图片分别使用 [libvterm](https://www.leonerd.org.uk/code/libvterm/)、[Shizuku](https://github.com/RikkaApps/Shizuku) 和 [Socialify](https://socialify.dev/)

## 许可证

Walden 源码采用 [GPL-2.0-or-later](LICENSE)。依赖和驱动遵循各自的上游许可证。[第三方源码](docs/development.md#third-party-sources)
