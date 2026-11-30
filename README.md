# Wayland Workspace

Android 上的 Linux 工作台。打开应用进入首页，导入发行版并选择运行方式后，
可以独立启动终端或 Niri 桌面。调试 APK 使用
`local.fedorawayland.test.workspace`，发布配置使用 `local.fedorawayland.test`。

## 使用

1. 在「容器」下载 Fedora、Alpine 或 Ubuntu 的官方 ARM64 rootfs，导入本地
   tar 或 tar.gz，或选择「连接现有 rootfs」。下载经 SHA-256 校验后原子导入。
   最小镜像先提供 shell，桌面软件按发行版安装。
   导入的 rootfs 可在 Chroot 和 PRoot 间切换。连接现有 rootfs 时填写
   `/data/local` 下的目录和客体内已有的普通用户，并以「仅 Chroot」启动。
   填写 rootfs 的绝对路径和容器中已有的非 root 用户。
2. 在「设置」选择客体家目录、Niri 程序和 KDL 配置。安装 Noctalia 后，
   内置配置会尝试启动它。使用自己的 KDL 时，可在 KDL 里添加自动启动项。
   运行方式、桌面配置、显示和驱动参数按发行版保存。
3. 在首页点「启动 Niri 桌面」。回到 Android 后可重新打开应用继续当前会话。
   屏幕上方提供结束桌面的操作。「启动终端」和首页会话历史共用
   `xterm-256color` 显示。点击活动终端获得键盘焦点，点击栏外失焦。
4. Chroot 可在首页打开「管理终端」安装或更新客体软件包。管理终端使用客体
   UID 0 和受限的文件管理能力，需有 Android root 授权及 Landlock ABI 6。

Alpine 客体准备桌面时应安装 `niri`、`dbus`、`wayland-libs-server`、
`mesa-egl` 和 `mesa-dri-gallium`。可安装 `foot` 作为桌面终端。

### Fedora 快速路径

软件会话通过 Wayland SHM 连接 Android。支持 AHB 直显的 Mesa ICD 可以在
「设置」填写 PanVK ICD 与 Mesa EGL vendor 的客体绝对路径，再启用 AHB。
Chroot 会话按此配置单独绑定 `/dev/mali0`。预设使用同机现有 PanVK WSI
驱动的交换链协议。驱动收到 Android 分配的 DMA-BUF 后渲染进 AHB，
宿主按 `wl_buffer` 找回同一个缓冲并提交给 SurfaceControl。驱动和内核支持时，
可选的 acquire fence 跨越 GPU 到 SurfaceControl；缓冲释放等待消费端栅栏。

可独立配置分辨率、刷新率、帧率上限和缓冲数。自动方向跟随 Android 窗口，
同一宽高规则用于分辨率预览和 Wayland 输出。自定义分辨率可分别编辑宽、高
并查看实时预览。支持对应补丁的 Niri 会读取
Winit 刷新率、缓冲年龄和帧回调设置。内层 DMA heap 是可选项，Chroot 仅绑定
`/dev/dma_heap/system`。PRoot 无 GPU 访问权限时使用 Mesa 软件渲染。
Android 的 `WorkspaceWayland` 日志按配置间隔报告 SHM/AHB 帧数、被替换帧数和
提交耗时，提交频率与最终上屏频率是独立指标。

### 驱动包

「设置 › 驱动包」读取 LFDev 发布索引，按 Mali/PanVK 和 Adreno/Turnip
分组。用「发行版」和「变体或版本」选择 ARM64 ABI。两栏从发布索引、
已安装驱动和识别到的本地 rootfs 生成，并可加载历史发布。应用读取
`os-release` 自动匹配当前客体。
下载按照发布元数据校验大小和 SHA‑256。本地 tar.gz 也可按当前 GPU 和 ABI
导入，归档只提取对应的 ARM64 Vulkan ICD 和库文件。

