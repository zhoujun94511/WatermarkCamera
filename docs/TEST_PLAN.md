# 水印相机（Android）V1.0 测试与验收计划（TEST_PLAN）

## 1. 测试策略

本项目采用四层质量保障体系：
1. **JVM 单元测试（`./gradlew test`）**：快速验证纯逻辑算法，不依赖真机。
2. **Android 集成测试（`./gradlew connectedDebugAndroidTest`）**：在真实设备或 Android 环境中验证 MediaStore、DataStore、ExifInterface 与 Bitmap 合成链路。
3. **异常与边界测试**：系统验证权限拒绝、GPS 关闭、离线无网、连续快拍、内存压力、存储不足等极端场景。
4. **真机全链路验收**：在已连接的真实 Android 手机上验证真实摄像头、真实定位、视觉还原度与适老化大字体体验。

> 严格禁止虚报测试通过；未执行或因缺少条件（如未配置百度 AK）受阻的用例必须如实标记。

---

## 2. 单元测试用例规划（JVM Unit Tests）

| 模块 | 测试类 | 覆盖用例 |
|---|---|---|
| 时间格式化 | `DateTimeUtilsTest` | 24 小时制/12 小时制格式化、中文星期（星期一~星期日）、日期格式 `yyyy/MM/dd`、EXIF 时间格式 `yyyy:MM:dd HH:mm:ss`、文件名格式 `yyyyMMdd_HHmmss` 与同秒冲突防重 |
| 水印布局引擎 | `WatermarkLayoutTest` | 短地点单行、超长地点自动换行（2~3 行）、四档字体倍率（0.9x/1.0x/1.2x/1.4x）缩放正确性、不同分辨率（1080×1440 / 3000×4000 / 4000×3000）短边比例一致性、安全边距与防越界钳位、日期/星期开关隐藏后高度收缩 |
| 地址格式化 | `AddressFormatterTest` | 标准省市区+POI/小区格式化为 `示例市 · 示例小区`、部分字段缺失时的降级拼接、空地址降级为「位置暂不可用」 |
| 定位时效与缓存 | `LocationValidityTest` | 2 分钟内高精度定位有效、超时缓存失效判废、低精度（>200m）判定降级、无效经纬度（0.0, 0.0）过滤 |
| 坐标系转换 | `CoordinateConverterTest` | GCJ-02 转 WGS-84 精度误差验证（典型中国大陆测试点）、防止二次重复转换（`CoordinateSystem` 类型守卫） |
| 照片命名与 EXIF 辅助 | `ExifHelperTest` | 经纬度十进制度转 EXIF 度分秒字符串、南北纬/东西经 Ref 计算、Orientation 角度映射（0/90/180/270） |
| 设置模型 | `AppSettingsTest` | 默认值核验（标准字体 1.0x、显示日期、显示星期、24 小时制、高清画质 95%） |

---

## 3. 集成测试用例规划

1. **高分辨率水印合成测试**：使用至少 3 组不同分辨率测试图（1080×1440 竖图、3000×4000 高清竖图、4000×3000 高清横图）执行 `WatermarkBitmapProcessor`，校验输出尺寸未被错误缩小、水印清晰无裁切、旋转归正正确。
2. **EXIF 写入与回读测试**：合成后写入 `DateTimeOriginal`、`Orientation=NORMAL`、WGS-84 GPS 坐标，重新用 `ExifInterface` 读取校验数值完全一致。
3. **MediaStore 保存与查询测试**：保存至 `Pictures/水印相机/`，校验 `IS_PENDING` 归零、相册查询能查到该图且按时间倒序、同秒连续保存不覆盖、临时目录零残留。
4. **DataStore 持久化测试**：修改全部设置项后重新读取，校验配置正确持久化。
5. **相册删除与隔离测试**：确认仅列出与删除本应用目录照片，不误删外部相册照片。

---

## 4. 异常与边界测试矩阵

