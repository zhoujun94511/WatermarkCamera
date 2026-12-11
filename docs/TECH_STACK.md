# 水印相机（Android）V1.0 技术选型（TECH_STACK）

## 1. 本地开发环境审计结果

审计时间：2026-12-10。工程不依赖某台机器的目录：Gradle Wrapper 同时提供 `gradlew`（macOS / Linux）与 `gradlew.bat`（Windows），`scripts/` 下的 PowerShell 脚本兼容 Windows PowerShell 5.1 与跨平台 PowerShell 7。JDK 与 Android SDK 由本机 `JAVA_HOME`、`ANDROID_HOME` 或 `local.properties` 的 `sdk.dir` 配置，文档不记录具体路径。

| 检查项 | 实际审计结果 | 说明 |
|---|---|---|
| 工程形态 | Android Gradle 工程 | 使用 Gradle Wrapper 构建 |
| JDK 版本 | JDK 21 | 满足 AGP 8.x / Gradle 8.14 要求 |
| Android SDK | 由 `ANDROID_HOME` 或 `local.properties` 指定 | 不把本机 SDK 目录写入文档 |
| 已安装 Platforms | `android-33`, `android-35`, `android-36` | 推荐 `compileSdk = 35`, `targetSdk = 35` |
| 已安装 Build-Tools | `30.0.3`, `34.0.0`, `35.0.0`, `36.0.0` | 完整可用 |
| 本地 Gradle 分发包 | `gradle-8.14-bin`, `gradle-8.14.5-bin` | 优先采用 `8.14.5`（命中本地缓存） |
| 真机测试 | 使用已连接的 Android 真机 | 不记录设备序列号 |
---

## 2. 核心技术基线（不可擅自变更）

| 技术领域 | 选定方案 | 说明 |
|---|---|---|
| 开发语言 | Kotlin | 官方首选 Android 开发语言 |
| UI 技术 | Android XML + ViewBinding | 轻量、低内存、成熟稳定，不引入 Jetpack Compose |
| 架构模式 | 轻量 MVVM + Repository | Activity + ViewModel + StateFlow + Service + Repository |
| 最低 SDK | API 26（Android 8.0） | 覆盖绝大多数中老年在用机型，免除旧版 Camera/Vector 兼容负担 |
| 相机引擎 | AndroidX CameraX (`Preview` + `ImageCapture`) | 官方相机库，自动处理厂商兼容性与生命周期 |
| 水印与图像 | `Bitmap` + `Canvas` + `Paint` + `StaticLayout` | 原生高效，预览自定义 View 与成片离屏 Canvas 共用同一渲染器 |
| 定位与逆地理编码 | 国内百度逆地理增强（AK 加密存储；当前 release 包不打入 AK） + Android 原生 `LocationManager` + `Geocoder` + Nominatim 全球兜底 + 离线 `city_geo.json` 行政区划 + 坐标文本兜底 | 国内优先百度，海外坐标直接走原生与全球兜底链路，无定位 SDK。未配置百度 AK 时自动跳过百度 |
| 图片输出与存储 | JPEG + Android `MediaStore` + `ExifInterface` | 遵循分区存储，无需申请广义存储权限（API 29+） |
| 配置持久化 | Jetpack DataStore（Preferences） | 替代 SharedPreferences，异步协程安全，V1.0 不引入 Room |
| 异步调度 | Kotlin Coroutines + `StateFlow` | 后台图片处理、定位回调与 UI 状态管理 |

---

## 3. 依赖清单、版本选择与兼容性依据

遵循**最小化依赖**与**本地缓存优先（Local-First）**原则，所有版本均为正式稳定版（无 Alpha/Beta/RC）：

