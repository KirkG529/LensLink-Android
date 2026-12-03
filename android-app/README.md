# LensLink for Android

把安卓手机的摄像头和麦克风作为 Windows OBS 的 LensLink 来源。界面以手机竖屏和横屏为主，平板也可以安装。最低系统要求为 Android 10（API 29）。当前为 alpha 测试版。

本项目移植自 [MyNamesEMurray/LensLink](https://github.com/MyNamesEMurray/LensLink)，保留上游源码、作者信息和 GPL-2.0-or-later 许可证。Android 客户端位于本目录，配套 OBS 插件位于 [obs-plugin](../obs-plugin)。

## 连接 OBS

1. 从本仓库的 [Releases](https://github.com/KirkG529/LensLink-Android/releases) 下载安卓 APK 和 Windows x64 插件安装程序（`.exe`）。关闭 OBS，运行安装程序并按提示完成安装，然后重新打开 OBS。也可以手动安装：将插件 ZIP 内的 `lenslink` 文件夹解压到 `C:\ProgramData\obs-studio\plugins\`。
2. 在安卓设备上打开 LensLink，允许相机和麦克风权限，打开“将手机麦克风发送到 OBS”，点击“启动摄像头”。
3. 在 OBS 添加 **LensLink Camera** 来源。在同一局域网下，可以选择设备或填写安卓端显示的 IP。使用 USB 时，在手机上启用 USB 调试，在电脑运行 Android SDK Platform-Tools 的 `adb start-server`，接线并在手机上授权。把来源的连接方式设为 **Android USB (ADB)**，在 USB 设备列表选中手机或使用自动选择。
4. 在 OBS 的音频混音器中确认该来源有电平。若使用电脑外接麦克风，可在手机选择“自动音画同步参考”，并在 OBS 的 LensLink 来源中选择要校准的麦克风。手机参考音频用于校准，此模式与发送节目麦克风是两个选项。

在手机的 **选项 → 高级 → 专业界面** 可启用实时码率、帧率、麦克风电平和相机参数面板。可用的分辨率、帧率、对焦、曝光和白平衡控制取决于当前镜头在 Camera2 中提供的能力。需要分享屏幕时，在手机点“镜像屏幕”、接受系统的采集授权，并在 OBS 添加 **LensLink Screen** 来源。

## 在取景界面调相机

标准取景界面沿用原版 iOS 的布局。点当前倍率（例如 **1×**）展开黄色中心线刻度，向左滑动放大、向右滑动缩小，也可双指捏合。点同排倍率可直接切换，长按可选镜头。实际镜头和可用倍率随设备变化。

点底部 **⌃** 展开参数面板。支持的镜头会显示对焦、白平衡、EV、ISO 和快门；黄色 **A** 表示自动，拖动滑块进入手动，再点已选标签恢复自动。白平衡滑块下方的光源图标可选色温，长按白平衡调整色调，滴管可在 SDR 预览中取样。右下工具行可锁定参数、补光、翻转镜头和收起面板。支持的设备可长按补光调节亮度。

首页 **选项** 按摄像头、直播界面、远程启动和高级分组。**高级 → 帧率** 根据当前镜头和编码器列出组合。其他分辨率才能使用的帧率会带有分辨率，例如 **60 fps · 1080p**。启用“记住摄像头设置”后会恢复上次成功使用的格式。实际发送帧率可在专业界面查看。Windows OBS 录制或直播的输出帧率还取决于 OBS 自身的视频设置。

## 检查 Android 更新

从 alpha.3 起，应用从 [R2 更新清单](https://data.cldproxy.uno/lenslink/android/latest.json) 检查版本，当前版本号显示在“检查更新”右侧。点新版提示可在应用内下载 APK 并查看进度。应用校验大小、SHA-256、包名、签名和构建号后，交由系统确认安装。首次使用时，Android 可能要求允许 LensLink 安装应用。成功后间隔 24 小时再自动检查，网络失败后间隔 1 小时再试。首页也可以手动检查。alpha.2 可通过原有 GitHub 更新提示升级一次，alpha.1 可从 Releases 手动升级。

发布带有版本号 APK 的 `android-v` GitHub Release 时，仓库的 **Mirror Android release to R2** 工作流会把全部附件同步到 `lenslink/android/releases/<tag>/`。它会比对 GitHub 和公开下载文件的 SHA-256，全部通过后才切换更新清单。公开清单切换成功后会清理 R2 旧版附件，GitHub 保留发布历史。修订同名版本时提高 APK 的 versionCode，在发布说明中添加独立一行 `<!-- r2-build: 4 -->`（数字为新的构建号），然后重新触发同步。手动补同步可在该工作流输入已发布的标签。发布凭据位于 GitHub 的 `android-r2-release` 环境 Secrets（`R2_ACCESS_KEY_ID` 与 `R2_SECRET_ACCESS_KEY`），安卓客户端通过公开域名访问。

## 从源码构建

手机端使用 JDK 17 或 21、Android SDK 35 和随仓库提供的 Gradle Wrapper。在本目录运行 `./gradlew assembleDebug`，Windows 可运行 `.\gradlew.bat assembleDebug`。产物位于 `app/build/outputs/apk/debug/app-debug.apk`。OBS 插件的依赖、构建命令和目录结构见 [插件构建说明](../obs-plugin/BUILDING.md)。

具体实测范围、兼容性限制和待迁移功能见对应版本的 [发布日志](https://github.com/KirkG529/LensLink-Android/releases)。