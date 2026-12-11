package com.workstamp.camera.watermark

/**
 * 水印视觉样式与比例参数（规范见 docs/PRD.md 3.3）。
 * 所有尺寸均以画布短边 basis = min(canvasWidth, canvasHeight) 的比例表达，
 * 从而在任意分辨率、横竖屏与预览/成片之间保持完全一致的视觉比例。
 */
data class WatermarkStyle(
    val accentLineColor: Int = 0xFF403DF0.toInt(),
    val badgeBgColor: Int = 0xFF3D3BE7.toInt(),
    val badgeTextColor: Int = 0xFFFFFFFF.toInt(),
    val timeBgColor: Int = 0xFFFFFFFF.toInt(),
    val timeTextColor: Int = 0xFF111111.toInt(),
    val infoTextColor: Int = 0xFFFFFFFF.toInt(),
    val textShadowColor: Int = 0xB3000000.toInt(),

    // 边距与左侧竖线比例（相对画布短边）
    val horizontalMarginRatio: Float = 0.050f,
    val verticalMarginRatio: Float = 0.048f,
    val decorationLineWidthRatio: Float = 0.0068f,
    val decorationLineGapRatio: Float = 0.036f,

    // 第一行「打卡 + 时间」胶囊比例
    val capsuleCornerRadiusRatio: Float = 0.017f,
    val badgeTextSizeRatio: Float = 0.056f,
    val timeTextSizeRatio: Float = 0.060f,
    val badgeHorizontalPaddingRatio: Float = 0.026f,
    val timeHorizontalPaddingRatio: Float = 0.028f,
    val capsuleVerticalPaddingRatio: Float = 0.018f,

    // 第二行日期星期与第三行地点比例
    val infoTextSizeRatio: Float = 0.0385f,
    val rowGapAfterCapsuleRatio: Float = 0.026f,
    val rowGapBetweenInfoRatio: Float = 0.014f,
    val locationLineSpacingRatio: Float = 0.008f,

    // 地点文字最大宽度占画布宽度的首选上限（避免遮挡过多画面，同时保留换行空间）
    val preferredLocationWidthFraction: Float = 0.54f,
    val textShadowRadiusRatio: Float = 0.005f,
    val textShadowDyRatio: Float = 0.002f,
)
