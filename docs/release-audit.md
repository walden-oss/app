# Workspace 可用性检查

## 容器和桌面

- 可导入 ARM64 rootfs，也可连接 `/data/local` 中的现有 rootfs。连接的
  rootfs 使用现有非 root 用户，以「仅 Chroot」启动。启动层保留原目录和
  文件所有者，仅给会话挂载其显示套接字和少数只读系统信息。
- Chroot 使用独立的 devpts，PRoot 使用 Android 应用 UID 自身可访问的 PTY。
  Chroot 客体可通过 Linux 动态库读取自身可执行文件的路径。设备的
  PID namespace 无法创建，容器只挂载少量只读 proc 元数据。
- 发行版分别保存运行方式、Niri 路径、分辨率和图形驱动参数。实体键映射
  在发行版间共用。桌面启动失败时保留并可导出会话日志。
- 一键下载、构建和更新发行版、应用内管理用户、快照与回滚仍缺少入口。
  Alpine Niri 需要客户机内的 Wayland 服务端库及 Mesa。当前 PRoot 的
  DNS 和部分软件包硬链接行为仍需验证。

## 输入和系统集成

- 模拟触屏和触控板支持一指点按、双指右键、三指中键、双指横纵滚动，
  以及长按或二次点按拖动。桌面快捷键栏可手动打开或用三指下滑切换。
- 实体键可经 Android 无障碍服务提前分发。Workspace 桌面或键盘映射
  页面需要获得窗口焦点，选择捕获的键才会消费。Android 固件在这一
  入口前处理的按键仍取决于设备。
- Android 和 Linux 双向剪贴板、系统软键盘及 CJK 组合文本仍未接通。
  应用内终端已有 PTY，完整的 ANSI/TUI 显示、直接编辑和会话恢复仍待补齐。
- 音频输入输出、相机、Wi-Fi 和蓝牙有接口预留。Shizuku 目前只提供
  CPU 元数据。文件共享、前后台恢复和长时运行仍需专项验证。

## 图形后端

- 现有 Fedora 的 ICD 可以通过发行版配置选择，Linux SHM 和与现有
  PanVK 驱动兼容的 AHB 都有交帧路径。Wayland 子表面已接入协议对象，
  完整的子表面合成、顶层弹窗、标准 DMA-BUF 导入和通用 explicit-sync
  仍需实现。诊断页的 Android Vulkan 与 EGL 后端属于本地探针。
- 后续驱动管理可将 rootfs 与驱动安装生命周期拆开。由驱动描述声明
  GPU、客体架构和 libc ABI，解析器选择匹配的版本。应用在私有目录
  校验并缓存驱动，启动时只读挂载版本目录，为该会话选择 Vulkan ICD
  和 EGL vendor。显示传输保留独立配置，驱动切换在下一会话生效，
  旧版本可用于回退。
- 当前实现仍读取 Fedora 内现有驱动文件。仓库下载、签名、版本缓存和
  自动注入尚未接入。高刷验收分别记录外层提交、Android 实际上屏帧
  和桌面交互，使用持续活动区间。

## Android 实机验收

- 连接 Fedora 45 rootfs 后，以容器内已有的普通账户启动 Niri 和 Noctalia。
  验证了 AHB 显示路径、触摸操作和终端启动。
- Alpine 3.24 通过 PRoot 启动 Niri 25.11，使用 SHM 交帧。虚拟实体键盘的
  Alt+T 打开 foot，结束桌面后确认 Niri、foot、D-Bus 和 PRoot 进程退出。
- 在 Fedora 的 Niri 中运行 Vulkan Cube，分别检查 AHB 提交和 Android 上屏事件。
- Ghostty 通过 Mesa 软件路径显示了 Neovim 界面，日志显示其 DMA-BUF
  导出失败后使用 CPU 呈现。RustGrid 通过 Vulkan 打开并显示界面。
  两个应用的持续交互帧率尚未测定。
- Android 成功绑定 Workspace 的按键转发服务。设备键盘的 OEM 快捷键
  拦截优先级仍待验收。
