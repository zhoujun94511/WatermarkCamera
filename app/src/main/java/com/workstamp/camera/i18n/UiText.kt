package com.workstamp.camera.i18n

import android.content.Context
import androidx.annotation.StringRes

/**
 * ViewModel 对外暴露的可本地化文案：只携带资源 id 与参数，由页面按当前语言解析，
 * 语言切换后页面重建即可显示新语言，ViewModel 中不出现任何硬编码文案。
 */
sealed interface UiText {
    data class Res(@StringRes val id: Int, val args: List<Any> = emptyList()) : UiText

    /** 仅用于已本地化或无需翻译的文本（如单测注入）。 */
    data class Raw(val text: String) : UiText

    fun resolve(context: Context): String = when (this) {
        is Res -> if (args.isEmpty()) context.getString(id) else context.getString(id, *args.toTypedArray())
        is Raw -> text
    }

    companion object {
        fun of(@StringRes id: Int, vararg args: Any): UiText = Res(id, args.toList())
    }
}