| 场景 | 操作步骤 | 预期结果 |
|---|---|---|
| 相机权限首次拒绝 / 永久拒绝 | 启动拒权或勾选不再询问 | 显示通俗中文说明与「去授权 / 打开系统设置」大按钮，不崩溃 |
| 定位权限拒绝 | 拒绝定位权限后点击拍照 | 正常预览与拍照，照片正常保存；有网时水印和顶部都只显示 IP 估算的城市级地址、EXIF 无 GPS 坐标；没有地址时顶部提示「定位未授权 · 点此开启」；无网时显示「位置暂不可用」 |
| 系统 GPS 总开关关闭 | 关闭手机定位开关后打开应用 | 仍可正常拍照与保存；有网时水印和顶部都只显示 IP 估算的城市级地址、EXIF 无 GPS 坐标；无网时提示「定位未开启 · 点此设置」 |
| 飞行模式 / 完全断网 | 断开 Wi-Fi 与移动数据后拍照 | 拍照、合成、保存全程流畅无卡顿，无有效地址时显示「位置暂不可用」 |
| 逆地理编码失败/超时 | 弱网或模拟超时 | 拍照不卡死，超时后快速降级 |
| 连续快速点击拍照 | 5 秒内连续点击快门 5 次以上 | 串行防重入保护生效，不崩溃、不 OOM、文件名不覆盖、全部成功保存 |
| 横屏与倒置持机拍摄 | 分别竖屏、左横屏、右横屏拍照 | 成片像素方向正确，EXIF Orientation 正确，水印方向自然可读 |
| 前后摄像头切换 | 多次切换前置/后置并拍照 | 预览与成片无黑屏、无镜像错乱（水印文字必须正向可读，不可左右镜像） |
| 前后台切换与息屏恢复 | 拍照页切桌面/接电话/锁屏再返回 | 相机正常恢复预览，定位重新生效，无内存泄漏 |
| 特大字体（1.4x）+ 系统大字体 | 切换特大字体并开启系统大号字体 | 主页面、设置页、相册、大图详情、水印均完整显示，无按钮重叠或文字截断 |
| 存储空间不足 / MediaStore 失败 | 模拟写入异常 | 弹出清晰中文失败提示，清理临时文件与未完成 MediaStore 记录，绝不误报「已保存」 |

---

## 4.1 白盒场景链路（按代码调用链设计）

每条链路从用户可感知的入口出发，沿实际调用链逐个覆盖分支；外部依赖只在链路边界替换：
HTTP 通过 `HttpGet` 注入假响应，时钟通过构造参数注入，SharedPreferences 用内存实现，其余全部走真实代码。

