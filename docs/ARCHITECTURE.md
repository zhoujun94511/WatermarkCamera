# 水印相机（Android）V1.0 架构设计文档（ARCHITECTURE）

## 1. 总体架构

本项目采用 **轻量 MVVM + Repository + Service** 分层架构，面向 XML + ViewBinding 原生开发，避免过度抽象与重型 DI 框架（使用 `WatermarkCameraApplication` 轻量 AppContainer 手动装配单例服务与仓库）。

```mermaid
flowchart TD
    UI["UI 层 (Activity / ViewBinding / Custom View)"] --> VM["ViewModel 层 (StateFlow / Coroutines)"]
    VM --> CAM["CameraService (CameraX)"]
    VM --> LOC["LocationService / LocationRepository (国内百度增强 + 原生LocationManager/Geocoder + Nominatim + 离线city_geo.json + 坐标兜底)"]
    VM --> WM["WatermarkRenderer & WatermarkBitmapProcessor"]
    VM --> PHOTO["PhotoRepository (MediaStore + ExifInterface)"]
    VM --> SET["SettingsRepository (Jetpack DataStore)"]
```

### 职责边界

- **Activity**：仅负责视图绑定、生命周期回调、权限请求弹窗、渲染 `StateFlow` 状态及转发用户点击事件，严禁包含图片处理、定位 SDK 或复杂业务逻辑。
- **ViewModel**：持有不可变 `UiState`（`StateFlow`），协调相机、定位、水印与存储任务，管理协程生命周期。
- **Service / Engine**：封装无 UI 依赖的系统或第三方能力（CameraX 相机控制、定位与逆地理、水印布局与渲染引擎）。
- **Repository**：统一数据源访问（`PhotoRepository` 负责 MediaStore 读写与 EXIF，`SettingsRepository` 负责 DataStore 配置，`LocationRepository` 负责定位缓存、时效校验与状态聚合）。
- **Model**：纯 Kotlin `data class` / `enum`，定义清晰领域模型，隔离外部 SDK 类型。
- **Utils**：无状态工具（时间格式化、Bitmap 方向与采样、密度/字体缩放、权限检查、坐标系转换）。

---

## 2. 工程目录规划

