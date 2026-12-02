# LensLink for Android

把安卓手机的摄像头和麦克风作为 Windows OBS 的 LensLink 来源。界面以手机竖屏和横屏为主，平板也可以安装。最低系统要求为 Android 10（API 29）。当前为 alpha 测试版。

本项目移植自 [MyNamesEMurray/LensLink](https://github.com/MyNamesEMurray/LensLink)，保留上游源码、作者信息和 GPL-2.0-or-later 许可证。Android 客户端位于本目录，配套 OBS 插件位于 [obs-plugin](../obs-plugin)。

## 连接 OBS

1. 从本仓库的 [Releases](https://github.com/KirkG529/LensLink-Android/releases) 下载安卓 APK 和 Windows x64 插件安装程序（`.exe`）。关闭 OBS，运行安装程序并按提示完成安装，然后重新打开 OBS。也可以手动安装：将插件 ZIP 内的 `lenslink` 文件夹解压到 `C:\ProgramData\obs-studio\plugins\`。
2. 在安卓设备上打开 LensLink，允许相机和麦克风权限，打开“将手机麦克风发送到 OBS”，点击“启动摄像头”。
3. 在 OBS 添加 **LensLink Camera** 来源。在同一局域网下，可以选择设备或填写安卓端显示的 IP。使用 USB 时，在手机上启用 USB 调试，在电脑运行 Android SDK Platform-Tools 的 `adb start-server`，接线并在手机上授权。把来源的连接方式设为 **Android USB (ADB)**，在 USB 设备列表选中手机或使用自动选择。
4. 在 OBS 的音频混音器中确认该来源有电平。若使用电脑外接麦克风，可在手机选择“自动音画同步参考”，并在 OBS 的 LensLink 来源中选择要校准的麦克风。手机参考音频用于校准，此模式与发送节目麦克风是两个选项。

在手机的 **设置 → 专业界面** 可启用实时码率、帧率、麦克风电平和相机参数面板。可用的分辨率、帧率、对焦、曝光和白平衡控制取决于当前镜头在 Camera2 中提供的能力。需要分享屏幕时，在手机点“镜像屏幕”、接受系统的采集授权，并在 OBS 添加 **LensLink Screen** 来源。

## 从源码构建

手机端使用 JDK 17 或 21、Android SDK 35 和随仓库提供的 Gradle Wrapper。在本目录运行 `./gradlew assembleDebug`，Windows 可运行 `.\gradlew.bat assembleDebug`。产物位于 `app/build/outputs/apk/debug/app-debug.apk`。OBS 插件的依赖、构建命令和目录结构见 [插件构建说明](../obs-plugin/BUILDING.md)。

具体实测范围、兼容性限制和待迁移功能见对应版本的 [发布日志](https://github.com/KirkG529/LensLink-Android/releases)。