| 依赖 / 插件 | 选用版本 | 本地缓存状态 | 官方最新稳定版 | 引入理由与替代评估 | 许可证 |
|---|---|---|---|---|---|
| Gradle | `8.14.5` | 已缓存 | 8.14.5（8.x 线） | 与本地缓存 `caches/8.14.5` 一致，支持 JDK 21 与 AGP 8.11 | Apache 2.0 |
| Android Gradle Plugin | `8.11.2` | 已缓存 | 8.11.x（8.x 线） | 已缓存稳定版，原生兼容 compileSdk 35/36 与 Kotlin 2.0 | Apache 2.0 |
| Kotlin | `2.0.21` | 已缓存 | 2.0.x / 2.2.x | 已缓存稳定版，与 AGP 8.11.2 完美兼容 | Apache 2.0 |
| `androidx.core:core-ktx` | `1.15.0` | 已缓存 | 1.15+ | AndroidX 基础扩展与权限/系统兼容工具 | Apache 2.0 |
| `androidx.appcompat:appcompat` | `1.7.0` | 已缓存 | 1.7.0 | XML Activity 基类与主题兼容 | Apache 2.0 |
| `com.google.android.material:material` | `1.12.0` | 已缓存 | 1.12.0 | 简洁 Material 控件（按钮、开关、弹窗） | Apache 2.0 |
| `androidx.constraintlayout:constraintlayout` | `2.1.4`（本地有 `2.0.1`，可优先复用或升级） | 部分缓存 | 2.1.4/2.2.x | 扁平化 XML 布局，适配不同屏幕尺寸与大字体 | Apache 2.0 |
| `androidx.activity:activity-ktx` | `1.9.3` | 已缓存 | 1.9.3+ | `by viewModels()` 与权限请求 `ActivityResultContracts` | Apache 2.0 |
| `androidx.lifecycle:lifecycle-viewmodel-ktx` / `runtime-ktx` | `2.8.7` | 已缓存 | 2.8.7+ | ViewModel 协程作用域与 `repeatOnLifecycle` | Apache 2.0 |
| `androidx.camera:camera-core` / `camera2` / `lifecycle` / `view` | `1.4.1` | 已缓存 | `1.4.2` / `1.5.3` | 官方相机库，支持 `ResolutionSelector`、`ViewPort`、`PreviewView` | Apache 2.0 |
| `androidx.exifinterface:exifinterface` | `1.3.7` | 已缓存 | `1.4.2` | 官方 EXIF 读写（方向、拍摄时间、GPS 经纬度） | Apache 2.0 |
| `androidx.datastore:datastore-preferences` | `1.1.7`（阶段 1 联网拉取） | 未缓存 | `1.3.0` | 官方轻量配置存储（字体缩放、水印开关等），兼容 Kotlin 2.0.21 | Apache 2.0 |
| `org.jetbrains.kotlinx:kotlinx-coroutines-android` | `1.7.3` | 已缓存 | 1.8+ | 协程主线程/IO/Default 调度 | Apache 2.0 |
| `androidx.recyclerview:recyclerview` | `1.3.2`（本地有 `1.1.0`） | 部分缓存 | 1.3.2+ | 相册日期分组网格列表，无官方更轻替代 | Apache 2.0 |
| `百度地图逆地理/定位`（或百度 WebAPI/SDK） | 阶段 3 按需集成 | 未缓存 | — | 用户已提供百度 AK 方案，AK 采用本地配置 + 加密混淆读取，不可用时自动降级 Android 原生 `LocationManager` + `Geocoder` + 本地 `city_geo.json` 行政区划辅助（无需引入重型第三方框架） | 百度开放平台许可 |
| `junit:junit` | `4.13.2` | 已缓存 | 4.13.2 | JVM 单元测试框架 | EPL 1.0 |

> [!NOTE]
> 相册缩略图加载说明：V1.0 可优先使用 `ContentResolver.loadThumbnail`（API 29+）配合 `BitmapFactory` 采样与 `LruCache` 实现轻量级无第三方图片库加载，避免引入大型图片框架；若后续真机测试发现滚动流畅度需要进一步优化，再评估是否引入轻量库。

---

## 4. 官方技术文档

- Android CameraX：https://developer.android.com/media/camera/camerax
- Android MediaStore 分区存储：https://developer.android.com/training/data-storage/shared/media
- AndroidX ExifInterface：https://developer.android.com/jetpack/androidx/releases/exifinterface
- Jetpack DataStore：https://developer.android.com/topic/libraries/architecture/datastore
- 百度地图开放平台 Web 服务：https://lbsyun.baidu.com/