```text
WatermarkCamera/
├── app/
│   ├── build.gradle.kts                                  # 应用模块构建脚本：签名、密钥编码、语言过滤、样式校验门禁
│   ├── proguard-rules.pro                                # release 混淆规则，编译期移除 v/d/i/w 日志
│   └── src/
│       ├── main/
│       │   ├── AndroidManifest.xml                       # 权限、Activity 声明、localeConfig 与语言自动保存服务
│       │   ├── assets/
│       │   │   ├── city_geo.json                         # 离线行政区划数据（仅中文）
│       │   │   └── watermark_templates/                  # 水印样式 JSON（规则见 WATERMARK_TEMPLATES.md）
│       │   ├── java/com/workstamp/camera/
│       │   │   ├── WatermarkCameraApplication.kt         # 应用入口：初始化日志、样式注册表、设置/定位/照片仓库
│       │   │   ├── i18n/                                 # 多语言集中管理（见 3.5）
│       │   │   │   ├── AppLanguage.kt                    # 设置页语言选项：跟随系统 / 简体中文 / English
│       │   │   │   ├── LocaleManager.kt                  # 切换与读取应用语言、同步内容语言、语言变化监听
│       │   │   │   ├── ContentLanguage.kt                # 水印与地址使用的内容语言（ZH / EN）
│       │   │   │   ├── UiText.kt                         # ViewModel 输出的可本地化文案
│       │   │   │   ├── WatermarkTextCatalog.kt           # 水印词表：默认标签、地点前缀、星期、12 小时制
│       │   │   │   └── GeoLanguage.kt                    # 各逆地理 / IP 定位服务的语言参数
│       │   │   ├── ui/
│       │   │   │   ├── base/
│       │   │   │   │   └── FontScaleActivity.kt          # 所有页面基类：四档字体缩放、Edge-to-Edge 安全区、同步内容语言
│       │   │   │   ├── splash/
│       │   │   │   │   └── SplashActivity.kt             # 开屏页：系统启动画面与第一帧对齐后直接揭掉，再淡入 Lottie，提前启动定位，轻触跳过
│       │   │   │   ├── camera/
│       │   │   │   │   ├── CameraActivity.kt             # 主拍照页：取景、快门、比例、闪光灯、水印样式面板、定位状态
│       │   │   │   │   ├── CameraViewModel.kt            # 相机状态、权限、防连拍、后台合成与保存流程
│       │   │   │   │   ├── CameraUiState.kt              # 拍照页不可变 UI 状态
│       │   │   │   │   ├── GridOverlayView.kt            # 取景辅助九宫格
│       │   │   │   │   ├── WatermarkOverlayView.kt       # 取景实时水印：与成片同一绘制器，横持时随方向旋转，宽幅时让开操作栏
│       │   │   │   │   ├── StylePreviewCrop.kt           # 样式面板缩略图的完整截取与按卡片比例留边
│       │   │   │   │   └── ZoomTrackLayout.kt            # 焦距快捷档位胶囊条
│       │   │   │   ├── common/
│       │   │   │   │   ├── AppToast.kt                   # 全应用统一的深色胶囊提示
│       │   │   │   │   ├── DeleteConfirmDialog.kt        # 统一风格确认框（删除确认、媒体管理引导共用）
│       │   │   │   │   ├── LegacyDeleteAccess.kt         # Android 8~9 删除照片前申请存储写权限
│       │   │   │   │   └── ManageMediaAccess.kt          # Android 12+「媒体管理」权限引导，开启后删除不再弹系统确认
│       │   │   │   ├── gallery/
│       │   │   │   │   ├── GalleryActivity.kt            # 系统相册页：按日期分组、多选批量分享与删除
│       │   │   │   │   ├── GalleryViewModel.kt           # 相册数据加载、日期分组与多选状态
│       │   │   │   │   ├── PhotoAdapter.kt               # 日期分组 + 缩略图网格适配器
│       │   │   │   │   └── PhotoThumbnailLoader.kt       # 轻量缩略图加载器（不依赖第三方图片库）
│       │   │   │   ├── preview/
│       │   │   │   │   ├── PhotoPreviewActivity.kt       # 大图预览：左右翻页、分享、二次确认删除
│       │   │   │   │   └── ZoomableImageView.kt          # 支持双指缩放的大图控件，默认完整显示水印
│       │   │   │   └── settings/
│       │   │   │       ├── SettingsActivity.kt           # 设置页：主题、语言、字体、画质、水印位置与显示项、关于
│       │   │   │       └── SettingsViewModel.kt          # 读写 DataStore 中的设置
│       │   │   ├── camera/
│       │   │   │   ├── CameraService.kt                  # CameraX 绑定、拍照、变焦、闪光灯模式
│       │   │   │   ├── CameraController.kt               # 持机方向判断，决定成片旋转角度
│       │   │   │   └── CaptureTempFiles.kt               # 拍照临时文件登记与清理
│       │   │   ├── location/
│       │   │   │   ├── LocationService.kt                # 定位服务接口，隔离底层实现与 UI
│       │   │   │   ├── LocationState.kt                  # 对外暴露的定位状态机
│       │   │   │   ├── LocationRepository.kt             # 定位总调度：定位源、逆地理链、地址缓存、时效与精度校验
│       │   │   │   ├── NativeLocationProvider.kt         # Android 原生 LocationManager（GPS/NETWORK/PASSIVE）
│       │   │   │   ├── GmsFusedLocationProvider.kt       # Google Play 融合定位，无 GMS 设备自动跳过
│       │   │   │   ├── IpLocationFallbackProvider.kt     # 室内或无 SIM 卡时的网络 IP 城市级兜底定位
│       │   │   │   ├── GeocodingProvider.kt              # 逆地理编码接口
│       │   │   │   ├── ChainedGeocodingProvider.kt       # 多级逆地理责任链，按顺序尝试各提供者
│       │   │   │   ├── BaiduGeocodingProvider.kt         # 百度逆地理（仅国内坐标，AK 加密读取）
│       │   │   │   ├── BaiduQuota.kt                     # 百度调用配额与限速
│       │   │   │   ├── BaiduFaultInjector.kt             # 百度故障注入（仅 debug，用于验证兜底链）
│       │   │   │   ├── NativeGeocodingProvider.kt        # Android Geocoder（API 33+ 异步 / API 26-32 后台线程）
│       │   │   │   ├── NominatimGeocodingProvider.kt     # OpenStreetMap Nominatim 全球兜底
│       │   │   │   ├── OfflineCityGeoProvider.kt         # 离线 city_geo.json 行政区划兜底
│       │   │   │   ├── CoordinateTextProvider.kt         # 最后一级兜底：直接显示经纬度
│       │   │   │   └── CancellableHttp.kt                # 可随协程取消的轻量 HTTP 请求
│       │   │   ├── watermark/
│       │   │   │   ├── WatermarkConfig.kt                # 水印输入：时间、日期、地点、样式、位置、语言
│       │   │   │   ├── WatermarkConfigFactory.kt         # 按设置与时刻组装水印配置，取景预览与快门成片共用
│       │   │   │   ├── WatermarkStyle.kt                 # 经典样式的视觉参数与比例
│       │   │   │   ├── WatermarkLayout.kt                # 平台无关的水印几何排版（单测与真机一致）
│       │   │   │   ├── WatermarkTextLayout.kt            # 多行文本排版，地点超长自动换行
│       │   │   │   ├── WatermarkPainter.kt               # 绘制器基类与经典样式绘制器，成片与样式缩略图共用
│       │   │   │   ├── WatermarkRenderer.kt              # 核心渲染器：在 Canvas 上绘制水印并压缩输出 JPEG
│       │   │   │   ├── WatermarkBitmapProcessor.kt       # 高分辨率成片合成（后台串行，控制位图内存）
│       │   │   │   ├── WatermarkTemplateRegistry.kt      # 样式注册表：加载 assets 样式 JSON，按 id 与语言取样式
│       │   │   │   ├── spec/
│       │   │   │   │   ├── TemplateSpecLoader.kt         # 样式 JSON 解析与校验（含 i18n 译文）
│       │   │   │   │   └── WatermarkTemplateSpec.kt      # 样式数据模型、字段定义、按语言本地化
│       │   │   │   └── templates/
│       │   │   │       ├── BigTimePainter.kt             # 简约时间：超大时间 + 日期星期 + 地点
│       │   │   │       ├── InfoStripPainter.kt           # 底部信息条：整宽半透明条
│       │   │   │       ├── MinimalPainter.kt             # 极简角标：单行小字
│       │   │   │       └── WorkCardPainter.kt            # 工作记录卡片：标题栏 + 分行字段
│       │   │   ├── data/
│       │   │   │   ├── local/
│       │   │   │   │   └── AppDataStore.kt               # 全应用唯一 DataStore 实例与设置键定义
│       │   │   │   └── repository/
│       │   │   │       ├── PhotoRepository.kt            # 照片保存到 MediaStore、查询与删除
│       │   │   │       ├── SettingsRepository.kt         # 设置读写，冷启动同步缓存字体与主题
│       │   │   │       └── MediaStoreChangeTracker.kt    # 监听系统相册变化，维护版本号触发刷新
│       │   │   ├── model/
│       │   │   │   ├── PhotoInfo.kt                      # 已保存照片的元数据
│       │   │   │   ├── LocationInfo.kt                   # 统一位置数据模型
│       │   │   │   ├── AddressResult.kt                  # 逆地理结果与地址来源
│       │   │   │   ├── CoordinateSystem.kt               # 坐标系标注（WGS-84 / GCJ-02 / BD-09）
│       │   │   │   └── AppSettings.kt                    # 设置模型与主题、字体、画质、比例等枚举
│       │   │   └── utils/
│       │   │       ├── AppLogger.kt                      # 统一日志工具（分级输出、写入文件）
│       │   │       ├── LogFileSink.kt                    # 滚动日志文件写入
│       │   │       ├── LogExporter.kt                    # 导出诊断日志（设置页连点「关于」触发）
│       │   │       ├── AddressFormatter.kt               # 地址格式化为「城市 · 详细地址」
│       │   │       ├── BitmapUtils.kt                    # 高分辨率位图解码与方向归正
│       │   │       ├── CoordinateConverter.kt            # GCJ-02 <-> WGS-84 显式单向转换
│       │   │       ├── DateTimeUtils.kt                  # 时间、日期、星期格式化（随语言切换）
│       │   │       ├── ExifHelper.kt                     # 写入拍摄时间、方向与 GPS 等 EXIF 信息
│       │   │       ├── KeyCipher.kt                      # 本地密钥解码（与构建期编码对应）
│       │   │       ├── MultiTapDetector.kt               # 连击识别
│       │   │       └── PermissionUtils.kt                # 最小权限检查
│       │   └── res/
│       │       ├── layout/                               # 页面与列表项布局
│       │       ├── drawable/                             # 图标与背景
│       │       ├── raw/                                  # 开屏 Lottie 动效
│       │       ├── mipmap-*/                             # 应用图标
│       │       ├── values/                               # 默认（英文）字符串、颜色、主题
│       │       ├── values-zh/                            # 简体中文字符串
│       │       ├── values-night/                         # 深色模式颜色
│       │       └── xml/                                  # 文件共享路径、备份规则、locales_config.xml
│       ├── test/java/com/workstamp/camera/               # JVM 单元测试（含 MockLocationProvider 等测试替身）
│       └── androidTest/java/com/workstamp/camera/        # 真机仪器测试
├── docs/
│   ├── PRD.md                                            # 产品需求
│   ├── TECH_STACK.md                                     # 技术选型
│   ├── ARCHITECTURE.md                                   # 架构设计（本文档）
│   ├── DEVELOPMENT_PLAN.md                               # 开发计划
│   ├── TEST_PLAN.md                                      # 测试计划
│   └── WATERMARK_TEMPLATES.md                            # 水印样式 JSON 规则
├── scripts/                                              # 真机验证与性能测量脚本
├── local.properties.template                             # 不含真实 Key 的配置模板
├── README.md                                             # 中文说明
├── README_en.md                                          # 英文说明
└── .gitignore                                            # Git 忽略规则
```