缓存的版本可按发行版切换。Chroot 只读挂载该版本，PRoot 使用会话副本，
已有 rootfs 可以继续独立更新。「客体现有驱动」恢复原来的驱动和 AHB 配置。
LFDev 上游 ICD 使用普通 Wayland 输出，沿用现有客体的 EGL/Zink 栈。
[LFDev Mesa 发布](https://github.com/lfdevs/mesa-for-android-container/releases)

### 设备与剪贴板

「设置 › 设备桥接」管理当前发行版的权限和可用设备。Chroot 和 PRoot
均可连接会话的 Unix socket，Android 应用直接提供设备服务。
Wi‑Fi、蓝牙和 USB 状态同步到 `/tmp/workspace-host/status.json`。
启用桌面面板接入后，Workspace 在会话内提供只读的 NetworkManager 和 BlueZ
D‑Bus 接口。Noctalia 5 的原生网络面板显示当前 Wi‑Fi，蓝牙面板显示已配对和
连接的设备。Android 管理网络切换、配对和无线开关。蓝牙设备列表需要
Android 的「附近设备」权限，Wi‑Fi 名称不可读取时显示为 Android Wi‑Fi。
Noctalia 5 还会自动注册只读 Android 状态插件。插件服务可通过
`noctalia msg plugin workspace/android-status:status all refresh` 刷新，
自带 `workspace/android-status:network` 状态栏组件。
[Noctalia 控制中心](https://docs.noctalia.dev/noctalia/v5.5.0/control-center/)
[Noctalia 插件 IPC](https://docs.noctalia.dev/noctalia/ipc/plugins/)

客体端工具是 `python3 /tmp/workspace-host/workspace-device.py`。

| 子命令 | 功能 |
| --- | --- |
| `status` | 通过会话 socket 读取 Android 状态 |
| `speaker` | 从 stdin 接收 48 kHz、s16le 双声道 PCM |
| `microphone` | 输出 48 kHz、s16le 单声道 PCM |
| `camera [--front] [--video]` | 输出 JPEG 或连续 MJPEG |
| `camera-node [--front]` | 通过 GStreamer 将相机流提供为 PipeWire 视频源 |
| `usb -- 程序 …` | 向支持外部描述符的程序提供已选且授权的 USB 设备，描述符见 `WORKSPACE_USB_FD` |

扬声器默认使用「自动」，在 Chroot 启用，PRoot 可在设置中手动启用。
扬声器和麦克风可选择 Android 报告的路由。默认输出跟随 Android 的媒体路由，
并保留左右声道，内置扬声器阵列由 Android 作为一个设备管理。常规音频应用使用
会话的 PipeWire、WirePlumber 和 `pipewire-pulse`，注册节点需要 `pactl`。
相机节点需要 GStreamer 的 JPEG 解码和 PipeWire 插件。
USB 桥接只传递 Android 为所选设备授权的 usbfs 描述符。存储设备的
文件访问由支持 usbfs 描述符的客体工具处理。
USB 自动模式在 Workspace 处于前台时向 Android 请求新外设的权限。
键盘、鼠标等 HID 输入走 Android 的输入栈，接入后即可在桌面转发。
剪贴板同步使用客体的 `wl-copy`、`wl-paste` 和 Python 3，在 Android 窗口
有焦点时双向传输纯文本，每次最多 256 KiB，并跳过标记为敏感的数据。

「设置 › 设备桥接」顶部显示 Shizuku 授权状态，「状态同步」内控制 PRoot 系统统计。授权后，
Workspace 每 750 ms 更新客体中的 `/proc/stat`、`meminfo`、`loadavg`
和 `uptime`。客体依然使用普通 Android 应用 UID。Chroot 直接挂载相应的
只读统计文件。无线 ADB 或 root 启动的 Shizuku 可提供固件允许其读取的文件。

## 架构

- `store` 负责配置和发行版。导入时先在独立目录解包，完成后原子发布。
  Chroot 和 PRoot 都引用同一份 rootfs。
- `runtime` 负责启动、PTY 和会话结束。Chroot 使用独立挂载空间、字符设备
  白名单和旧根卸载。普通会话清空 capabilities，管理终端保留六项软件包
  管理能力，并启用 Landlock 和 seccomp。
  PRoot 使用 APK 打包的执行文件，按 Android 应用 UID 启动。自动模式允许回落。
- `bridge` 提供会话内 Android 状态、设备和剪贴板 IPC，以及可选的
  Shizuku CPU 计数快照。Wi‑Fi 和蓝牙的控制仍由 Android 管理。
- `display` 使用独立的 Wayland 宿主，包含 xdg-shell、输出和键鼠触控，
  提供 SHM 和 AHB 路径。Chroot 中需要跨 SELinux 域传输的共享内存
  由应用侧按会话分配。Android Surface 随视图保留，重建时可重新绑定到
  已运行的 Wayland 会话。
- 独立「调试」页支持 SurfaceControl、Android Vulkan WSI、Vulkan AHB、
  EGL 和软件输出诊断，另有无窗口的 Wayland 会话。可导入、导出原有
  Probe 配置，从调试页启动其客体命令或 Android 诊断。原始配置字段保留。
- `ui` 使用 Compose Material 3 Expressive、动态配色和 expressive motion。
  窄窗口使用底部导航，平板宽窗口使用侧边导航。
  [Material 3 Expressive](https://m3.material.io/blog/building-with-m3-expressive)
  [Android 自适应导航](https://developer.android.com/develop/ui/compose/layouts/adaptive/build-adaptive-navigation)

## 键盘映射

从「设置 › 键盘与触控 › 键盘映射」打开完整 ANSI 104 键布局和扩展键。
点击键帽或按下实体键选中输入，再点输出并选择目标键帽。可以忽略某个键，
也可以恢复默认。音量等系统键设定映射后会转发到 Linux 桌面。
可从同一页打开 Android 无障碍设置。服务在桌面或映射编辑器取得窗口焦点后，
按当前映射转发按键。实际交给应用的事件取决于 Android 固件。

「设置 › 键盘与触控」可选模拟触屏或触控板。双指横纵滚动、双指轻点右键、
三指轻点中键和三指下滑显示快捷键栏在桌面内生效。

桌面输入还支持外接鼠标捕获、指针速度和轴向变换、反向滚动、触控笔鼠标
模式、扫描码偏好、Esc 暂停辅助拦截、自定义快捷键栏位置和透明度，以及
Android 软键盘。Wayland 客体支持 text-input-v3 时可接收组合文本。
显示页提供相对分辨率、比例、方向、保持亮屏、避开开孔和画中画。
[Termux:X11 设置定义](https://github.com/termux/termux-x11/blob/master/lorie/src/main/res/xml/preferences.xml)

应用提供中文和英文资源。可从 Android 的应用语言设置或 Workspace 的
「设置 › 诊断 › 应用语言」切换。

已实现的能力、设备验收范围和待接入功能见[可用性检查](docs/release-audit.md)。

## 构建

ARM64，JDK 17，Gradle 9.4.1，Android SDK 37.0，NDK 29。
Ubuntu 构建依赖为 `curl dpkg-deb patchelf libwayland-bin wayland-protocols
libxkbcommon0 xkb-data python3`。

```sh
gradle :app:assembleDebug
```

使用原 Probe 包名构建时传入 `-PworkspaceProbePackage=true`，覆盖更新需要沿用
同一个签名证书。同包名构建可读取原 Probe 的配置记录。

构建从 Termux 软件包镜像获取固定版本的 PRoot、Wayland 及依赖并验证 SHA-256。
PRoot 是单独的可执行程序。
[PRoot 源码](https://github.com/termux/proot/tree/v5.1.107.102)
[Termux 配方](https://github.com/termux/termux-packages/tree/master/packages/proot)
[Wayland 源码](https://gitlab.freedesktop.org/wayland/wayland)
[libvterm 源码与 MIT 许可](https://www.leonerd.org.uk/code/libvterm/)

## 致谢

[Piperella](https://github.com/Piperella/Piperella-Wayland-Compositor) 提供了早期
显示架构参考。Workspace 的 Wayland 宿主和 Android 输出独立实现。

设备桥接使用官方图标标识 Shizuku 服务。
[Shizuku 官方图标](https://github.com/RikkaApps/Shizuku/blob/2650830c/manager/src/main/res/mipmap-xxhdpi/ic_launcher.png)

## 许可证

项目原创源码采用 [GPL-2.0-or-later](LICENSE)。第三方组件保留各自的许可。
