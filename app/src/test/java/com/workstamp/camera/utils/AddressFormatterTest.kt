package com.workstamp.camera.utils

import com.workstamp.camera.model.AddressResult
import com.workstamp.camera.model.AddressSource
import org.junit.Assert.assertEquals
import org.junit.Test

class AddressFormatterTest {

    @Test
    fun formatForWatermark_prefersCityAndPoi() {
        val result = AddressResult(
            province = "示例省",
            city = "示例市",
            district = "示例区",
            street = "示例路",
            poiName = "示例小区",
            success = true,
            source = AddressSource.BAIDU,
        )
        assertEquals("示例市 · 示例小区", AddressFormatter.formatForWatermark(result))
    }

    @Test
    fun formatForWatermark_normalizesMunicipalityCity() {
        val result = AddressResult(
            province = "北京市",
            city = "市辖区",
            district = "东城区",
            success = true,
            source = AddressSource.OFFLINE_CITY_GEO,
        )
        assertEquals("北京市 · 东城区", AddressFormatter.formatForWatermark(result))
    }

    @Test
    fun formatForWatermark_failedResultReturnsFallback() {
        val result = AddressResult.failure("网络不可用")
        assertEquals("位置暂不可用", AddressFormatter.formatForWatermark(result))
    }
}