> 调整说明：相比建议目录新增 `ui/base/FontScaleActivity.kt`（集中承载四档字体缩放 `attachBaseContext`）、`MockLocationProvider.kt`（位于测试目录，支撑无 API Key 时的模块联调与单测）、`utils/CoordinateConverter.kt`（明确区分并安全转换 GCJ-02 与 EXIF WGS-84 坐标）、`utils/AppLogger.kt`（统一日志规范）和 `i18n/`（多语言集中管理）。

---

## 3. 核心模块详细设计

### 3.1 相机模块（CameraX）

- **绑定策略**：仅绑定 `Preview` 与 `ImageCapture` 两个 UseCase，保持启动极速与高兼容性。
- **分辨率策略**：`ImageCapture` 使用 `ResolutionSelector` 搭配 `AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY`，不主动设低分辨率上限，默认选择镜头支持的最高 4:3 JPEG 分辨率；`captureMode` 采用 `CAPTURE_MODE_MAXIMIZE_QUALITY`（或根据真机延迟实测在高质量与响应间平衡，绝不降低像素分辨率）。
- **取景一致与旋转**：
  - `UseCaseGroup` 绑定 `ViewPort(Rational(vw, vh), displayRotation)`，确保预览与成片裁切一致。
  - 通过 `OrientationEventListener` 监听物理持机方向，仅更新 `imageCapture.targetRotation` 与水印绘制方向，**不**把物理旋转角传入 `ViewPort`。
  - 绑定失败时自动降级（移除 `ViewPort` 重试），设备无闪光灯或无前置摄像头时自动隐藏/禁用对应按钮。
  - 1:1 / 4:3 的取景夹在实心上下栏之间。16:9 / 全屏把取景铺到屏幕边缘，上下栏改为外沿略深、靠画面一侧透明的渐变，变焦槽改为半透明，避免整块挡住画面。
