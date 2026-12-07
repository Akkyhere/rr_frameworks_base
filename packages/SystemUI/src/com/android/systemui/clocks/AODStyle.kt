/*
 * Copyright (C) 2023-2024 the risingOS Android Project
 * Copyright (C) 2024-2026 Lunaris AOSP 
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.android.systemui.clocks

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.drawable.Drawable
import android.os.Handler
import android.util.AttributeSet
import android.view.View
import android.widget.ImageView
import android.widget.RelativeLayout
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.android.settingslib.drawable.CircleFramedDrawable
import com.android.systemui.Dependency
import com.android.systemui.lifecycle.repeatWhenAttached
import com.android.systemui.plugins.statusbar.StatusBarStateController
import com.android.systemui.res.R
import com.android.systemui.tuner.TunerService
import kotlinx.coroutines.flow.Flow

class AODStyle @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : RelativeLayout(context, attrs), TunerService.Tunable {

    private val tunerService: TunerService = Dependency.get(TunerService::class.java)
    private val statusBarStateController: StatusBarStateController =
        Dependency.get(StatusBarStateController::class.java)
    private val bgHandler = Handler(Dependency.get(Dependency.BG_LOOPER))
    private val random = java.util.Random()

    private var aodImageView: ImageView? = null
    private var imagePath: String? = null
    private var currImagePath: String? = null
    private var loadingPath: String? = null
    private var aodImageEnabled = false
    private var imageLoaded = false
    private var customClockEnabled = false
    private var isDozing = false

    private var currentShiftX = 0
    private var currentShiftY = 0

    private val statusBarStateListener = object : StatusBarStateController.StateListener {
        override fun onStateChanged(newState: Int) {}

        override fun onDozingChanged(dozing: Boolean) {
            if (isDozing == dozing) return
            isDozing = dozing
            updateAodImageView()
            if (!isDozing) stopBurnInProtection()
        }
    }

    init {
        tunerService.addTunable(
            this,
            ClockStyle.CLOCK_STYLE_KEY,
            CUSTOM_AOD_IMAGE_URI_KEY,
            CUSTOM_AOD_IMAGE_ENABLED_KEY,
        )
        statusBarStateController.addCallback(statusBarStateListener)
        statusBarStateListener.onDozingChanged(statusBarStateController.isDozing)
    }

    override fun onFinishInflate() {
        super.onFinishInflate()
        aodImageView = findViewById(R.id.custom_aod_image_view)
        loadAodImage()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        statusBarStateController.removeCallback(statusBarStateListener)
        tunerService.removeTunable(this)
        aodImageView?.apply {
            animate().cancel()
            setImageDrawable(null)
        }
    }

    override fun onTuningChanged(key: String?, newValue: String?) {
        when (key) {
            ClockStyle.CLOCK_STYLE_KEY -> {
                val clockStyle = TunerService.parseInteger(newValue, 0)
                customClockEnabled = clockStyle != 0
            }
            CUSTOM_AOD_IMAGE_URI_KEY -> {
                imagePath = newValue
                val path = imagePath
                if (!path.isNullOrEmpty() && path != currImagePath) {
                    currImagePath = path
                    imageLoaded = false
                    loadAodImage()
                }
            }
            CUSTOM_AOD_IMAGE_ENABLED_KEY -> {
                aodImageEnabled = TunerService.parseIntegerSwitch(newValue, false)
                        && customClockEnabled
                loadAodImage()
            }
        }
    }

    fun followDozeTimeTick(tick: Flow<Long>) {
        repeatWhenAttached {
            repeatOnLifecycle(Lifecycle.State.CREATED) {
                tick.collect { shiftForBurnIn() }
            }
        }
    }

    private fun shiftForBurnIn() {
        val imageView = aodImageView ?: return
        if (!isDozing || imageView.visibility != View.VISIBLE) return
        currentShiftX = random.nextInt(BURN_IN_PROTECTION_MAX_SHIFT * 2) - BURN_IN_PROTECTION_MAX_SHIFT
        currentShiftY = random.nextInt(BURN_IN_PROTECTION_MAX_SHIFT * 2) - BURN_IN_PROTECTION_MAX_SHIFT
        imageView.translationX = currentShiftX.toFloat()
        imageView.translationY = currentShiftY.toFloat()
    }

    private fun stopBurnInProtection() {
        aodImageView?.apply {
            translationX = 0f
            translationY = 0f
        }
    }

    private fun updateAodImageView() {
        val imageView = aodImageView
        if (imageView == null || !aodImageEnabled) {
            imageView?.visibility = View.GONE
            return
        }
        loadAodImage()
        if (isDozing) {
            imageView.visibility = View.VISIBLE
            imageView.scaleX = 0f
            imageView.scaleY = 0f
            imageView.animate()
                .scaleX(1f)
                .scaleY(1f)
                .setDuration(500)
                .start()
        } else {
            imageView.animate()
                .scaleX(0f)
                .scaleY(0f)
                .setDuration(250)
                .withEndAction {
                    imageView.visibility = View.GONE
                    stopBurnInProtection()
                }
                .start()
        }
    }

    private fun loadAodImage() {
        val imageView = aodImageView ?: return
        val path = currImagePath
        if (path.isNullOrEmpty() || imageLoaded || !aodImageEnabled || path == loadingPath) return

        loadingPath = path
        val targetSize = context.resources.getDimension(R.dimen.custom_aod_image_size).toInt()
        bgHandler.post {
            val image = decodeAodImage(path, targetSize)
            post {
                if (loadingPath == path) loadingPath = null
                when {
                    path != currImagePath -> {}
                    image != null -> {
                        imageView.setImageDrawable(image)
                        imageLoaded = true
                    }
                    else -> {
                        imageLoaded = false
                        imageView.visibility = View.GONE
                    }
                }
            }
        }
    }

    private fun decodeAodImage(path: String, targetSize: Int): Drawable? {
        var bitmap: Bitmap? = null
        var scaledBitmap: Bitmap? = null
        try {
            val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(path, options)
            var sample = 1
            while (options.outWidth / (sample * 2) >= targetSize &&
                    options.outHeight / (sample * 2) >= targetSize) {
                sample *= 2
            }
            options.inJustDecodeBounds = false
            options.inSampleSize = sample
            bitmap = BitmapFactory.decodeFile(path, options) ?: return null
            scaledBitmap = Bitmap.createScaledBitmap(bitmap, targetSize, targetSize, true)
            return CircleFramedDrawable(scaledBitmap, targetSize)
        } catch (e: Exception) {
            return null
        } finally {
            if (scaledBitmap !== bitmap) scaledBitmap?.recycle()
            bitmap?.recycle()
        }
    }

    companion object {
        private const val CUSTOM_AOD_IMAGE_URI_KEY = "system:custom_aod_image_uri"
        private const val CUSTOM_AOD_IMAGE_ENABLED_KEY = "system:custom_aod_image_enabled"

        private const val BURN_IN_PROTECTION_MAX_SHIFT = 4
    }
}
