<div align="center">

<h1><img src="docs/images/logo.png" width="64" height="64" alt="水印相机 logo"><br>水印相机</h1>

**面向一线工作记录的 Android 极简水印相机**

[![Kotlin](https://img.shields.io/badge/Kotlin-2.0.21-7F52FF.svg)](https://kotlinlang.org)
[![Android](https://img.shields.io/badge/Android-8.0%2B%20(API%2026)-3DDC84.svg)](https://developer.android.com)
[![CameraX](https://img.shields.io/badge/Camera-CameraX%201.4-4285F4.svg)](https://developer.android.com/media/camera/camerax)
[![License](https://img.shields.io/badge/License-MIT-yellow.svg)](LICENSE)

[中文](README.md) · [English](README_en.md)

**[产品需求](docs/PRD.md)** · **[水印样式配置](docs/WATERMARK_TEMPLATES.md)** · **[架构设计](docs/ARCHITECTURE.md)**

</div>

水印相机是一款原生 Android 拍照应用，打开即拍、拍完即存。每张照片在保存前合成时间、日期和地点水印，并写入一致的 EXIF 信息，适合保安、物业、保洁、巡检等需要留存工作记录的场景。

应用无广告、无登录、无会员，照片只保存在手机本地相册 `Pictures/水印相机/`，不上传任何服务器。界面支持简体中文与英文（默认跟随系统，可在设置中切换，水印与地址同步切换），提供四档字体，照顾中老年用户。

## 界面

| 拍照 | 水印设置 | 设置 | 成片水印 |
|:---:|:---:|:---:|:---:|
| <img src="pic/拍照界面-CN.webp" width="200" alt="拍照界面"> | <img src="pic/水印设置界面-CN.webp" width="200" alt="水印设置界面"> | <img src="pic/设置界面-CN.webp" width="200" alt="设置界面"> | <img src="pic/水印效果-CN.webp" width="200" alt="成片水印效果"> |

---

## 产品亮点

* **打开即拍** — 开屏约 1.4 秒自动进入取景，轻触可跳过；大快门、焦距胶囊和最近照片缩略图都在拇指可及范围内。
* **预览与成片一致** — 实时预览和最终成片共用同一套水印布局与绘制逻辑，按画布短边等比缩放，横竖屏和任意分辨率都不越界。
* **五种水印样式、四种画面比例** — 经典打卡、简约时间、工作记录、底部信息条、极简角标；1:1、4:3、16:9、全屏随时切换。
* **国内外都能定位** — 国内坐标用百度逆地理增强；海外坐标不请求百度，走系统 Geocoder、OpenStreetMap Nominatim、离线行政区划和经纬度文本兜底，断网也不阻塞拍照。
* **样式配置化并带门禁** — 水印样式以 JSON 存放在 `assets/watermark_templates`，打包前自动校验，非法数据会让构建直接失败。

---

## 快速开始

**环境：** Windows 10+ / macOS / Linux · JDK 17 / 21 · Android SDK Platform 35 · Build-Tools 35.0.0 · `adb`（Platform-Tools）· Android 8.0 及以上真机。

### 1. 配置 SDK 与本地密钥

复制 `local.properties.template` 为 `local.properties`，按系统填写 SDK 路径（已设置 `ANDROID_HOME` 环境变量时可省略），按需填写百度开放平台 AK：

```properties
# 三选一，取消对应系统那一行的注释
# Windows：sdk.dir=C:/Users/<用户名>/AppData/Local/Android/Sdk
# macOS：  sdk.dir=/Users/<用户名>/Library/Android/sdk
# Linux：  sdk.dir=/home/<用户名>/Android/Sdk

BAIDU_AK=您的百度AK
```

`local.properties` 已被 `.gitignore` 忽略。构建时 AK 经编码注入 `BuildConfig`，运行时由 `KeyCipher` 解码，源码中不出现明文。不填 AK 时自动跳过百度，使用其余兜底通道。

### 2. 构建与测试

```powershell
# Windows
.\gradlew.bat testDebugUnitTest      # JVM 单元测试（含水印样式与隐私门禁）
.\gradlew.bat assembleDebug          # Debug APK
.\gradlew.bat connectedDebugAndroidTest   # 真机集成测试
```

```bash
# macOS / Linux（首次克隆后如提示 Permission denied，先执行 chmod +x gradlew）
./gradlew testDebugUnitTest
./gradlew assembleDebug
./gradlew connectedDebugAndroidTest
```

依赖已下载过一次后，可追加 `--offline` 只用本地缓存构建。Debug 产物：`app/build/outputs/apk/debug/app-debug.apk`。

### 3. Release 签名包（可选）

复制 `keystore.properties.template` 为 `keystore.properties` 并填写本地签名参数（不入库；也可用环境变量 `ANDROID_KEYSTORE_PATH` / `ANDROID_KEYSTORE_PASSWORD` / `ANDROID_KEY_ALIAS` / `ANDROID_KEY_PASSWORD` 注入），然后执行：

```bash
./gradlew assembleRelease        # Windows：.\gradlew.bat assembleRelease
```

Release 产物按 `WatermarkCamera_v<版本>_<时间戳>.apk` 命名，已开启 R8 压缩混淆。

### 4. 安装与使用

```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

1. 首次启动允许 **相机权限**（必需）与 **位置权限**（可选：拒绝权限或关闭系统定位也能正常拍照，水印改用网络 IP 估算的城市级地址）。
2. 在顶部栏切换画面比例和水印样式，确认取景画面中的水印。
3. 点击底部大快门拍照，照片自动保存到系统相册 `Pictures/水印相机/`。
4. 点击左下角缩略图进入相册，可查看、分享、删除；右上角 **设置** 可调整字体、水印位置与日期时间显示。

---

## 能力范围

| 区域 | 能力 | 说明 |
|:-----|:-----|:-----|
| 拍摄 | 前后摄切换、闪光灯、点击对焦、双指与滑动变焦 | 保留镜头最高分辨率，不默认降到 1080P；前置自拍自动镜像 |
| 画面 | 1:1、4:3、16:9、全屏 | 预览裁切与成片一致 |
| 水印 | 5 种内置样式、左下角 / 左上角 | 日期、星期、24 小时制可开关；长地址自动换行 |
| 定位 | GMS 融合定位、原生 GPS / 网络定位、IP 兜底 | IP 兜底只用于显示，不写入伪造的 EXIF GPS |
| 地址 | 百度（仅国内）→ 系统 Geocoder → Nominatim → 离线行政区划 → 经纬度 | 跟随应用语言：中文时优先简体中文（海外没有中文时显示当地语言或英文原文），英文时请求英文地址 |
| 保存 | MediaStore 原子发布、完整 EXIF | 拍摄时间与水印一致，`Orientation = NORMAL`，仅真实定位写入 WGS-84 坐标 |
| 相册 | 按日期分组、大图滑动、多选、分享、删除 | 删除前二次确认，适配 Android 10 / 11+ 删除授权 |
| 设置 | 四档字体、主题、画质、九宫格辅助线 | 字体同时作用于界面与成片水印 |

---

## 核心能力

**相机** — 基于 CameraX 的 `Preview` + `ImageCapture`，`ViewPort` 使用显示方向，横持拍照不被错误裁切；绑定失败时逐级降级，保证不黑屏。连拍时快门加锁，保存期间离开页面或界面重建都不会丢照片。

**水印** — 样式定义在 `assets/watermark_templates/*.json`，由代码中的版式负责绘制。字段、颜色、尺寸参数的规则见 [docs/WATERMARK_TEMPLATES.md](docs/WATERMARK_TEMPLATES.md)；`validateWatermarkTemplates` 在打包前校验重复键、取值范围、文字长度和颜色可读性。

**定位与地址** — 定位与地址解析互相独立：定位失败不阻塞拍照，地址失败仍保留真实坐标写入 EXIF。在线通道有网络预判和 8 秒总超时；百度带配额熔断：AK 失效时本次运行内停用，当日配额用尽时停用到次日零点（北京时间）。离线行政区划只覆盖国内，海外断网时显示 `48.8566°N, 2.3522°E` 形式的经纬度。

**照片保存** — 内部临时文件拍照 → 按 EXIF 方向归正像素 → 合成水印 → 写入 EXIF → MediaStore `IS_PENDING` 原子发布，失败时回滚并清理临时文件，不留无水印副本。

---

## 目录结构

```
app/src/main/java/com/workstamp/camera/
  camera/               CameraX 绑定、拍照与变焦
  location/             定位源、逆地理责任链、百度配额与故障注入（仅 debug）
  watermark/            水印版式、样式注册表与 JSON 加载校验
  data/                 MediaStore 照片仓库与 DataStore 设置
  ui/                   开屏、拍照、相册、预览、设置页面
  utils/                EXIF、坐标转换、日志、地址格式化
app/src/main/assets/
  watermark_templates/  水印样式 JSON
  city_geo.json         离线行政区划数据
app/src/test/           JVM 单元测试与门禁
app/src/androidTest/    真机集成测试
docs/                   需求、技术选型、架构、开发计划、测试计划、样式规则
scripts/                真机回归、定位兜底、启动耗时脚本（PowerShell，三端通用）
```

---

## 文档

| 文档 | 适合谁 | 说明 |
|:-----|:-------|:-----|
| 本文 | 新用户 | 构建、安装、能力范围 |
| [docs/PRD.md](docs/PRD.md) | 产品 / 测试 | 功能需求与水印视觉规范 |
| [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) | 开发 | 模块划分、定位链与渲染设计 |
| [docs/WATERMARK_TEMPLATES.md](docs/WATERMARK_TEMPLATES.md) | 样式维护 | 样式 JSON 字段、取值范围与新增步骤 |
| [docs/TEST_PLAN.md](docs/TEST_PLAN.md) | 测试 | 单测、真机与兼容性测试清单 |
| [README_en.md](README_en.md) | English | 英文说明 |

---

## 常见问题

**地点一直显示「位置暂不可用」** — 确认已授予位置权限并打开系统定位开关。室内可能拿不到卫星点，稍等或靠近窗边；完全没有定位点时应用不会伪造地址。

**地点显示成经纬度** — 所有地名通道都没有结果（如海外断网，或国内离最近行政中心超过 80 公里）时的兜底显示，联网后会自动升级为真实地址。

**没有配置百度 AK 能用吗** — 可以。百度只是国内地址的增强通道，未配置、AK 失效或配额用尽时自动改用系统 Geocoder 与其余兜底。

**构建时 `validateWatermarkTemplates` 失败** — 说明水印样式 JSON 或文档不符合规则。按失败信息中的文件名和原因修改，规则见 [docs/WATERMARK_TEMPLATES.md](docs/WATERMARK_TEMPLATES.md)。

**照片保存在哪里** — 系统相册 `Pictures/水印相机/`，文件名 `yyyyMMdd_HHmmss.jpg`，同秒连拍自动追加毫秒防止覆盖。

**真机回归怎么跑** — 先构建 Debug APK 并连接设备，然后执行：

```powershell
# Windows（系统自带 PowerShell 5.1 或 PowerShell 7）
.\scripts\verify-devices.ps1 -Serial <设备序列号>
.\scripts\verify-location-fallback.ps1 -Serial <设备序列号>
```

```bash
# macOS / Linux：需安装 PowerShell 7（macOS：brew install powershell；Linux 见微软官方安装说明）
pwsh ./scripts/verify-devices.ps1 -Serial <设备序列号>
pwsh ./scripts/verify-location-fallback.ps1 -Serial <设备序列号>
```

脚本只删除本轮拍摄的测试照片，报告写入 `build/verify/<序列号>/`。截图缩略图在 Windows 用系统图形库、macOS 用 `sips`、Linux 用 ImageMagick 生成，Linux 未安装 ImageMagick 时保留原图。

**macOS / Linux 执行 `./gradlew` 报 `Permission denied` 或 `bad interpreter`** — 前者执行 `chmod +x gradlew`；后者是脚本被转成了 CRLF 换行，仓库的 `.gitattributes` 已固定 `gradlew` 为 LF，重新检出即可。

**找不到 adb** — 把 Android SDK 的 `platform-tools` 目录加入 `PATH`（macOS 通常为 `~/Library/Android/sdk/platform-tools`，Linux 通常为 `~/Android/Sdk/platform-tools`）。

---

## 许可

本项目采用 [MIT License](LICENSE)。

## 致谢

- 地址兜底使用 [OpenStreetMap Nominatim](https://nominatim.org/)，地图数据 © [OpenStreetMap](https://www.openstreetmap.org/copyright) 贡献者，按 ODbL 授权。
- 国内地址增强使用 [百度地图开放平台](https://lbsyun.baidu.com/) Web 服务 API。
- 网络 IP 兜底使用 [ipwho.is](https://ipwho.is/)。
- 相机、存储与界面基于 AndroidX（CameraX、DataStore 等）、Material Components、[Lottie](https://github.com/airbnb/lottie-android) 与 [Gson](https://github.com/google/gson)，均为 Apache 2.0 许可。

---

本应用用于工作记录拍摄。使用定位与第三方地图服务时，请遵守所在地法律法规及各服务的使用条款。