- **生命周期**：绑定到 `CameraActivity` 生命周期，页面销毁时释放监听与单线程拍照执行器。

### 3.2 多级 GPS 定位与地址解析模块（国内百度增强 + 全球兜底）

```mermaid
flowchart LR
    GPS["NativeLocationProvider (GPS > NETWORK > PASSIVE, WGS-84)"] --> Repo["LocationRepository"]
    Baidu["BaiduGeocodingProvider (AK 加密存储, 主逆地理)"] --> Repo
    NativeGeo["NativeGeocodingProvider (Geocoder 跟随应用语言, 兜底1)"] --> Repo
    Offline["OfflineCityGeoProvider (assets/city_geo.json, 离线兜底2)"] --> Repo
    Repo --> State["StateFlow<LocationState>"]
    State --> VM["CameraViewModel"]
```

- **密钥加密保护**：
  - 百度 AK 不以明文硬编码在源码中，从 `local.properties` 读取并在构建期进行 XOR+Base64 编码注入 `BuildConfig`，运行时由 `KeyCipher` 解密使用；仓库仅提供不含真实密钥的 `local.properties.template`。当前 release 构建把 `BAIDU_AK_ENC` 置空，不把 AK 打进安装包，百度通道自动跳过。
- **Android 原生定位与兜底链**：
  - **坐标获取**：`LocationManager` 优先使用 `GPS_PROVIDER`（高精度 WGS-84 原始坐标），`NETWORK_PROVIDER` 辅助加速首点，`PASSIVE_PROVIDER` 作为补充；统一记录坐标系（`WGS_84`）与精度、时间戳。
  - **地址解析级联**：
    1. 优先尝试百度逆地理编码（带 5 秒超时，将 WGS-84 显式指定 `coordtype=wgs84ll` 避免坐标系混用）；
    2. 百度 AK 未配置、额度受限或网络/服务异常时，自动降级至 Android 原生 `Geocoder(context, Locale.SIMPLIFIED_CHINESE)`（API 33+ 使用异步 `GeocodeListener`，API 26~32 在 `Dispatchers.IO` 执行）；
    3. `Geocoder` 无结果时调用 OpenStreetMap Nominatim（全球可用，优先简体中文，没有中文时用当地语言或英文原文）；
    4. 完全离线或在线通道均无结果时，使用内置 `assets/city_geo.json` 就近匹配国内行政区划（距离阈值校验，防止跨区误报）；
    5. 离线数据未命中（如海外断网）但 GPS 有效时，显示经纬度文本（如 `48.8566°N, 2.3522°E`）；
    6. 无有效定位或缓存超过 2 分钟/精度超 200 米时，降级显示「位置暂不可用」，绝不阻塞拍照。
  - **国内外策略**：国内坐标先走百度增强；境外坐标（`CoordinateConverter.isOutOfChina`）不请求百度、不占配额，直接从第 2 步开始。
