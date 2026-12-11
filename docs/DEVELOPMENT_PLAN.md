# 水印相机（Android）V1.0 分阶段开发计划（DEVELOPMENT_PLAN）

## 1. 实施原则

- 严格遵循 `Plan First → Research → Design → Implement → Test → Review → Deliver`。
- 按阶段串行推进，每个阶段结束必须执行独立编译、单元测试与阶段交付报告，暂停等待用户确认后方可进入下一阶段。
- 明确区分状态：**已完成**、**部分完成**、**未完成**、**待真实设备验证**。
- Gradle 构建严格遵循本地缓存优先策略（先执行 `--offline`，仅缺依赖时联网拉取）。

---

## 2. 阶段规划总览

| 阶段 | 名称 | 前置依赖 | 核心目标 | 关键验收命令 |
|---|---|---|---|---|
| 阶段 0 | 工程审计、技术调研和开发规划 | 无 | 完成环境审计、技术调研、架构设计与 5 份规划文档 | 文档核查 |
| 阶段 1 | 工程初始化 | 阶段 0 确认 | 搭建 Android XML + ViewBinding 工程骨架、图标、中文名称、本地密钥配置与日志体系 | `./gradlew assembleDebug` |
| 阶段 2 | CameraX 相机模块 | 阶段 1 | 实现 CameraX 预览、高分辨率拍照、前后摄切换、闪光灯、对焦变焦、旋转与异常恢复 | `./gradlew test assembleDebug` + 真机验证 |
| 阶段 3 | GPS 定位与多级地址模块 | 阶段 1 | 实现百度 AK 加密逆地理 + 原生 `LocationManager` (`GPS`/`NETWORK`/`PASSIVE`) + `Geocoder`（API 33+异步/26-32后台）+ 离线 `city_geo.json` 兜底与轻量缓存 | `./gradlew test assembleDebug` + 真机验证 |
| 阶段 4 | 水印渲染引擎 | 阶段 1 | 实现蓝紫色打卡水印布局与渲染器、预览与成片共享引擎、多分辨率与四档字体缩放 | `./gradlew test assembleDebug` + 3 组分辨率成片验证 |
| 阶段 5 | 照片保存与 EXIF 模块 | 阶段 4 | 实现高分辨率合成流水线、EXIF 时间/方向/GPS 写入、MediaStore 原子发布与临时文件清理 | `./gradlew test assembleDebug` + 真机相册核验 |
| 阶段 6 | 主拍照页面与设置页面 | 阶段 2, 3, 4, 5 | 完成适老化主拍照页、实时水印预览、四档全局字体缩放、设置页与 DataStore 持久化 | `./gradlew test assembleDebug` + 真机 UI/大字验证 |
| 阶段 7 | 本地照片管理模块 | 阶段 5, 6 | 完成日期分组照片列表、缩略图、大图预览、系统分享、二次确认删除与分区存储适配 | `./gradlew test assembleDebug` + 真机验证 |
| 阶段 8 | 集成测试、真机验证与发布交付 | 阶段 7 | 完成全链路与异常测试、内存与连拍压测、APK 构建与安装验证、完善 README 与最终交付报告 | `./gradlew test assembleDebug` + 真机全项验收 |

---

## 3. 各阶段详细任务与验收标准

### 阶段 0：工程审计、技术调研和开发规划（当前阶段）

- **任务**：环境与目录审计、官方文档与版本核验、视觉规范定稿、输出 `PRD.md` / `TECH_STACK.md` / `ARCHITECTURE.md` / `DEVELOPMENT_PLAN.md` / `TEST_PLAN.md`。
- **验收**：全部规划文档完整可执行，待确认事项与风险明确列出，暂停等待用户确认。

### 阶段 1：工程初始化

- **任务**：
  1. 初始化 Gradle `8.14.5` + AGP `8.11.2` + Kotlin `2.0.21` 工程（`compileSdk = 35`, `targetSdk = 35`, `minSdk = 26`）。
  2. 配置 `applicationId = "com.workstamp.camera"`、应用名称「水印相机」、简体中文默认资源、ViewBinding。
  3. 导入确认后的应用图标。
  4. 建立完整源码包目录与 `WatermarkCameraApplication`、`AppLogger`、`FontScaleActivity`、`PermissionUtils`、`DateTimeUtils` 基础类。
  5. 配置 `local.properties.template` 与安全的 `AMAP_API_KEY` 读取机制、`.gitignore`。
  6. 声明最小必要权限清单（含 `WRITE_EXTERNAL_STORAGE maxSdkVersion=28`）。
- **验收**：`./gradlew assembleDebug` 成功；真机安装并成功启动；桌面名称显示「水印相机」；包名与权限符合规范。

