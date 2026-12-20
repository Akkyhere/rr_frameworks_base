// SPDX-License-Identifier: Apache-2.0
package com.android.systemui.rr

import android.content.res.ColorStateList
import android.content.res.Resources
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import com.android.internal.R.id as FrameworkId
import com.android.internal.widget.MessagingTextMessage
import com.android.systemui.CoreStartable
import com.android.systemui.dagger.SysUISingleton
import com.android.systemui.dagger.qualifiers.Application
import com.android.systemui.res.R
import com.android.systemui.shared.settings.data.repository.SystemSettingsRepository
import java.util.WeakHashMap
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/** The RR picker writes opaque RGB. Zero means keep the original style, even for white. */
@SysUISingleton
class RrTextColors
@Inject
constructor(
    private val settings: SystemSettingsRepository,
    @Application private val scope: CoroutineScope,
) : CoreStartable {
    override fun start() {
        scope.launch {
            settings.intSetting("rr_qs_text_primary", 0).collect { qsPrimary = it }
        }
        scope.launch {
            settings.intSetting("rr_qs_text_secondary", 0).collect { qsSecondary = it }
        }
        scope.launch {
            combine(
                settings.intSetting("rr_notification_text_primary", 0),
                settings.intSetting("rr_notification_text_secondary", 0),
            ) { primary, secondary -> primary to secondary }.collect { (primary, secondary) ->
                if (primary == title && secondary == body) return@collect
                title = primary
                body = secondary
                roots.keys.toList().forEach { visit(it) }
            }
        }
    }

    companion object {
        private var qsPrimary by mutableIntStateOf(0)
        private var qsSecondary by mutableIntStateOf(0)

        // Read only from label composition. Leave disabled opacity and motion layers intact.
        fun qsLabel(stock: Color, secondary: Boolean = false): Color {
            val selected = if (secondary) qsSecondary else qsPrimary
            return if (selected == 0) stock else Color(selected).copy(alpha = stock.alpha)
        }

        private var title = 0
        private var body = 0
        private val roots = WeakHashMap<View, Boolean>()
        private class Saved(val original: ColorStateList, val applied: ColorStateList)
        private val colors = WeakHashMap<TextView, Saved>()

        @JvmStatic
        fun attach(root: View) {
            roots[root] = true
            refresh(root)
        }

        @JvmStatic
        fun detach(root: View) {
            roots.remove(root)
            restore(root)
        }

        @JvmStatic
        fun refresh(view: View) {
            if (title != 0 || body != 0) visit(view)
        }

        @JvmStatic
        fun restore(view: View) {
            if (colors.isNotEmpty()) visit(view, restoring = true)
        }

        private fun visit(view: View, restoring: Boolean = false) {
            if (view is ViewGroup) {
                for (i in 0 until view.childCount) visit(view.getChildAt(i), restoring)
                return
            }
            if (view !is TextView || view is Button || view is EditText) return
            val color = if (restoring) 0 else colorFor(view)
            val saved = colors[view]
            val current = view.textColors
            // RemoteViews can reapply a new palette to the same TextView. Never
            // restore a stale palette over a color supplied by a more recent bind.
            if (color == 0) {
                if (saved != null) {
                    colors.remove(view)
                    if (current === saved.applied) view.setTextColor(saved.original)
                }
                return
            }
            val original = if (saved != null && current === saved.applied) {
                if (current.defaultColor == color) return
                saved.original
            } else current
            val applied = ColorStateList.valueOf(color)
            colors[view] = Saved(original, applied)
            view.setTextColor(applied)
        }

        // Only known content fields. Leave inline replies, actions, icons and times alone.
        private fun colorFor(view: TextView): Int {
            if (view is MessagingTextMessage) return body
            return when (view.id) {
                FrameworkId.title, FrameworkId.text1, FrameworkId.alt_title,
                FrameworkId.app_name_text, FrameworkId.message_name,
                R.id.notification_title, R.id.conversation_notification_sender -> title
                FrameworkId.text, FrameworkId.text2, FrameworkId.big_text, FrameworkId.alt_subtext,
                FrameworkId.header_text, FrameworkId.header_text_secondary,
                FrameworkId.inbox_text0, FrameworkId.inbox_text1, FrameworkId.inbox_text2,
                FrameworkId.inbox_text3, FrameworkId.inbox_text4, FrameworkId.inbox_text5,
                FrameworkId.inbox_text6, FrameworkId.notification_material_reply_text_1,
                FrameworkId.notification_material_reply_text_2,
                FrameworkId.notification_material_reply_text_3, R.id.notification_text -> body
                else -> customColor(view)
            }
        }

        // Custom RemoteViews may use app IDs. Match only explicit label roles,
        // never infer a role from size, hierarchy position or the message itself.
        private fun customColor(view: TextView): Int {
            if (view.id == View.NO_ID || view.isClickable) return 0
            val name = try {
                view.resources.getResourceEntryName(view.id)
            } catch (_: Resources.NotFoundException) {
                return 0
            }
            return when (name) {
                "title", "notification_title", "sender", "sender_name", "message_title" -> title
                "text", "notification_text", "subtitle", "message", "message_text",
                "message_body", "body", "big_text" -> body
                else -> 0
            }
        }
    }
}
