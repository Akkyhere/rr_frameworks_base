/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.rr.wallpaper

import android.app.WallpaperManager
import android.app.WallpaperManager.FLAG_LOCK
import android.app.WallpaperManager.FLAG_SYSTEM
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Resources
import android.database.ContentObserver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.os.Handler
import android.os.UserHandle
import android.provider.Settings
import android.util.Log
import com.android.systemui.CoreStartable
import com.android.systemui.dagger.SysUISingleton
import com.android.systemui.dagger.qualifiers.Background
import com.android.systemui.rr.depth.DepthRetint
import com.android.systemui.rr.depth.LockWallpaper
import com.android.systemui.settings.UserTracker
import java.util.concurrent.Executor
import javax.inject.Inject
import org.json.JSONException
import org.json.JSONObject

@SysUISingleton
class AccentWallpaperController
@Inject
constructor(
    private val context: Context,
    @Background private val bgHandler: Handler,
    private val userTracker: UserTracker,
) : CoreStartable {

    private val wallpapers: WallpaperManager? =
        context.getSystemService(WallpaperManager::class.java)
    private val update = Runnable { update() }

    override fun start() {
        val wallpapers = wallpapers ?: return
        if (!wallpapers.isWallpaperSupported) return
        val observer = object : ContentObserver(bgHandler) {
            override fun onChange(selfChange: Boolean) = schedule(SETTLE_MILLIS)
        }
        listOf(
            Settings.Secure.getUriFor(KEY),
            Settings.Secure.getUriFor(Settings.Secure.THEME_CUSTOMIZATION_OVERLAY_PACKAGES),
            Settings.System.getUriFor(KEY_RR_WALLPAPER_ID),
        ).forEach {
            context.contentResolver.registerContentObserver(it, false, observer, UserHandle.USER_ALL)
        }
        userTracker.addCallback(
            object : UserTracker.Callback {
                override fun onUserChanged(newUser: Int, userContext: Context) =
                    schedule(SETTLE_MILLIS)
            },
            Executor { bgHandler.post(it) },
        )
        wallpapers.addOnColorsChangedListener(
            WallpaperManager.OnColorsChangedListener { _, _ -> schedule(SETTLE_MILLIS) },
            bgHandler,
            UserHandle.USER_ALL,
        )
        schedule(START_MILLIS)
    }

    private fun schedule(delay: Long) {
        bgHandler.removeCallbacks(update)
        bgHandler.postDelayed(update, delay)
    }

    private fun update() {
        try {
            sync(userTracker.userId)
        } catch (e: Exception) {
            Log.w(TAG, "Wallpaper not recolored", e)
        } catch (e: OutOfMemoryError) {
            Log.w(TAG, "Wallpaper not recolored", e)
        }
    }

    private fun sync(user: Int) {
        val wallpapers = wallpapers ?: return
        if (!wallpapers.isSetWallpaperAllowed) return
        if (wallpapers.getWallpaperInfo(FLAG_SYSTEM, user) != null) return
        val resolver = context.contentResolver
        val id = wallpapers.getWallpaperIdForUser(FLAG_SYSTEM, user)
        val state = Settings.Secure.getStringForUser(resolver, KEY_STATE, user)
            ?.split('|')
            ?.takeIf { it.size == 3 && it[1] == id.toString() }
        val source = state?.get(0) ?: pack(user, id)
            ?: if (isDefault(wallpapers, user)) DEFAULT else return
        val target = if (Settings.Secure.getIntForUser(resolver, KEY, 0, user) == 1) {
            seed(Settings.Secure.getStringForUser(resolver,
                Settings.Secure.THEME_CUSTOMIZATION_OVERLAY_PACKAGES, user)) ?: return
        } else {
            null
        }
        if (target == state?.get(2)) return
        val which = if (wallpapers.getWallpaperIdForUser(FLAG_LOCK, user) < 0) {
            FLAG_SYSTEM or FLAG_LOCK
        } else {
            FLAG_SYSTEM
        }
        // The depth subject is keyed to the lock wallpaper id, which this change replaces.
        val lockId = if ((which and FLAG_LOCK) != 0) LockWallpaper.id(context, user) else -1
        if (target == null && source == DEFAULT) {
            wallpapers.clearWallpaper(which, user)
            Settings.Secure.putStringForUser(resolver, KEY_STATE, null, user)
            Log.i(TAG, "$source restored")
            if (lockId >= 0) {
                DepthRetint.onRecolored(context, user, lockId, LockWallpaper.id(context, user))
            }
            return
        }
        val art = decode(source) ?: return
        if (target != null && !AccentRecolor.recolor(art, Color.parseColor("#$target"))) {
            art.recycle()
            return
        }
        val set = wallpapers.setBitmap(art, null, true, which, user)
        art.recycle()
        Settings.Secure.putStringForUser(resolver, KEY_STATE,
            target?.let { "$source|$set|$it" }, user)
        if (source != DEFAULT) {
            Settings.System.putIntForUser(resolver, KEY_RR_WALLPAPER_ID, set, user)
        }
        Log.i(TAG, "$source ${target ?: "restored"}")
        if (lockId >= 0) DepthRetint.onRecolored(context, user, lockId, set)
    }

    private fun pack(user: Int, id: Int): String? {
        val resolver = context.contentResolver
        if (Settings.System.getIntForUser(resolver, KEY_RR_WALLPAPER_ID, -1, user) != id) {
            return null
        }
        val name = Settings.System.getStringForUser(resolver, KEY_RR_WALLPAPER, user)
            ?: return null
        val res = packResources() ?: return null
        val list = res.getIdentifier(ARRAY, "array", PACK)
        return name.takeIf { list != 0 && it in res.getStringArray(list) }
    }

    private fun packResources(): Resources? =
        try {
            context.packageManager.getResourcesForApplication(PACK)
        } catch (e: PackageManager.NameNotFoundException) {
            null
        }

    private fun isDefault(wallpapers: WallpaperManager, user: Int): Boolean {
        val file = wallpapers.getWallpaperFile(FLAG_SYSTEM, user) ?: return true
        file.close()
        return false
    }

    private fun decode(source: String): Bitmap? {
        val options = BitmapFactory.Options().apply {
            inMutable = true
            inScaled = false
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        if (source == DEFAULT) {
            return WallpaperManager.openRawDefaultWallpaper(context, FLAG_SYSTEM)?.use {
                BitmapFactory.decodeStream(it, null, options)
            }
        }
        val res = packResources() ?: return null
        val id = res.getIdentifier(source, "drawable", PACK)
        return if (id == 0) null else BitmapFactory.decodeResource(res, id, options)
    }

    private fun seed(json: String?): String? {
        if (json == null) return null
        return try {
            val settings = JSONObject(json)
            val palette = settings.optString(PALETTE).removePrefix("#")
            if (settings.optString(SOURCE) != PRESET || palette.isEmpty()) {
                null
            } else {
                "%06X".format(Color.parseColor("#$palette") and 0xFFFFFF)
            }
        } catch (e: JSONException) {
            null
        } catch (e: IllegalArgumentException) {
            null
        }
    }

    companion object {
        private const val TAG = "AccentWallpaper"
        const val KEY = "rr_wallpaper_accent"
        private const val KEY_STATE = "rr_wallpaper_accent_state"
        private const val KEY_RR_WALLPAPER = "rr_wallpaper"
        private const val KEY_RR_WALLPAPER_ID = "rr_wallpaper_id"
        private const val PACK = "com.rr.wallpapers"
        private const val ARRAY = "accent_wallpapers"
        private const val DEFAULT = "default"
        private const val SOURCE = "android.theme.customization.color_source"
        private const val PALETTE = "android.theme.customization.system_palette"
        private const val PRESET = "preset"
        private const val SETTLE_MILLIS = 400L
        private const val START_MILLIS = 15_000L
    }
}
