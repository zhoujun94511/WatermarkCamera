# 水印样式配置规则

水印样式 = **版式**（代码实现，负责"怎么排"）+ **样式配置**（JSON，负责"排什么、什么颜色、多大"）。

- 样式配置目录：`app/src/main/assets/watermark_templates/`
- 解析与校验：`watermark/spec/TemplateSpecLoader.kt`
- 版式与参数声明：`watermark/WatermarkPainter.kt`（`classic`、公共参数）、`watermark/templates/*Painter.kt`
- 构建门禁：`validateWatermarkTemplates`（`mergeDebugAssets` / `mergeReleaseAssets` 之前执行，失败即构建失败）

本文档中的参数表由 `TemplateRulesDocTest` 与代码逐项比对，改了代码里的默认值或范围必须同步更新本文档，否则构建失败。

## 1. 文件规则

| 规则 | 说明 |
| --- | --- |
| 文件名 | `<id>.json`，与 JSON 内 `id` 完全一致 |
| 编码 | UTF-8，不带 BOM |
| 大小 | 单个文件不超过 16KB |
| 目录 | 只允许 `.json` 文件，不得放说明、备份或其他文件 |
| 重复键 | 任意层级出现重复键都视为非法（解析器会静默覆盖，极易误改） |

## 2. 顶层字段

| 字段 | 必填 | 类型 | 规则 |
| --- | --- | --- | --- |
| `schemaVersion` | 是 | 整数 | 当前只支持 `1` |
| `id` | 是 | 字符串 | 仅小写字母、数字、下划线，1~40 位；全局唯一；设置中按 id 保存 |
| `label` | 是 | 字符串 | 样式面板显示的名称，1~6 个字，不得含控制字符；全局唯一 |
| `layout` | 是 | 字符串 | 版式 id：`classic` / `bigtime` / `card` / `strip` / `minimal` |
| `order` | 否 | 整数 | 面板排序，升序；缺省 1000；内置样式之间不得重复 |
| `title` | 否 | 字符串 | 卡片标题（`card` 版式使用），1~12 个字，缺省取 `label` |
| `fields` | 否 | 数组 | 显示的字段及顺序，缺省取版式默认字段 |
| `colors` | 否 | 对象 | 颜色覆盖，缺省取版式默认值 |
| `metrics` | 否 | 对象 | 尺寸比例覆盖，缺省取版式默认值 |
| `i18n` | 否 | 对象 | 非简体中文语言的译文，见第 8 节；内置样式必须提供 `en` |

不认识的顶层字段会产生告警；内置样式要求零告警。

## 3. 字段 `fields`

每项为 `{ "key": "...", "label": "..." }`。`label` 为行首标签或角标文字，1~4 个字，缺省取默认标签。

| key | 默认标签 | 含义 |
| --- | --- | --- |
| `time` | 时间 | 拍摄时间 |
| `date` | 日期 | 日期与星期（受设置中"显示日期/星期"控制） |
| `location` | 地点 | 地点 |
| `badge` | 打卡 | 角标文字本身（仅 `classic`） |

| 版式 | 支持的字段 | 必需字段 |
| --- | --- | --- |
| `classic` | badge, time, date, location | badge, time, location |
| `bigtime` | time, date, location | time |
| `card` | time, date, location | 无（至少一个） |
| `strip` | time, date, location | time |
| `minimal` | time, date, location | 无（至少一个） |

## 4. 颜色 `colors`

格式 `#RRGGBB`（不透明）或 `#AARRGGBB`。文字类颜色（键名以 `text` / `title` / `label` 结尾）不透明度不得低于 `0xCC`。

## 5. 尺寸比例 `metrics`

除注明"占宽度"的参数外，均为相对画布短边的比例（像素 = 短边 × 比例），因此在任意分辨率与画面比例下观感一致。字号类参数会再乘以用户的字体倍率。

### 公共参数（`bigtime` / `card` / `strip` / `minimal`）

| 参数 | 默认 | 最小 | 最大 | 含义 |
| --- | --- | --- | --- | --- |
| `horizontalMargin` | 0.050 | 0 | 0.15 | 水平边距 |
| `verticalMargin` | 0.048 | 0 | 0.15 | 垂直边距 |
| `shadowRadius` | 0.005 | 0 | 0.02 | 文字阴影半径 |
| `shadowDy` | 0.002 | 0 | 0.02 | 文字阴影下移 |
| `lineSpacing` | 0.008 | 0 | 0.04 | 多行文字行距 |

| 颜色 | 默认 | 含义 |
| --- | --- | --- |
| `shadow` | `#B3000000` | 文字阴影 |

### 版式 `classic`

