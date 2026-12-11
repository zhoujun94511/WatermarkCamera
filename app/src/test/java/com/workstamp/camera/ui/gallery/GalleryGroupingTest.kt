package com.workstamp.camera.ui.gallery

import android.net.Uri
import com.workstamp.camera.model.PhotoInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

class GalleryGroupingTest {

    @Test
    fun groupPhotosByDate_sortsDescendingAndGroupsByCalendarDay() {
        val day1Morning = timestamp(2026, Calendar.DECEMBER, 9, 8, 20)
        val day1Afternoon = timestamp(2026, Calendar.DECEMBER, 9, 15, 30)
        val day2Morning = timestamp(2026, Calendar.DECEMBER, 10, 9, 0)

        val photos = listOf(
            PhotoInfo(id = 1L, uriString = "content://media/1", displayName = "a.jpg", dateTakenMs = day1Morning),
            PhotoInfo(id = 2L, uriString = "content://media/2", displayName = "b.jpg", dateTakenMs = day2Morning),
            PhotoInfo(id = 3L, uriString = "content://media/3", displayName = "c.jpg", dateTakenMs = day1Afternoon),
        )

        val grouped = GalleryViewModel.groupPhotosByDate(photos)
        // 应有 2 个日期分组头 + 3 张照片 = 5 项
        assertEquals(5, grouped.size)
        assertTrue(grouped[0] is GalleryItem.DateHeader)
        assertEquals("2026/12/10 星期四", (grouped[0] as GalleryItem.DateHeader).title)
        assertEquals(2L, (grouped[1] as GalleryItem.PhotoTile).photo.id)

        assertTrue(grouped[2] is GalleryItem.DateHeader)
        assertEquals("2026/12/09 星期三", (grouped[2] as GalleryItem.DateHeader).title)
        assertEquals(3L, (grouped[3] as GalleryItem.PhotoTile).photo.id)
        assertEquals(1L, (grouped[4] as GalleryItem.PhotoTile).photo.id)
    }

    @Test
    fun groupPhotosByDate_emptyReturnsEmpty() {
        assertTrue(GalleryViewModel.groupPhotosByDate(emptyList()).isEmpty())
    }

    private fun timestamp(year: Int, month: Int, day: Int, hour: Int, minute: Int): Long =
        Calendar.getInstance().apply {
            set(year, month, day, hour, minute, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
}
