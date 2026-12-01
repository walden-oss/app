<p align="center">
  <img src="https://socialify.dev/walden-oss/app/image?name=0&amp;owner=0&amp;language=1&amp;custom_language=Kotlin&amp;description=1&amp;custom_description=Walden&amp;font=Inter&amp;pattern=Overlapping%20Hexagons&amp;theme=Auto&amp;logo=data%3Aimage%2Fsvg%2Bxml%3Bbase64%2CPHN2ZyB4bWxucz0iaHR0cDovL3d3dy53My5vcmcvMjAwMC9zdmciIHZpZXdCb3g9IjAgMCAxMDggMTA4Ij48cmVjdCB3aWR0aD0iMTA4IiBoZWlnaHQ9IjEwOCIgcng9IjI1IiBmaWxsPSIjMTkyMDM5Ii8%2BPHBhdGggZD0iTTI1IDQzVjMyYzAtNSA0LTkgOS05aDI3YTkgOSAwIDAgMSA5IDl2NGgtN3YtNGEyIDIgMCAwIDAtMi0ySDM0YTIgMiAwIDAgMC0yIDJ2MTFaIiBmaWxsPSIjNzdkOGM4Ii8%2BPHBhdGggZmlsbD0iI2M1ZDFmZiIgZmlsbC1ydWxlPSJldmVub2RkIiBkPSJNNDIgMzhoMzRhOCA4IDAgMCAxIDggOHYyOWE4IDggMCAwIDEtOCA4SDQyYTggOCAwIDAgMS04LThWNDZhOCA4IDAgMCAxIDgtOFptMCA3Yy0uNiAwLTEgLjQtMSAxdjI5YzAgLjYuNCAxIDEgMWgzNGMuNiAwIDEtLjQgMS0xVjQ2YzAtLjYtLjQtMS0xLTFaIi8%2BPHBhdGggZD0ibTQ4IDU1IDQtNCAxMCA5LTEwIDktNC00IDYtNVptMTYgOWg4djVoLThaIiBmaWxsPSIjZWZmM2ZmIi8%2BPC9zdmc%2B" alt="Walden 与 Kotlin" width="820">
</p>

<p align="center"><a href="README.md">English</a> · 简体中文</p>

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

- 使用免 root 的 PRoot，ARM64 设备也可使用经授权的 Chroot。
  支持下载本机架构镜像、导入本地归档、连接已有 Chroot。
- 通过声明式预设安装软件包、写入容器配置，并在首页添加启动按钮。
- 运行 Wayland 桌面或单个应用，可调分辨率、方向、刷新率、触控和实体键盘映射。
- 内置 256 色终端和可选的 Android 设备桥接。显示与驱动实验可从独立的调试页启动。

## 快速开始

1. 从仓库的 Actions 页面找到成功的 **Dev** 构建并
   下载对应设备架构的调试 APK 或 universal APK，也可参照[开发文档](docs/development.md)自行构建。
   设备需运行 Android 14 或更新版本。
2. 在 ARM64 设备上可用「容器 → 客户端预设 → Fedora 45 · Niri」安装桌面。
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