| 链路 | 调用链 | 测试类 | 覆盖的关键分支 |
|---|---|---|---|
| A 地址解析 | 定位点 → `ChainedGeocodingProvider` → 百度 / Nominatim → `AddressFormatter`；无硬件点时 → `IpLocationFallbackProvider`（百度 IP → ipwho.is） | `GeocodingChainTest`、`AddressFormatterBranchTest` | 境外坐标、无 AK、配额不足均不发请求；coordtype 随坐标系变化；POI 只取 100 m 内最近的；HTTP 非 200 与网络异常降级；AK 无效（5）与日配额（302）熔断后续百度请求；Nominatim 1.1 s 限流与 GCJ-02 纠偏；中英文 `language` / `accept-language` / `lang` 参数；IP 兜底「国家 · 城市」与区县拼接、零坐标与缺字段丢弃；市辖区 / 县 / 省直辖县归一到省，街道与乡镇的区名前缀，原始地址去「中国」与邮编 |
| B 语言切换与地址缓存 | `LocaleManager.sync` → 监听 → `LocationRepository.onContentLanguageChanged` → 地址缓存 / 持久化 | `LocationLanguageSwitchTest` | 同语言命中缓存、跨语言不复用、切回原语言复用原条目；切换后清空当前点并回到 Idle；切换后跳过失败退避立即重试；持久化缓存写入并恢复语言字段；旧版无语言字段的缓存按中文处理；缓存过期与非法来源回退 |
| C 拍照保存 | 快门锁 → `launchSavePipeline`（合成 → EXIF → MediaStore）→ 提示 / 计数 / 清理 | `CameraCaptureChainTest`、`CameraViewModelTest` | `SecurityException` / `OutOfMemoryError` / 其他异常分别映射为对应的可本地化提示；失败不计张数、临时文件全部删除；成功不再弹提示；拍照失败立即释放快门并二次清扫临时文件；解绑与相机异常关闭快门、重新绑定清除错误；仅前置摄像头默认前置并禁用闪光灯；授权后清除永久拒绝标记 |
| D 水印样式多语言 | 样式 JSON `i18n` → `TemplateSpecLoader` 校验 → `WatermarkTemplateSpec.localized` → `WatermarkTemplateRegistry.resolve` | `TemplateI18nChainTest`、`LocaleCatalogTest` | 合法译文生效；标题仅在与名称相同时随名称翻译；自定义字段标签无译文时保留；不支持的语言与基准语言写进 i18n 时告警忽略；i18n 各层非对象、空串、超长、未知键、字段不在样式中逐项告警且样式不失效；英文长度上限；注册表忽略大小写、未知 id、无经典样式、空列表的回退顺序 |
| E 设置与语言模型 | 设置页三档 → `AppLanguage` → 资源语言 → `ContentLanguage` → `GeoLanguage` / `WatermarkTextCatalog` | `LanguageModelChainTest` | 语言码映射与未知语言回到跟随系统；只有中文 Locale（含繁体）映射为中文词表；样式语言键大小写与空格容错；各地址服务语言参数随内容语言切换；设置默认值、跟随系统字体倍率夹紧到 0.85~1.5、比例名非法回退 4:3 |
| F 真机多语言 | 设置页按钮 → AppCompat 应用语言 → 设置页淡入重开 → `FontScaleActivity` 同步 → 资源 / 水印成片 | `LocaleSwitchInstrumentedTest` | 全部字符串在中英文下按占位符格式化无异常、无残留占位符、英文不含中文（语言自称除外）；复数单复形式；`UiText.resolve`；`LocaleManager.sync` 仅在语言变化时通知；点击三档按钮后设置页以新实例切到目标语言、旧实例关闭，最后恢复；每个内置样式英文下可合成、无中文标签且与中文成片不同；英文「位置不可用」文案 |

**执行结果（2026-12-11，Android 16 / API 36 真机）**

| 项目 | 结果 |
|---|---|
| JVM 单元测试 | 197 个全部通过（新增白盒链路 58 个，取景水印与缩略图 9 个） |
| 真机集成测试 | 14 个全部通过（新增 `LocaleSwitchInstrumentedTest` 8 个、`WatermarkPreviewInstrumentedTest` 2 个） |
| JVM 覆盖率（JaCoCo） | 行 29.0% → 33.2%，分支 25.4% → 32.4%；百度 / Nominatim / IP 兜底 / 地址格式化 / 样式解析行覆盖均 ≥ 95%，`CameraViewModel` 61% → 82%，`LocationRepository` 51% → 61% |
| 真机界面冒烟 | `cmd locale set-app-locales` 切换中 / 英：相机页按钮与地址胶囊同步切换（中文地址换成英文地址），恢复跟随系统后应用语言为空 |

**已知边界（未在 JVM 覆盖，需真机或人工）**

- `NativeLocationProvider` 为 final 类，「定位进行中切换语言 → 立即重新解析」分支由真机冒烟验证（切换后地址胶囊变为英文）。
- Android 13+ 上 AppCompat 读写应用语言需要存活的 AppCompat 页面；单测与无页面场景调用 `LocaleManager.apply` 不生效，应用内只从设置页调用，符合预期。
- 离线城市库 `city_geo.json` 只有中文，英文下离线兜底地址仍为中文；百度 `language=en` 的返回质量依赖真实 AK，未在测试中验证。

---

