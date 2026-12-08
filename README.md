# Video Watermark Studio (Android 原生 Media3 版)

基于 **Kotlin + AndroidX Media3 (`Transformer` + `CanvasOverlay` + `MediaCodec`)** 打造的原生 Android 视频水印制作应用。相比 Web 版彻底解决了手机端浏览器导出大视频时的内存溢出闪退问题。

## 为什么原生 APK 版不会在导出时闪退？
- **硬件流式写盘**：通过 `Media3 Transformer` 直接调度手机系统的 `MediaCodec` 硬编解码器与 OpenGL ES 管线，每渲染一帧即流式编码写入缓存 MP4，不将整段视频保存在 JS 内存数组中。
- **HDR 自动兼容**：启用 `HDR_MODE_TONE_MAP_HDR_TO_SDR_USING_OPEN_GL`，自动把手机拍摄的 10-bit HDR 视频映射为高兼容 SDR MP4。
- **直存相册**：导出完成后自动通过 `MediaStore` 写入手机相册 `Movies/WatermarkStudio/`，支持一键分享或立即播放。

## 核心功能
- 初始内置 `❤Made By Love With YunYun❤` 横向跑马灯水印，开箱可见。
- 支持多水印图层管理（文字 / 透明图片）、导入本地 `.ttf/.otf` 字体、字号/颜色/描边/阴影/背景框。
- 支持 8 种动态出现方式（静态固定、边缘碰撞、横向跑马灯、纵向滚动、随机闪现、波浪漂浮、椭圆环绕、全屏斜铺）与速度控制。
- 原生画布单指拖拽移动、8 向控制点缩放旋转、**双指捏合缩放与旋转**、居中磁吸参考线。
- 支持 Release 版 R8 代码混淆保护（`isMinifyEnabled = true`）。

## 如何编译生成 APK（三种方式任选）

### 方式一：Android Studio（本地最快）
1. 用 Android Studio 打开目录 `C:\Users\Administrator\.gemini\antigravity\scratch\video-watermark-android`。
2. 等待 Gradle Sync 自动下载依赖并配置 SDK（Compile SDK 35）。
3. 点击顶部菜单 **Build → Build Bundle(s) / APK(s) → Build APK(s)**，即可产出安装包。

### 方式二：GitHub Actions 云端零本地 SDK 一键出包
1. 将本目录推送到任意 GitHub 仓库（公有或私有）。
2. 打开仓库的 **Actions → Build Android APK** 页面点击 **Run workflow**（或 push 自动触发）。
3. 等待约 2 分钟，直接在 **Artifacts** 下载打包好的 `VideoWatermarkStudio-APK`（内含 Debug 与混淆版 Release APK）。

### 方式三：本机命令行脚本
若本机已配置 Android SDK 与 Gradle，直接运行 `build-apk.ps1` 即可自动检测并输出 APK。