| 参数 | 默认 | 最小 | 最大 | 含义 |
| --- | --- | --- | --- | --- |
| `horizontalMargin` | 0.050 | 0 | 0.15 | 水平边距 |
| `verticalMargin` | 0.048 | 0 | 0.15 | 垂直边距 |
| `decorationLineWidth` | 0.0068 | 0 | 0.03 | 左侧竖线宽度 |
| `decorationLineGap` | 0.036 | 0 | 0.1 | 竖线与内容间距 |
| `capsuleCornerRadius` | 0.017 | 0 | 0.06 | 胶囊圆角 |
| `badgeTextSize` | 0.056 | 0.015 | 0.12 | 角标字号 |
| `timeTextSize` | 0.060 | 0.015 | 0.12 | 时间字号 |
| `badgeHorizontalPadding` | 0.026 | 0 | 0.08 | 角标水平内边距 |
| `timeHorizontalPadding` | 0.028 | 0 | 0.08 | 时间水平内边距 |
| `capsuleVerticalPadding` | 0.018 | 0 | 0.06 | 胶囊垂直内边距 |
| `infoTextSize` | 0.0385 | 0.015 | 0.1 | 日期与地点字号 |
| `rowGapAfterCapsule` | 0.026 | 0 | 0.08 | 胶囊下方间距 |
| `rowGapBetweenInfo` | 0.014 | 0 | 0.08 | 信息行间距 |
| `locationLineSpacing` | 0.008 | 0 | 0.04 | 地点行距 |
| `locationWidthFraction` | 0.54 | 0.3 | 1 | 地点最大宽度（占画布宽度） |
| `textShadowRadius` | 0.005 | 0 | 0.02 | 文字阴影半径 |
| `textShadowDy` | 0.002 | 0 | 0.02 | 文字阴影下移 |

| 颜色 | 默认 | 含义 |
| --- | --- | --- |
| `accentLine` | `#FF403DF0` | 左侧竖线 |
| `badgeBackground` | `#FF3D3BE7` | 角标底色 |
| `badgeText` | `#FFFFFFFF` | 角标文字 |
| `timeBackground` | `#FFFFFFFF` | 时间底色 |
| `timeText` | `#FF111111` | 时间文字 |
| `infoText` | `#FFFFFFFF` | 日期与地点文字 |
| `textShadow` | `#B3000000` | 文字阴影 |

### 版式 `bigtime`

| 参数 | 默认 | 最小 | 最大 | 含义 |
| --- | --- | --- | --- | --- |
| `timeSize` | 0.150 | 0.04 | 0.30 | 时间字号 |
| `infoSize` | 0.040 | 0.015 | 0.10 | 日期与地点字号 |
| `gap` | 0.028 | 0 | 0.10 | 时间、竖线、日期之间的间距 |
| `barWidth` | 0.006 | 0 | 0.03 | 竖线宽度 |
| `barHeightFraction` | 0.62 | 0.2 | 1 | 竖线高度（占时间行高） |
| `columnGap` | 0.006 | 0 | 0.05 | 日期与星期两行间距 |
| `locationGap` | 0.018 | 0 | 0.10 | 时间行与地点间距 |
| `locationWidthFraction` | 0.80 | 0.3 | 1 | 地点最大宽度（占画布宽度） |

| 颜色 | 默认 | 含义 |
| --- | --- | --- |
| `text` | `#FFFFFFFF` | 文字 |
| `accent` | `#FF403DF0` | 竖线 |

### 版式 `card`

| 参数 | 默认 | 最小 | 最大 | 含义 |
| --- | --- | --- | --- | --- |
| `widthRatio` | 0.70 | 0.3 | 1.2 | 卡片宽度（超出画布时收窄到画布内） |
| `padding` | 0.030 | 0 | 0.10 | 卡片内边距 |
| `radius` | 0.022 | 0 | 0.10 | 卡片圆角 |
| `titleSize` | 0.044 | 0.015 | 0.12 | 标题字号 |
| `titlePaddingV` | 0.016 | 0 | 0.08 | 标题栏垂直内边距 |
| `rowSize` | 0.036 | 0.015 | 0.10 | 行文字字号 |
| `rowGap` | 0.014 | 0 | 0.08 | 行间距 |
| `labelGap` | 0.024 | 0 | 0.10 | 标签列与值之间的间距 |

| 颜色 | 默认 | 含义 |
| --- | --- | --- |
| `header` | `#FF3D3BE7` | 标题栏底色 |
| `background` | `#B3191B23` | 卡片底色 |
| `title` | `#FFFFFFFF` | 标题文字 |
| `label` | `#FFC5C6D1` | 行首标签 |
| `text` | `#FFFFFFFF` | 行内容 |

