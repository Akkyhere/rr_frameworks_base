/*
 * Copyright (C) 2026 The Android Open Source Project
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

package com.android.systemui.haptics.msdl.qs

import android.platform.test.annotations.DisableFlags
import android.testing.TestableLooper.RunWithLooper
import android.view.ViewGroup
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SmallTest
import com.android.systemui.Flags
import com.android.systemui.SysuiTestCase
import com.android.systemui.animation.DialogTransitionAnimator
import com.android.systemui.animation.Expandable
import com.android.systemui.animation.TransitionSource
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

@SmallTest
@RunWith(AndroidJUnit4::class)
@RunWithLooper
class StateAwareExpandableTest : SysuiTestCase() {

    @Test
    @DisableFlags(Flags.FLAG_ANIMATION_LIBRARY_DYNAMIC_TARGET_RESOLUTION)
    fun withStateAwareness_tracksSourcesAddedAfterWrapping() {
        var drawingStarts = 0
        var drawingEnds = 0
        val expandable = Expandable()
        val stateAwareExpandable =
            expandable.withStateAwareness(
                onDialogDrawingStart = { drawingStarts++ },
                onDialogDrawingEnd = { drawingEnds++ },
                onActivityLaunchTransitionStart = {},
                onActivityLaunchTransitionEnd = {},
            )
        val source = mock<TransitionSource>()
        val dialogController = mock<DialogTransitionAnimator.Controller>()
        val viewGroup = mock<ViewGroup>()
        whenever(source.dialogTransitionController(anyOrNull())).thenReturn(dialogController)

        assertThat(stateAwareExpandable.transitionSources).isEmpty()
        expandable.addSource(source)
        assertThat(stateAwareExpandable.transitionSources).hasSize(1)

        val wrappedController = stateAwareExpandable.dialogTransitionController()
        assertThat(wrappedController).isNotNull()
        wrappedController?.startDrawingInOverlayOf(viewGroup)
        wrappedController?.stopDrawingInOverlay()

        assertThat(drawingStarts).isEqualTo(1)
        assertThat(drawingEnds).isEqualTo(1)
        verify(dialogController).startDrawingInOverlayOf(viewGroup)
        verify(dialogController).stopDrawingInOverlay()

        expandable.removeSource(source)
        assertThat(stateAwareExpandable.transitionSources).isEmpty()
    }
}