- **坐标系严格管理**：
  - `LocationInfo` 显式携带 `coordinateSystem: CoordinateSystem`（`WGS_84` / `GCJ_02` / `BD_09`）。
  - EXIF GPS 仅写入标准 `WGS_84` 真实坐标，绝不重复转换。

### 3.3 预览与成片一致的水印渲染引擎

- **统一计算模型**：
  - `WatermarkConfig`：时间文本、日期文本、星期文本、地点文本、字体倍率（`0.9f / 1.0f / 1.2f / 1.4f`）、显示开关（日期/星期）、锚点位置。
  - `WatermarkLayout.createWatermarkLayout(canvasWidth, canvasHeight, config, style)`：
    - 以 `basis = min(canvasWidth, canvasHeight)` 作为唯一缩放基准（消除横竖屏及不同分辨率下的尺寸偏差）。
    - 按固定比例计算：安全边距、左侧蓝紫色竖线宽/间距、第一行「打卡」蓝紫块与白色时间胶囊的宽高/圆角/字号、第二行日期星期 `StaticLayout`、第三行地点自动换行 `StaticLayout`（最大宽度受限于 `canvasWidth - 左右安全边距`，防止超出画面）。
  - `WatermarkRenderer`：提供 `draw(canvas, layout)`，内部拆分为 `drawDecorationLine()`、`drawCheckInLabel()`、`drawTimeLabel()`、`drawDateText()`、`drawLocationText()`。