### 阶段 2：CameraX 相机模块

- **任务**：实现 `CameraService`、`CameraController`、`CameraUiState`、`CameraViewModel` 相机能力（默认后置、前后摄切换、闪光灯、点击对焦、双指变焦、设备能力检测、最高分辨率 4:3 `ImageCapture`、持机方向更新、绑定失败降级恢复、连拍防重入与资源释放）。
- **验收**：预览流畅、拍照清晰、横竖屏方向正确、切后台/旋转无泄漏、拒绝权限有友好中文提示。

### 阶段 3：GPS 定位与多级地址模块

- **任务**：定义 `LocationInfo`、`AddressResult`、`CoordinateSystem`、`LocationState`、`LocationService`、`GeocodingProvider`；实现 `NativeLocationProvider`（`GPS_PROVIDER` 主、`NETWORK_PROVIDER` 辅、`PASSIVE_PROVIDER` 补充）、`BaiduGeocodingProvider`（AK 加密解密保护）、`NativeGeocodingProvider`（`Geocoder` 简体中文，API 33+ 异步 / API 26~32 后台线程）、`OfflineCityGeoProvider`（`assets/city_geo.json` 离线兜底）、`LocationRepository`（轻量缓存与时效精度校验）与 `CoordinateConverter`。
- **验收**：单元测试覆盖地址格式化、时效判断、坐标系转换、AK 加解密与离线匹配；真机验证原生定位+Geocoder+离线兜底全流程，配置真实百度 AK 后验证百度逆地理结果。

### 阶段 4：水印渲染引擎

- **任务**：实现 `WatermarkConfig`、`WatermarkStyle`、`WatermarkLayout`、`WatermarkTextLayout`、`WatermarkRenderer`、`WatermarkBitmapProcessor`、`WatermarkOverlayView`；按 PRD 3.3 视觉规范实现品牌配色（蓝紫色 `#3D3BE7`/`#403DF0`）、左侧竖线、「打卡 + 白色时间」胶囊、日期星期、自动换行地点；实现四档字体倍率与画布短边自适应缩放。
- **验收**：JVM 单元测试覆盖布局计算、换行、字体缩放、边界防裁切；输出至少 3 组不同分辨率（如 1080×1440、3000×4000、4000×3000 横屏）的水印合成验收结果，与 PRD 3.3 视觉规范核对一致。

### 阶段 5：照片保存与 EXIF 模块

- **任务**：实现 `PhotoRepository` 与 `BitmapUtils`；完成内部临时文件拍照 → EXIF 归正 → 水印绘制 → EXIF 写入（`DateTimeOriginal`、`DateTimeDigitized`、`Orientation=NORMAL`、有效 WGS-84 GPS）→ MediaStore `IS_PENDING` 原子保存至 `Pictures/水印相机/yyyyMMdd_HHmmss[_SSS].jpg` → 临时文件清理与失败回滚。
- **验收**：系统相册立即可见、EXIF 字段经校验完整准确、连拍不覆盖、不留无水印副本与残留临时文件、失败有明确中文提示。

### 阶段 6：主拍照页面与设置页面

- **任务**：完成适老化 `CameraActivity` 完整 XML 布局（大拍照按钮、定位状态栏、闪光灯、切换镜头、相册缩略图入口、设置入口、实时水印预览）；完成 `SettingsActivity`、`SettingsViewModel`、`SettingsRepository`、`AppDataStore`（四档字体、日期/星期开关、24 小时制、图片质量、应用与隐私信息）。
- **验收**：打开直达相机页；四档字体（含 1.4x 特大）在主页面、设置页、水印预览与成片全部生效且无裁切；设置重启持久化；零广告零登录。

### 阶段 7：本地照片管理模块

- **任务**：完成 `GalleryActivity`、`GalleryViewModel`、`PhotoAdapter`（仅查询 `Pictures/水印相机/`、按日期分组、时间倒序、异步缩略图缓存）；完成 `PhotoPreviewActivity`（大图查看、系统分享、二次确认删除及 Android 11+ MediaStore 删除适配）。
- **验收**：照片列表顺序与分组准确、大图清晰、分享正常、二次确认后成功删除且不影响其他应用图片。

### 阶段 8：集成测试、真机验证与发布交付

- **任务**：按 `TEST_PLAN.md` 执行完整单元/集成/异常/真机测试（含连拍、弱 GPS、离线、拒权、横竖屏、高分辨率、特大字体、内存监控）；构建 Debug APK 与编写 Release 构建说明；完善 `README.md` 与最终交付报告。
- **验收**：所有 V1.0 验收清单逐项打勾通过，已知问题透明记录。
