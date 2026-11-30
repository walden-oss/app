# Wayland Workspace

Android 上的 Linux 工作台。打开应用进入首页，导入发行版并选择运行方式后，
可以独立启动终端或 Niri 桌面。调试 APK 使用
`local.fedorawayland.test.workspace`，发布配置使用 `local.fedorawayland.test`。

## 使用

1. 在「容器」导入 ARM64 rootfs 的 tar 或 tar.gz。桌面需要客体中有 Niri、D-Bus
   和 Noctalia。两种运行方式使用同一份文件系统，可以在设置中切换。
2. 在「设置」选择客体家目录、Niri 程序和 KDL 配置。内置配置启动 Noctalia；
   使用自己的 KDL 时，Noctalia 由该配置启动。可在设置中填写客体环境变量。
3. 在首页点「启动 Niri 桌面」。屏幕上方提供结束会话操作；启动日志回到首页可读。

### Fedora 快速路径

软件会话通过 Wayland SHM 连接 Android。支持 AHB 直显的 Mesa ICD 可以在
「设置」填写 PanVK ICD 与 Mesa EGL vendor 的客体绝对路径，再启用 AHB。
Chroot 会话按此配置单独绑定 `/dev/mali0`。预设使用同机现有 PanVK WSI
驱动的交换链协议。驱动收到 Android 分配的 DMA-BUF 后渲染进 AHB，
宿主按 `wl_buffer` 找回同一个缓冲并提交给 SurfaceControl。驱动和内核支持时，
可选的 acquire fence 跨越 GPU 到 SurfaceControl；缓冲释放等待消费端栅栏。

可独立配置分辨率、刷新率、帧率上限和缓冲数。支持对应补丁的 Niri 会读取
Winit 刷新率、缓冲年龄和帧回调设置。内层 DMA heap 是可选项，Chroot 仅绑定
`/dev/dma_heap/system`。PRoot 无 GPU 访问权限时使用 Mesa 软件渲染。
Android 的 `WorkspaceWayland` 日志按配置间隔报告 SHM/AHB 帧数、被替换帧数和
提交耗时，提交频率与最终上屏频率是独立指标。

## 架构

- `store` 负责配置和发行版。导入时先在独立目录解包，完成后原子发布。
  Chroot 和 PRoot 都引用同一份 rootfs。
- `runtime` 负责启动、PTY 和会话结束。Chroot 使用独立挂载空间、字符设备
  白名单、capability 清空和旧根卸载；会话只用 Android 数据目录和 cgroup。
  PRoot 使用 APK 打包的执行文件，按 Android 应用 UID 启动。自动模式允许回落。
- `bridge` 提供 Shizuku 授权和可用的 CPU 计数快照。麦克风、扬声器、相机、
  Wi-Fi、蓝牙保留设备桥接接口。
- `display` 使用独立的 Wayland 宿主，包含 xdg-shell、输出和键鼠触控，
  提供 SHM 和 AHB 路径。Chroot 中需要跨 SELinux 域传输的共享内存
  由应用侧按会话分配。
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
Android 实际交给应用的按键才会显示在检测器中。

在平板上用虚拟实体键盘验证了扫描码检测、映射保存，以及
PRoot 内 Wayland 客户端收到音量加减的按下和释放。Fedora 桌面帧率
和旧 Probe 场景仍需分别验收。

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

## 致谢

[Piperella](https://github.com/Piperella/Piperella-Wayland-Compositor) 提供了早期
显示架构参考。Workspace 的 Wayland 宿主和 Android 输出独立实现。

## 许可证

项目原创源码采用 [GPL-2.0-or-later](LICENSE)。第三方组件保留各自的许可。