- **双向复用**：
  - **实时预览**：`WatermarkOverlayView` 叠加在 `previewContainer` 中（取景框比例与成片一致），`onDraw` 按取景区域宽高调用与成片相同的 `WatermarkLayouts.painterFor(template).render(canvas, w, h, config)`。16:9 / 全屏时按顶栏和底栏高度把绘制原点移进可见区（只缩短被栏挡住的那一条边，不缩小取景短边），避免水印画到快门下面；成片没有操作栏，水印仍贴在照片边缘。
    - 配置由 `WatermarkConfigFactory.create(nowMs, settings, locationText, systemFontScale)` 生成，快门冻结成片时调用同一函数，地址也取拍照时同样会写入的有效定位。
    - `CameraActivity.observeUiState()` 在设置（样式、字体、位置、日期与星期、12/24 小时制）、定位状态变化以及每分钟整点时重算配置；配置未变不重绘，设置加载完成前不显示。
    - 页面固定竖屏，横持时按 `orientationDegrees` 逆向旋转画布并交换宽高，使水印落在横向成片对应的角上；转向时先淡出再在新角淡入（合计约 250ms），不瞬间跳角。
  - **样式缩略图**：在透明画布上绘制后由 `StylePreviewCrop` 按水印实际范围（含边距）截取，再居中贴到按卡片比例留边的渐变底图上，任何样式、任何语言的文字都完整显示。
  - **最终成片**：`WatermarkBitmapProcessor` 在将原始照片像素按 EXIF 归正后，传入成片实际像素宽高，调用同一套 `WatermarkLayout` + `WatermarkRenderer.draw(canvas, layout)`。
  - 因此预览与成片的相对位置、字体大小比例、换行断点、边距保持高度一致。

### 3.4 高分辨率图片合成、EXIF 与 MediaStore 保存流程

```mermaid
sequenceDiagram
    participant UI as CameraActivity
    participant VM as CameraViewModel
    participant Cam as CameraService
    participant Proc as WatermarkBitmapProcessor
    participant Repo as PhotoRepository
    participant MS as Android MediaStore

    UI->>VM: 点击拍照（冻结时间与定位快照）
    VM->>Cam: takePicture(internalTempFile)
    Cam-->>VM: 原始 JPEG 临时文件就绪
    VM->>Proc: Dispatchers.Default 合成水印
    Note over Proc: 1. 读取原始 EXIF Orientation<br/>2. 解码可变 Bitmap（尽量全分辨率，仅在 OOM 异常时兜底）<br/>3. 若需旋转则旋正并立即 recycle 原 Bitmap<br/>4. 调用 WatermarkRenderer 绘制水印<br/>5. 编码 JPEG 至输出临时文件并立即 recycle Bitmap
    VM->>Repo: Dispatchers.IO 写入 EXIF 并保存
    Note over Repo: 6. 使用 ExifInterface 写入 DateTime / Orientation=NORMAL / 有效 WGS-84 GPS<br/>7. MediaStore insert (IS_PENDING=1, Pictures/水印相机/)<br/>8. 流式拷贝最终 JPEG 至 MediaStore OutputStream<br/>9. 更新 IS_PENDING=0 完成发布（失败则 delete 占位项）<br/>10. finally 块清理全部内部临时文件
    Repo-->>VM: 返回 PhotoInfo / 明确错误
    VM-->>UI: 提示「照片已保存」并刷新相册缩略图
```

#### 高分辨率内存安全策略

- 绝不同时在内存中持有 2 份以上未回收的完整高分辨率 Bitmap。
- 旋转处理：若原始 EXIF 无需旋转（`ROTATION_0`），通过 `BitmapFactory.Options().apply { inMutable = true }` **就地解码为可变 Bitmap** 直接绘制，内存峰值仅 1 份位图；若需旋转，创建旋正副本后**立刻 `source.recycle()`**。
- 串行队列保护：通过单并发协程通道/锁处理照片合成，防止用户连续快拍导致多张 12MP~48MP 位图同时驻留内存引发 OOM。
- EXIF 先写入内部暂存 JPEG 文件再流式写入 MediaStore，避免在 `ParcelFileDescriptor` 上直接修改 EXIF 触发部分 ROM 兼容性问题。

---

### 3.5 多语言（i18n）

所有语言相关逻辑集中在 `i18n` 包，其他模块只调用它的接口：

