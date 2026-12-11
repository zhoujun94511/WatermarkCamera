package com.workstamp.camera.model

/**
 * 明确标注经纬度所属坐标系，禁止混用或重复转换。
 */
enum class CoordinateSystem {
    /** GPS 原始标准坐标（Android LocationManager / EXIF GPS 标准） */
    WGS_84,
    /** 国测局火星坐标（高德/腾讯等国内地图常用） */
    GCJ_02,
    /** 百度坐标 */
    BD_09,
}