## 5. 真机专项验收清单

在真实 Android 手机上逐项验证并记录实测数据：

- [ ] 冷启动至相机首帧预览耗时（目标 < 1.5s）
- [ ] 后置摄像头实际输出最高分辨率（确认未降采样至 1080P）
- [ ] 连续拍摄 20 张高分辨率照片内存曲线与稳定性（无 OOM / 无明显上涨）
- [ ] 水印成片按 PRD 3.3 视觉规范核对（配色、竖线、胶囊、字号层次、换行）
- [x] 预览水印与最终成片水印位置/比例一致性对比（取景与快门共用 `WatermarkConfigFactory` 与同一绘制器；`WatermarkConfigFactoryTest` 断言同一时刻同一设置配置完全相同，`WatermarkPreviewInstrumentedTest` 断言四个持机方向下水印落在成片对应的角上；2026-12-11 真机截图确认选择样式后取景水印立即切换）
- [x] 水印样式面板缩略图完整显示（`StylePreviewCropTest` + 真机逐样式、中英文断言截取区域包含完整水印；真机截图确认五个样式均无裁切）
- [ ] 户外真实 GPS 定位精度与中文地址展示效果（配置百度 AK 的调试包上执行；release 包不打入 AK，走系统与公开兜底）
- [ ] 系统相册可见性、EXIF 详情检查、微信/系统分享、二次确认删除

---

## 5.1 Android 跨版本兼容验证矩阵（API 26 ~ API 36）

| 系统版本区间 | 关键系统特性差异 | 重点验证项 |
|---|---|---|
| **Android 8.0 ~ 9.0（API 26~28）** | 传统外部存储权限、`Geocoder` 同步阻塞 API、旧版缩略图解码 | `WRITE_EXTERNAL_STORAGE` 按需申请、`Pictures/水印相机/` 写入与媒体扫描、`Geocoder` 后台线程不阻塞主线程、采样缩略图流畅加载 |
| **Android 10 ~ 12L（API 29~32）** | Scoped Storage 分区存储、`IS_PENDING` 发布、`loadThumbnail`、旧版 `Geocoder` | 无存储权限弹窗即可保存与查询本应用目录照片、`IS_PENDING` 失败回滚清理 |
| **Android 13 ~ 14（API 33~34）** | `Geocoder.GeocodeListener` 异步 API、200% 非线性系统字体缩放 | 异步逆地理回调与超时降级、特大应用字体叠加系统大字体不裁切（上限 1.8x 保护） |
| **Android 15 ~ 16（API 35~36）** | 强制 Edge-to-Edge 全面屏、挖孔屏/手势导航条安全区、16 KB 页对齐趋势 | 四大页面顶部栏不被状态栏/挖孔屏遮挡、底部栏不被手势条遮挡、浅/深色状态栏图标对比度清晰 |

---

## 6. 标准测试命令

命令以 macOS / Linux 的 `./gradlew` 为例，Windows 换成 `.\gradlew.bat`；依赖已缓存时可追加 `--offline`。

```bash
# 单元测试
./gradlew testDebugUnitTest

# Debug APK 构建
./gradlew assembleDebug

# JVM 覆盖率报告：app/build/reports/coverage/test/debug/index.html
./gradlew createDebugUnitTestCoverageReport

# 真机安装与集成测试（有连接真机时）
./gradlew installDebug
./gradlew connectedDebugAndroidTest

# 保留应用数据的真机集成测试（connectedDebugAndroidTest 结束后会卸载应用并清空数据）
./gradlew installDebug installDebugAndroidTest
adb -s <设备序列号> shell am instrument -w com.workstamp.camera.test/androidx.test.runner.AndroidJUnitRunner

# 真机回归脚本（Windows 可直接运行 .ps1；macOS / Linux 需 PowerShell 7）
pwsh ./scripts/verify-devices.ps1 -Serial <设备序列号>
pwsh ./scripts/verify-location-fallback.ps1 -Serial <设备序列号>
```
