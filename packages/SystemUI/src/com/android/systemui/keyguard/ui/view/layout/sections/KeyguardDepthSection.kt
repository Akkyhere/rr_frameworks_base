/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.keyguard.ui.view.layout.sections

import android.app.WallpaperManager
import android.content.Context
import android.database.ContentObserver
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.UserHandle
import android.provider.Settings
import android.view.View
import android.view.ViewGroup
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.constraintlayout.widget.ConstraintSet
import com.android.internal.util.rr.DepthWallpaper
import com.android.systemui.keyguard.domain.interactor.KeyguardInteractor
import com.android.systemui.keyguard.shared.model.KeyguardSection
import com.android.systemui.plugins.statusbar.StatusBarStateController
import com.android.systemui.res.R
import com.android.systemui.rr.depth.DepthStore
import com.android.systemui.statusbar.StatusBarState
import java.util.concurrent.Executors
import javax.inject.Inject

class KeyguardDepthSection
@Inject
constructor(
    private val context: Context,
    private val keyguardInteractor: KeyguardInteractor,
    private val statusBarStateController: StatusBarStateController,
) : KeyguardSection() {
    private val handler = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()
    private var view: SubjectView? = null
    private var observing = false
    private var generation = 0
    private val stateListener =
        object : StatusBarStateController.StateListener {
            override fun onStateChanged(newState: Int) {
                view?.refreshVisibility()
            }

            override fun onDozingChanged(isDozing: Boolean) {
                view?.refreshVisibility()
            }
        }
    private val observer =
        object : ContentObserver(handler) {
            override fun onChange(selfChange: Boolean, uri: Uri?) {
                val recut = uri != null && DepthWallpaper.RECUT == uri.lastPathSegment
                onSetting(recut)
            }
        }
    private val wallpaperListener =
        WallpaperManager.OnColorsChangedListener { _, _ -> onSetting(true) }

    override fun addViews(constraintLayout: ConstraintLayout) {
        if (!observing) {
            val cr = context.contentResolver
            cr.registerContentObserver(
                Settings.System.getUriFor(DepthWallpaper.KEY),
                false,
                observer,
                UserHandle.USER_ALL,
            )
            cr.registerContentObserver(
                Settings.System.getUriFor(DepthWallpaper.RECUT),
                false,
                observer,
                UserHandle.USER_ALL,
            )
            WallpaperManager.getInstance(context)
                .addOnColorsChangedListener(wallpaperListener, handler, UserHandle.USER_CURRENT)
            statusBarStateController.addCallback(stateListener)
            observing = true
        }
        constraintLayout.findViewById<View?>(R.id.rr_depth_subject)?.let {
            (it.parent as? ViewGroup)?.removeView(it)
        }
        val v = SubjectView(context)
        v.id = R.id.rr_depth_subject
        v.elevation = 2f
        v.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        constraintLayout.addView(
            v,
            ConstraintLayout.LayoutParams(
                ConstraintLayout.LayoutParams.MATCH_PARENT,
                ConstraintLayout.LayoutParams.MATCH_PARENT,
            ),
        )
        view = v
        onSetting(false)
    }

    override fun bindData(constraintLayout: ConstraintLayout) {
        view?.refreshVisibility()
    }

    override fun applyConstraints(constraintSet: ConstraintSet) {
        constraintSet.apply {
            connect(R.id.rr_depth_subject, ConstraintSet.START, ConstraintSet.PARENT_ID, ConstraintSet.START)
            connect(R.id.rr_depth_subject, ConstraintSet.END, ConstraintSet.PARENT_ID, ConstraintSet.END)
            connect(R.id.rr_depth_subject, ConstraintSet.TOP, ConstraintSet.PARENT_ID, ConstraintSet.TOP)
            connect(R.id.rr_depth_subject, ConstraintSet.BOTTOM, ConstraintSet.PARENT_ID, ConstraintSet.BOTTOM)
            constrainWidth(R.id.rr_depth_subject, ConstraintSet.MATCH_CONSTRAINT)
            constrainHeight(R.id.rr_depth_subject, ConstraintSet.MATCH_CONSTRAINT)
            setElevation(R.id.rr_depth_subject, 2f)
        }
    }

    override fun removeViews(constraintLayout: ConstraintLayout) {
        view?.let { (it.parent as? ViewGroup)?.removeView(it) }
        view = null
    }

    private fun onSetting(force: Boolean) {
        val v = view ?: return
        if (!DepthWallpaper.enabled(context)) {
            v.store = null
            v.refreshVisibility()
            return
        }
        val gen = ++generation
        io.execute {
            val loaded =
                if (force) DepthStore.cutAndSave(context)
                else DepthStore.load(context) ?: DepthStore.cutAndSave(context)
            handler.post {
                if (gen != generation) return@post
                v.store = loaded
                v.refreshVisibility()
            }
        }
    }

    private inner class SubjectView(context: Context) : View(context) {
        var store: DepthStore? = null
            set(value) {
                field = value
                invalidate()
            }

        private val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
        private val dest = RectF()

        fun refreshVisibility() {
            val on =
                DepthWallpaper.enabled(context) &&
                    store?.bitmap != null &&
                    !statusBarStateController.isDozing &&
                    statusBarStateController.state == StatusBarState.KEYGUARD &&
                    !keyguardInteractor.primaryBouncerShowing.value
            visibility = if (on) VISIBLE else INVISIBLE
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            val s = store ?: return
            val b = s.bitmap ?: return
            if (b.isRecycled) return
            val vw = width.toFloat()
            val vh = height.toFloat()
            dest.set(s.x * vw, s.y * vh, (s.x + s.w) * vw, (s.y + s.h) * vh)
            canvas.drawBitmap(b, null, dest, paint)
        }
    }
}
