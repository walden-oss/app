# Fedora rootfs 兼容性梳理

本文覆盖官方 Fedora ARM64 镜像和手动连接的 Fedora rootfs。目标是官方 arm64 rootfs 可以直接进入 shell 并运行发行版原版工具。桌面会话从该发行版的软件源安装桌面组件，Workspace 提供 Android 所缺的会话接口。链接旧 rootfs 时可以继续沿用它的用户和配置。

## 当前 Fedora 环境里的定制

| 定制 | 跨容器限制 | 解耦方案 |
| --- | --- | --- |
| 链接表单由用户指定 rootfs 路径和非 root 账户，链接模式读取选定用户的 `/etc/passwd` | 路径、UID、HOME 和 shell 属于这份 rootfs。导入的实例则由应用管理，使用不同的身份模型。 | 让链接表单从 rootfs 探测用户，探测结果作为实例元数据保存。导入实例虚拟化 `passwd`、`group` 和 DNS，优先用每会话绑定，尽量保留源镜像。 |
| 旧 Niri KDL 可能引用发行版内的自定义启动脚本。它启动 fcitx5、更新 D-Bus 激活环境，并以禁用 RT 模块的方式启动 PipeWire。旧启动器还设置 Fedora 路径和输入法环境变量。 | 拷贝这份 KDL 到另一发行版后，绝对路径和辅助程序不可移植。Noctalia 和输入法都依赖会话服务的初始化顺序。 | 把启动器的能力拆成 Niri、会话总线、音频和输入法适配点。按 guest 可执行文件和协议探测启用，把脚本、socket 及生成的配置放入会话运行目录。挂载现有 KDL 时，仅对实际显式启用的适配器设置环境。 |
| 旧用户 KDL 可能为 Noctalia 选择软件渲染，并配置终端、启动器或输入法的启动项。Niri 启动快捷键提示在用户 KDL 和生成 KDL 里关闭。 | Noctalia 的软件渲染是这套应用与渲染栈的兼容选项。程序或配置语法可能随发行版和 Niri 版本变化。 | 生成器按已安装程序和 Niri 版本组合可选组件。用户 KDL 原样复用。允许按应用选择终端、Shell、渲染模式或禁用自启，让软件回退成为显式配置。 |
| 旧的调试配置可能引用单独安装的 PanVK ICD 或 Mesa EGL vendor 文件。 | Vulkan ICD 可以单独缓存切换，EGL/GBM、Zink 与 AHB 协议仍可能取决于特定构建。LFDev 包有发行版 ABI，ZenithBlue 和 Banners 的 Linux 包还依赖 guest glibc 和各自的 SONAME。 | 把 ICD、EGL vendor、WSI 能力、宿主 GPU 节点和 ABI 分别声明在驱动描述中。探测运行时依赖后，用只读会话注入设置 Vulkan/EGL。把 Probe 的 Fedora 路径作为可导入的旧实例配置。Android Bionic 构建交给独立的 Android 侧加载器。 |
| 单独的 Firefox 启动器可能设置 `GLYCIN_DISABLE_SANDBOX`。已有日志还显示 Documents Portal 的 FUSE、RTKit、login1/locale1 等服务缺失。 | 这些情况来自 Android 内核、容器权限和会话服务覆盖范围。把例外复制给所有程序会改变它们的隔离条件。 | 用能力探测选择适配器，单独启动会话级服务。权限缺失时向应用呈现该功能不可用。保留已明确配置的单应用例外，继续评估可在现有约束下运行的图像加载和文件选择链路。 |
| Fedora 最小镜像可能缺少 `procps-ng`，通过发行版包管理器装好。应用本身提供按会话 cgroup 隔离的只读 `/proc`、私有 `/dev` 和最小 `/sys` 视图。 | 软件包名和最小镜像内容不同。Android 的 PID namespace、FUSE 和系统统计可用性也随设备不同。 | 继续共用宿主适配。可用时优先让内核提供隔离的 procfs，缺少 PID namespace 时可使用受限的 FUSE 视图。PRoot 可通过 Shizuku 同步宿主统计。基础工具和桌面包放在发行版配方，提供按需安装动作。 |

Chroot 会话为 POSIX 共享内存创建私有 `/dev/shm`，进程通过受限 proc 视图读取自身的
`/proc/self/maps`。桌面内存代理可为同一进程已持有且可读的共享 memfd 返回真正的只读
描述符，原有 seal 仍由内核执行。这些接口由启动层提供，因此 Fedora Firefox 可以继续使用发行版
的软件包和内容进程的共享内存校验。

## 验收顺序

1. 从官方镜像分别导入 Fedora、Alpine 和 Ubuntu。在新 rootfs 上启动普通会话，核对用户、DNS、PTY、`ps`、`df` 及同设备跨会话不可见性，检查导入前后改动范围。
2. 通过发行版包管理器安装需要的桌面组件。用生成的 Niri 配置启动，记录发现的 D-Bus、音频、输入法及 Noctalia 功能。
3. 对同一份 rootfs 检查发行版自带驱动、缓存 ICD 和独立 EGL/AHB 配置的加载与回退，再用旧 Fedora 配置复验。Chroot 保持私有 mount namespace 与设备白名单，所有运行时资产放在应用数据或会话目录。