- **语言选择与持久化**：`LocaleManager.apply()` 调用 `AppCompatDelegate.setApplicationLocales()`，由 AppCompat 保存（Android 13+ 系统保存，旧版本由 Manifest 中的 `AppLocalesMetadataHolderService` 自动保存）并重建页面。设置页在 Manifest 声明 `configChanges`（`locale|layoutDirection` 及部分 ROM 从「跟随系统」切换时附带的键盘、屏幕布局等配置位，不含 `uiMode`，深浅色仍由 AppCompat 重建），语言（及字号）变化时不走系统销毁重建，而是以新实例淡入覆盖旧页面并保留滚动位置，避免整页闪烁；不写 DataStore，避免两份数据不一致。`res/xml/locales_config.xml` 声明支持的语言。
- **界面文案**：全部放在 `values/strings.xml`（英文默认）与 `values-zh/strings.xml`（简体中文），键集合由 `LocaleCatalogTest` 保证一致；ViewModel 只输出 `UiText`，由页面 `resolve()`。
- **内容语言**：`FontScaleActivity.onCreate` 调用 `LocaleManager.sync()`，按页面实际资源语言刷新 `ContentLanguage.current`（中文为 ZH，其余为 EN）；变化时通知监听者，`LocationRepository.onContentLanguageChanged()` 丢弃旧语言地址并重新解析。
- **水印文字**：`WatermarkTextCatalog` 提供默认字段标签、地点前缀、「位置暂不可用」、星期与 12 小时制格式；样式名与自定义标签来自样式 JSON 的 `i18n` 块，`WatermarkTemplateSpec.localized(lang)` 生成本地化副本，绘制器不感知语言。
- **地址语言**：`GeoLanguage` 统一生成百度 `language`、Nominatim `accept-language`、ipwho.is `lang` 与 Geocoder `Locale`。离线 `city_geo.json` 只有中文，英文环境下离线兜底仍显示中文行政区划。
- **日志**：保持中文，不参与多语言。

新增语言：在 `AppLanguage`、`ContentLanguage`、`WatermarkTextCatalog`、`GeoLanguage` 中各补一项，新增 `values-<lang>/strings.xml` 与样式 JSON 的 `i18n.<lang>`，并在 `locales_config.xml` 与 `build.gradle.kts` 的 `localeFilters` 中登记。

## 4. 全局四档字体缩放方案

- 定义 `FontScaleLevel`：`SMALL(0.9f)`、`STANDARD(1.0f)`、`LARGE(1.2f)`、`EXTRA_LARGE(1.4f)`，持久化于 `AppDataStore`。
- 所有 Activity 继承 `FontScaleActivity`，在 `attachBaseContext(newBase)` 中将 `configuration.fontScale` 设置为 `systemFontScale * appFontScale.factor`（同时设置合理上限如 `1.8f` 防止极端系统缩放+特大档叠加导致屏幕无法显示）。
- XML 布局全面使用 `sp`（文字）、`wrap_content` / `minHeight`（容器）、`ScrollView`（设置页）与 `ConstraintLayout` 弹性约束，保证在 `1.4x` 特大字体下无文字截断、无按钮重叠。
- 水印渲染引擎同步读取 `AppSettings.fontScale.factor` 乘入文字字号计算，且 `WatermarkLayout` 根据新字号动态重算行高与换行。

---

## 5. 权限与隐私设计

| 权限 | 用途 | 申请时机 | 拒绝后处理 |
|---|---|---|---|
| `android.permission.CAMERA` | 相机预览与拍照 | 进入主拍照页首次申请 | 展示通俗中文说明与「去授权/打开设置」大按钮 |
| `android.permission.ACCESS_FINE_LOCATION` / `ACCESS_COARSE_LOCATION` | 前台获取拍摄地点与 GPS | 同意隐私告知后申请 | **不阻塞拍照**；有网时按网络 IP 估算城市级地址，顶部和水印只显示地址本身（不写 EXIF 坐标）；没有地址时顶部才提示授权或开启定位；无网时水印显示「位置暂不可用」 |
| `android.permission.INTERNET` / `ACCESS_NETWORK_STATE` | 在线逆地理编码与 IP 城市估算 | 普通权限（无需弹窗） | 无网络时静默降级，拍照与保存完全正常 |
| `android.permission.WRITE_EXTERNAL_STORAGE`（仅 `maxSdkVersion="28"`） | 仅兼容 Android 8.0~9.0 写入 MediaStore | 仅 API 26~28 按需申请 | 提示需要存储权限以保存照片 |

- **严禁申请**：`ACCESS_BACKGROUND_LOCATION`、`READ_PHONE_STATE`、`MANAGE_EXTERNAL_STORAGE` 及一切与拍照记录无关的权限。
- **数据本地化**：所有照片仅保存在用户设备本地 `Pictures/水印相机/`，应用不含任何照片上传逻辑。
