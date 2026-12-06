/*
 * Copyright (C) 2025 The Android Open Source Project
 * Copyright (C) 2026 The Resurrected Remix Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.android.systemui.minmode

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.UriMatcher
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.IBinder
import android.os.RemoteException
import android.util.Log
import com.android.systemui.application.ContentProviderContextAvailableCallback
import com.android.systemui.application.ContentProviderContextInitializer
import com.android.systemui.res.R
import java.util.NoSuchElementException
import javax.inject.Inject

/**
 * ContentProvider implementing the MinMode IPC contract with authorized clients (e.g., Google Maps)
 * for querying/updating MinMode session state and linking a client death recipient binder.
 */
class MinModeProvider : ContentProvider(), ContentProviderContextInitializer {

    @Inject lateinit var accessChecker: MinModeAccessChecker
    @Inject lateinit var minModeStateDataSource: MinModeStateDataSource

    private var contextAvailableCallback: ContentProviderContextAvailableCallback? = null
    private var authority: String? = null
    private var uriMatcher: UriMatcher? = null

    @Volatile private var lastAccessCheck: AccessCacheKey? = null
    private var currentClientBinder: IBinder? = null

    private data class AccessCacheKey(val uid: Int, val isWrite: Boolean)

    private val deathRecipient =
        IBinder.DeathRecipient {
            Log.d(TAG, "Death recipient binderDied")
            synchronized(minModeStateDataSource) {
                Log.d(TAG, "Death recipient binderDied synchronized")
                if (minModeStateDataSource.minModeStateFlow.value.minModeOn) {
                    Log.d(TAG, "Death recipient binderDied -> resetting the minmode state")
                    minModeStateDataSource.minModeStateFlow.value = MinModeState()
                }
            }
        }

    override fun attachInfo(context: Context?, info: ProviderInfo?) {
        contextAvailableCallback?.onContextAvailable(checkNotNull(context))
        super.attachInfo(context, info)
    }

    override fun setContextAvailableCallback(callback: ContentProviderContextAvailableCallback) {
        contextAvailableCallback = callback
    }

    override fun onCreate(): Boolean {
        val providerAuthority =
            context?.getString(R.string.minmode_provider_authority) ?: return false
        initWithAuthority(providerAuthority)
        return true
    }

    private fun initWithAuthority(providerAuthority: String) {
        authority = providerAuthority
        val matcher = UriMatcher(UriMatcher.NO_MATCH)
        for (entry in MinModeEnum.entries) {
            matcher.addURI(providerAuthority, entry.path, entry.value)
        }
        uriMatcher = matcher
    }

    private fun checkAccess(isWrite: Boolean) {
        val key = AccessCacheKey(Binder.getCallingUid(), isWrite)
        if (lastAccessCheck == key) {
            return
        }
        accessChecker.checkAccess(key.uid, isWrite)
        lastAccessCheck = key
    }

    private fun getCurrentState(): MinModeState = minModeStateDataSource.minModeStateFlow.value

    private fun setCurrentState(state: MinModeState) {
        minModeStateDataSource.minModeStateFlow.value = state
    }

