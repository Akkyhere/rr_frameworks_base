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

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.content.pm.SigningInfo
import android.os.Build
import android.util.Log
import com.android.systemui.dagger.SysUISingleton
import java.security.MessageDigest
import java.security.NoSuchAlgorithmException
import javax.inject.Inject

/** Validates callers of [MinModeProvider] by package allowlist and SHA-256 signing certificate. */
@SysUISingleton
class MinModeAccessChecker @Inject constructor(private val context: Context) {

    fun checkAccess(callingUid: Int, isWrite: Boolean) {
        if (!isWrite && allowDevSigned() && callingUid == 0) {
            Log.w(TAG, "Allowing read access to root caller on dev build")
            return
        }

        val pm = context.packageManager
        val packages = pm.getPackagesForUid(callingUid)
        if (packages.isNullOrEmpty()) {
            Log.w(TAG, "No packages found for caller UID: $callingUid; denying access")
            throw SecurityException("Access denied. No packages found for caller")
        }

        for (pkg in packages) {
            if (pkg == null) {
                Log.w(TAG, "Found null package name for UID $callingUid, skipping.")
                continue
            }
            if (!ALLOWED_PACKAGES.contains(pkg)) {
                Log.w(TAG, "Package $pkg is not allowed.")
                continue
            }

            val packageInfo =
                try {
                    pm.getPackageInfo(pkg, PackageManager.GET_SIGNING_CERTIFICATES)
                } catch (e: PackageManager.NameNotFoundException) {
                    Log.e(TAG, "Unable to find package info for '$pkg'.", e)
                    continue
                } catch (e: Exception) {
                    Log.e(TAG, "Unexpected error getting package info for '$pkg'.", e)
                    continue
                }

            val signingInfo = getSigningInfo(packageInfo)
            if (signingInfo == null) {
                Log.w(TAG, "SigningInfo is null for '$pkg'. Cannot verify signature.")
                continue
            }

            val signatures = signingInfo.signingCertificateHistory
            if (signatures.isNullOrEmpty()) {
                Log.w(TAG, "Unable to get signing certificate history for '$pkg'.")
                continue
            }

            for (signature in signatures) {
                val digest = signatureToSha256(signature) ?: continue
                if (
                    ALLOWED_SIGNATURES_PROD.contains(digest) ||
                        (allowDevSigned() && ALLOWED_SIGNATURES_DEV.contains(digest))
                ) {
                    return
                }
            }
        }

        throw SecurityException(
            "Access denied. No valid signature found for any of the packages for caller"
        )
    }

    private fun getSigningInfo(packageInfo: PackageInfo?): SigningInfo? = packageInfo?.signingInfo

    private fun allowDevSigned(): Boolean = Build.TYPE == "userdebug" || Build.TYPE == "eng"

    private fun signatureToSha256(signature: Signature): String? {
        val bytes = signature.toByteArray()
        return try {
            val digest = MessageDigest.getInstance("SHA-256").apply { update(bytes) }.digest()
            val hexChars = "0123456789abcdef"
            val result = StringBuilder(digest.size * 2)
            for (b in digest) {
                val v = b.toInt() and 0xff
                result.append(hexChars[v ushr 4])
                result.append(hexChars[v and 0x0f])
            }
            result.toString()
        } catch (e: NoSuchAlgorithmException) {
            Log.e(TAG, "Unable to get SHA-256 digest for signature.", e)
            null
        }
    }

    companion object {
        private const val TAG = "MinModeAccessChecker"

        private val ALLOWED_PACKAGES = setOf("com.google.android.apps.maps")

        private val ALLOWED_SIGNATURES_PROD =
            setOf(
                "f0fd6c5b410f25cb25c3b53346c8972fae30f8ee7411df910480ad6b2d60db83",
                "3d7a1223019aa39d9ea0e3436ab7c0896bfb4fb679f4de5fe7c23f326c8f994a",
            )

        private val ALLOWED_SIGNATURES_DEV =
            setOf(
                "1975b2f17177bc89a5dff31f9e64a6cae281a53dc1d1d59b1d147fe1c82afa00",
                "301aa3cb081134501c45f1422abc66c24224fd5ded5fdc8f17e697176fd866aa",
            )
    }
}