### 版式 `strip`

| 参数 | 默认 | 最小 | 最大 | 含义 |
| --- | --- | --- | --- | --- |
| `paddingV` | 0.028 | 0 | 0.10 | 信息条垂直内边距 |
| `gap` | 0.030 | 0 | 0.10 | 时间、分隔线、信息列间距 |
| `separatorWidth` | 0.005 | 0 | 0.03 | 分隔线宽度 |
| `timeSize` | 0.085 | 0.03 | 0.20 | 时间字号 |
| `infoSize` | 0.034 | 0.015 | 0.10 | 信息列字号 |
| `timeMaxFraction` | 0.65 | 0.3 | 0.85 | 时间区最大宽度（占内容宽度） |
| `infoGap` | 0.010 | 0 | 0.05 | 信息列行间距 |

| 颜色 | 默认 | 含义 |
| --- | --- | --- |
| `background` | `#99000000` | 信息条底色 |
| `text` | `#FFFFFFFF` | 文字 |
| `accent` | `#FF403DF0` | 分隔线 |

### 版式 `minimal`

| 参数 | 默认 | 最小 | 最大 | 含义 |
| --- | --- | --- | --- | --- |
| `textSize` | 0.034 | 0.015 | 0.10 | 字号 |
| `maxWidthFraction` | 0.70 | 0.3 | 1 | 最大宽度（占画布宽度），超出换行 |

| 颜色 | 默认 | 含义 |
| --- | --- | --- |
| `text` | `#FFFFFFFF` | 文字 |

## 6. 错误处理

运行时（安装包内的配置不会出现这些情况，但会对远程下发等场景兜底）：

| 情况 | 处理 |
| --- | --- |
| JSON 无法解析、根节点不是对象、存在重复键 | 跳过整个文件 |
| `schemaVersion` 不支持、`id` 非法、`label` 为空或超长或含控制字符、`title` 超长或含控制字符 | 跳过整个文件 |
| `layout` 未知、缺少版式必需字段、没有可展示字段、`id` 与已加载样式重复 | 跳过整个文件 |
| 字段 key 未知或版式不支持、字段重复、字段标签超长 | 忽略该项并告警 |
| `i18n` 语言不支持、译文为空或超长、`fields` 引用本样式未配置的字段 | 忽略该项并告警，显示时回退中文文案或该语言默认标签 |
| 颜色格式非法、比例不是数字 | 回退版式默认值并告警 |
| 比例超出范围 | 夹紧到边界值并告警 |
| 未知的顶层字段、颜色键、比例键 | 忽略并告警 |
| 全部样式都不可用 | 回退代码内置的经典样式 |

构建门禁比运行时更严格：内置样式出现任何告警都会让构建失败。此外还要求：
- 每个样式在 1:1、3:4、9:16、9:20、4:3 画布，各档字体倍率，左下/左上位置下都不越出画布、文字互不重叠。
- 原有 5 个样式（classic、big_time、work_card、info_strip、minimal）的数值必须与代码默认值完全一致，保证历史成片效果不变。

## 7. 新增样式

1. 只换参数、配色、字段或标题：在样式目录新建 `<id>.json`，执行 `./gradlew testDebugUnitTest`（Windows 为 `.\gradlew.bat testDebugUnitTest`）。
2. 需要全新排版：继承 `ElementTemplatePainter` 实现版式，声明 `ownMetrics` / `ownColors` / 字段规则，在 `WatermarkLayouts.all` 中登记，并在本文档补充该版式的参数表，再编写 JSON。

## 8. 多语言 `i18n`

顶层 `label` / `title` / `fields[].label` 是简体中文基准文案；其他语言写在 `i18n.<语言>` 中，目前支持 `en`：

```json
"i18n": {
  "en": {
    "label": "Work Log",
    "title": "Work Log",
    "fields": { "time": "Time", "date": "Date", "location": "Location" }
  }
}
```

| 字段 | 规则 |
| --- | --- |
| `label` | 1~14 个字符，内置样式必填且英文名互不重复 |
| `title` | 1~24 个字符，缺省时若中文 `title` 与 `label` 相同则取英文 `label` |
| `fields` | 键为本样式已配置的字段 key，值 1~10 个字符；未翻译的默认标签（时间/日期/地点/打卡）自动换成该语言默认标签 |

应用语言为英文（或跟随的系统语言不是中文）时，样式面板与成片水印使用译文；星期、12 小时制、地点前缀与「位置暂不可用」由 `i18n/WatermarkTextCatalog.kt` 统一提供，不需要写在样式里。