    private fun notifyChange(path: String) {
        val resolver = context?.contentResolver ?: return
        val uri = Uri.parse("content://$authority/$path")
        resolver.notifyChange(uri, null)
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor? {
        checkAccess(isWrite = false)
        val matched = MinModeEnum.fromInt(uriMatcher?.match(uri) ?: UriMatcher.NO_MATCH)
            ?: return null
        val path = matched.path
        val cursor = MatrixCursor(arrayOf(path))
        val value: Any =
            when (matched) {
                MinModeEnum.MINMODE_ON -> if (getCurrentState().minModeOn) 1 else 0
                MinModeEnum.MINMODE_ACTIVITY -> getCurrentState().minModeActivity
                MinModeEnum.MINMODE_PACKAGE -> getCurrentState().minModePackage
                MinModeEnum.MAIN_ACTIVITY -> getCurrentState().mainActivity
                MinModeEnum.MAIN_PACKAGE -> getCurrentState().mainPackage
                MinModeEnum.MINMODE_FORCE_EXIT -> if (getCurrentState().minModeForceExit) 1 else 0
                MinModeEnum.MINMODE_VERSION -> MINMODE_VERSION_NUMBER
            }
        cursor.addRow(arrayOf(value))
        return cursor
    }

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int {
        checkAccess(isWrite = true)
        val matched = MinModeEnum.fromInt(uriMatcher?.match(uri) ?: UriMatcher.NO_MATCH)
            ?: return 0
        if (values == null) {
            return 0
        }

        val path = matched.path
        val rawValue = values.get(path)
        var changed = false

        synchronized(minModeStateDataSource) {
            val current = getCurrentState()
            when (matched) {
                MinModeEnum.MINMODE_ON -> {
                    val intVal = rawValue as? Int ?: return 0
                    val currentInt = if (current.minModeOn) 1 else 0
                    if (currentInt != intVal) {
                        setCurrentState(
                            current.copy(minModeOn = intVal != 0, minModeForceExit = false)
                        )
                        changed = true
                    }
                }
                MinModeEnum.MINMODE_ACTIVITY -> {
                    val strVal = rawValue as? String ?: return 0
                    if (current.minModeActivity != strVal) {
                        setCurrentState(current.copy(minModeActivity = strVal))
                        changed = true
                    }
                }
                MinModeEnum.MINMODE_PACKAGE -> {
                    val strVal = rawValue as? String ?: return 0
                    if (current.minModePackage != strVal) {
                        setCurrentState(current.copy(minModePackage = strVal))
                        changed = true
                    }
                }
                MinModeEnum.MAIN_ACTIVITY -> {
                    val strVal = rawValue as? String ?: return 0
                    if (current.mainActivity != strVal) {
                        setCurrentState(current.copy(mainActivity = strVal))
                        changed = true
                    }
                }
                MinModeEnum.MAIN_PACKAGE -> {
                    val strVal = rawValue as? String ?: return 0
                    if (current.mainPackage != strVal) {
                        setCurrentState(current.copy(mainPackage = strVal))
                        changed = true
                    }
                }
                MinModeEnum.MINMODE_FORCE_EXIT -> {
                    val intVal = rawValue as? Int ?: return 0
                    val currentInt = if (current.minModeForceExit) 1 else 0
                    if (currentInt != intVal) {
                        val nextState =
                            if (intVal != 0) {
                                MinModeState(minModeForceExit = true)
                            } else {
                                current.copy(minModeForceExit = false)
                            }
                        setCurrentState(nextState)
                        changed = true
                    }
                }
                MinModeEnum.MINMODE_VERSION -> return 0
            }
        }

        if (changed) {
            notifyChange(path)
            return 1
        }
        return 0
    }

    override fun getType(uri: Uri): String? {
        checkAccess(isWrite = false)
        val matched = MinModeEnum.fromInt(uriMatcher?.match(uri) ?: UriMatcher.NO_MATCH)
        return matched?.let { "vnd.android.cursor.item/${it.path}" }
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? {
        checkAccess(isWrite = true)
        throw UnsupportedOperationException("Not implemented")
    }

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int {
        checkAccess(isWrite = true)
        throw UnsupportedOperationException("Not implemented")
    }

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        checkAccess(isWrite = true)
        if (method != METHOD_SET_BINDER) {
            Log.e(TAG, "Unsupported method: $method")
            return Bundle().apply { putBoolean(KEY_MINMODE_RESPONSE, false) }
        }

        val binder = extras?.getBinder(KEY_MINMODE_BINDER)
        if (binder == null) {
            Log.e(TAG, "setBinder: Client binder not provided.")
            return Bundle().apply { putBoolean(KEY_MINMODE_RESPONSE, false) }
        }

        synchronized(this) {
            if (currentClientBinder != binder) {
                currentClientBinder?.let { previous ->
                    try {
                        previous.unlinkToDeath(deathRecipient, 0)
                    } catch (_: NoSuchElementException) {
                        // Previous binder already unlinked or dead.
                    }
                }
                try {
                    binder.linkToDeath(deathRecipient, 0)
                    currentClientBinder = binder
                    Log.d(TAG, "Linked death recipient for new client")
                } catch (e: RemoteException) {
                    Log.e(TAG, "Failed to link to death (process might be already dead)", e)
                } catch (e: Exception) {
                    Log.e(TAG, "Unexpected error linking to death", e)
                }
            }
        }

        return Bundle().apply { putBoolean(KEY_MINMODE_RESPONSE, true) }
    }

    companion object {
        private const val TAG = "MinModeProvider"
        private const val MINMODE_VERSION_NUMBER = 2
        private const val METHOD_SET_BINDER = "setBinder"
        private const val KEY_MINMODE_BINDER = "minmode_binder"
        private const val KEY_MINMODE_RESPONSE = "minmode_response"
    }
}
