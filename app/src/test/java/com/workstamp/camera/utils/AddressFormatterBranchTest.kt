package com.workstamp.camera.utils

import com.workstamp.camera.model.AddressResult
import org.junit.Assert.assertEquals
import org.junit.Test

/** 白盒链路 A 补充：地址格式化的城市归一、详情拼接与原始地址清洗分支。 */
class AddressFormatterBranchTest {

    private fun fmt(r: AddressResult) = AddressFormatter.formatForWatermark(r)
    private fun ok(
        province: String = "",
        city: String = "",
        district: String = "",
        street: String = "",
        number: String = "",
        township: String = "",
        poi: String = "",
        raw: String = "",
    ) = AddressResult(
        formattedAddress = raw,
        province = province,
        city = city,
        district = district,
        street = street,
        streetNumber = number,
        township = township,
        poiName = poi,
        success = true,
    )

    @Test
    fun failureResult_isUnavailableSentinel() {
        assertEquals(AddressFormatter.FALLBACK_UNAVAILABLE, fmt(AddressResult.failure("x")))
    }

    @Test
    fun placeholderCityNames_fallBackToProvince() {
        assertEquals("上海市 · 黄浦区", fmt(ok(province = "上海市", city = "市辖区", district = "黄浦区")))
        assertEquals("重庆市 · 城口县", fmt(ok(province = "重庆市", city = "县", district = "城口县")))
        assertEquals("湖北省 · 仙桃市", fmt(ok(province = "湖北省", city = "省直辖县级行政区划", district = "仙桃市")))
        assertEquals("海南省", fmt(ok(province = "海南省")))
    }

    @Test
    fun streetDetail_prefixesDistrictUnlessAlreadyIncluded() {
        assertEquals("深圳市 · 南山区科技路1号", fmt(ok(city = "深圳市", district = "南山区", street = "科技路", number = "1号")))
        assertEquals("深圳市 · 南山区大道", fmt(ok(city = "深圳市", district = "南山区", street = "南山区大道")))
        assertEquals("科技路", fmt(ok(street = "科技路")))
    }

    @Test
    fun townshipDetail_prefixesDistrictUnlessAlreadyIncluded() {
        assertEquals("杭州市 · 余杭区仓前街道", fmt(ok(city = "杭州市", district = "余杭区", township = "仓前街道")))
        assertEquals("杭州市 · 余杭区仓前", fmt(ok(city = "杭州市", district = "余杭区", township = "余杭区仓前")))
        assertEquals("仓前街道", fmt(ok(township = "仓前街道")))
    }

    @Test
    fun poiWinsOverStreet() {
        assertEquals("北京市 · 故宫", fmt(ok(city = "北京市", district = "东城区", street = "景山前街", poi = " 故宫 ")))
    }

    @Test
    fun rawAddressCleanup_removesCountryAndPostcode() {
        assertEquals("浙江省杭州市西湖区", fmt(ok(raw = "中国浙江省杭州市西湖区 邮政编码: 310000")))
        assertEquals("广州市天河区", fmt(ok(raw = "中国广州市天河区邮政编码310000")))
        assertEquals("只剩国家名时视为不可用", AddressFormatter.FALLBACK_UNAVAILABLE, fmt(ok(raw = "中国")))
        assertEquals(AddressFormatter.FALLBACK_UNAVAILABLE, fmt(ok()))
    }
}
