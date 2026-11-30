# Walden 实机验证记录

当前运行时差异见[兼容性检查](compatibility.md)。下列记录对应各次测试的构建。

## 容器和桌面

- 可下载和导入 Fedora、Alpine、Ubuntu 的 ARM64 基础 rootfs，也可连接
  `/data/local` 中的现有 rootfs。连接的
  rootfs 使用现有非 root 用户，以「仅 Chroot」启动。启动层保留原目录和
  文件所有者，仅给会话挂载其显示套接字和少数只读系统信息。
- Chroot 使用独立的 devpts，PRoot 使用 Android 应用 UID 自身可访问的 PTY。
  Chroot 客户端可通过 Linux 动态库读取自身可执行文件的路径。设备的
  PID namespace 无法创建，容器只挂载少量只读 proc 元数据。
- 发行版分别保存运行方式、Niri 路径、分辨率和图形驱动参数。实体键映射
  在发行版间共用。桌面启动失败时保留并可导出会话日志。
- 构建和更新发行版、应用内管理用户、快照与回滚仍缺少入口。
  Alpine Niri 需要客户端内的 Wayland 服务端库及 Mesa。当前 PRoot 的
  DNS 和部分软件包硬链接行为仍需验证。

## 输入和系统集成

- 模拟触屏和触控板支持一指点按、双指右键、三指中键、双指横纵滚动，
  以及长按或二次点按拖动。桌面快捷键栏可手动打开或用三指下滑切换。
- 实体键可经 Android 无障碍服务提前分发。Walden 桌面或键盘映射
  页面需要获得窗口焦点，选择捕获的键才会消费。Android 固件在这一
  入口前处理的按键仍取决于设备。
- 桌面支持双向纯文本剪贴板。Android 软键盘可通过 Wayland text-input-v3
  传送组合文本。首页 PTY 通过 libvterm 显示 ANSI 颜色和 TUI，可聚焦并直接
  输入并和日志共用惯性滚动。应用可协商 Kitty 键盘协议和使用 OSC 11 设置终端
  背景。终端配色支持壁纸取色和自定义 ANSI 色板。会话恢复仍待接入。
- 音频输入输出、相机和 USB 有会话内的数据接口。普通 shell 和桌面通过各自的
  System D-Bus 获取 Android 的 Wi‑Fi、蓝牙和电池状态。设备状态通过 MessagePack
  和 Unix seqpacket 传递。Shizuku 可提供 CPU 和只读无线电状态快照。
  文件共享、前后台恢复和长时运行仍需专项验证。

## 图形后端

- 现有 Fedora 的 ICD 可以通过发行版配置选择，Linux SHM 和与现有
  PanVK 驱动兼容的 AHB 都有交帧路径。Wayland 子表面已接入协议对象，
  完整的子表面合成、顶层弹窗、标准 DMA-BUF 导入和通用 explicit-sync
  仍需实现。诊断页的 Android Vulkan 与 EGL 后端属于本地探针。
- LFDev 发布版 Vulkan ICD 支持独立下载、SHA‑256 校验和缓存。发行版可
  选择兼容版本或回到客户端现有驱动。Chroot 用只读绑定，PRoot 使用会话
  副本。完整 EGL 栈注入和自动迁移桌面应用仍待接入。

## Android 实机验收

- 连接 Fedora 45 rootfs 后，以容器内已有的普通账户启动 Niri 和 Noctalia。
  验证了 AHB 显示路径、触摸操作和终端启动。
- Alpine 3.24 通过 PRoot 启动 Niri 25.11，使用 SHM 交帧。虚拟实体键盘的
  Alt+T 打开 foot，结束桌面后确认 Niri、foot、D-Bus 和 PRoot 进程退出。
- 在 Fedora 的 Niri 中运行 Vulkan Cube，分别检查 AHB 提交和 Android 上屏事件。
- Ghostty 通过 Mesa 软件路径显示了 Neovim 界面，日志显示其 DMA-BUF
  导出失败后使用 CPU 呈现。RustGrid 通过 Vulkan 打开并显示界面。
  两个应用的持续交互帧率尚未测定。
- Android 成功绑定 Walden 的按键转发服务。设备键盘的 OEM 快捷键
  拦截优先级仍待验收。

## 0.3 的设备与驱动验收

- 驱动页自动识别现有 Fedora 45 并选择 `fedora_45`。在应用内下载与校验
  LFDev PanVK `27.0.0-devel-20261025` 后，Niri 从只读会话目录加载
  `libvulkan_panfrost.so` 并交帧。验收后选择了客户端内原有 AHB 驱动，
  下载版本保留在缓存中。
- 该版本曾通过 Noctalia 5 插件显示 Android 状态。目前这项功能已迁移到会话的
  System D-Bus。Fedora 的 `nmcli` 验证了活动 Wi-Fi 与信号，`bluetoothctl` 找到了
  BlueZ 控制器，UPower 的电量与 Android 一致。Alpine PRoot 测试确认三个服务名可用。
  蓝牙的连接属性变化通过模拟事件验证。
- Alpine PRoot 在未连接 Shizuku 的环境下完成只读文件和 Unix socket
  验证，Niri 和 PRoot 以 Android 应用 UID 运行。
- 在 Fedora Niri 和 Android 之间双向传输了测试用 UTF‑8 文本。测试结束
  恢复原剪贴板，Fedora 的同步开关保持开启。
- 扬声器在整个验收过程中保持关闭。麦克风、相机和 USB 的实体设备数据
  传输仍待实际验证。

## 0.4 的下载和终端验收

- 平板从应用内下载并校验 Fedora 45、Alpine 3.24.4 和 Ubuntu 26.04.1 的
  ARM64 归档，解包后识别为独立发行版。
- 在下载的 Alpine 中运行 PRoot shell，验证 SGR 256 色、退格、回车与
  退出。点击终端外取消焦点，测试按键未进入 PTY。

## 0.4 的管理与输出验收

- Fedora 维护会话以 UID 0 运行，capability 集合包含六项包管理权限。
  `dnf --version`、RPM 查询和客户端临时文件读写成功。宿主的块设备目录、
  系统和 vendor 路径在客户端内不可见，新建挂载命名空间被拒绝。
- 终端原生渲染器实测能从历史字节流恢复 SGR 196、SGR 21 和主题默认颜色。
- 在离屏测试中，Niri 在同一会话内先输出 640×400，再在 Android
  Surface 销毁并重建后输出 400×640。两次均收到实际的 SHM 帧。

## Walden 包名切换

Walden 与旧开发版并存安装。新版的命令和输入测试结果见
[兼容性检查](compatibility.md#tablet-checks)。容器列表实测可滑出设置与删除入口，
并通过删除确认移除了临时 Alpine 容器。
