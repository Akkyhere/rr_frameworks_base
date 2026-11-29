/*
 * Copyright (C) 2024 The Android Open Source Project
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

package com.android.systemui.qs.panels.ui.compose

import androidx.compose.foundation.layout.Arrangement.spacedBy
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.requiredHeight
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.integerResource
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.android.compose.animation.scene.ContentScope
import com.android.compose.modifiers.padding
import com.android.compose.modifiers.thenIf
import com.android.systemui.common.ui.compose.PagerDots
import com.android.systemui.compose.modifiers.sysuiResTag
import com.android.systemui.development.ui.compose.BuildNumber
import com.android.systemui.development.ui.viewmodel.BuildNumberViewModel
import com.android.systemui.lifecycle.rememberViewModel
import com.android.systemui.qs.panels.dagger.PaginatedBaseLayoutType
import com.android.systemui.qs.panels.shared.model.LocalQsTweaks
import com.android.systemui.qs.panels.shared.model.TilePlacement
import com.android.systemui.qs.panels.ui.compose.Dimensions.FooterHeight
import com.android.systemui.qs.panels.ui.compose.Dimensions.InterPageSpacing
import com.android.systemui.qs.panels.ui.compose.motion.LocalQsMotion
import com.android.systemui.qs.panels.ui.compose.motion.LocalQsMotionPage
import com.android.systemui.qs.panels.ui.compose.motion.qsMotionPage
import com.android.systemui.rr.qsmotion.QsMotionPages
import com.android.systemui.qs.panels.ui.compose.toolbar.EditModeButton
import com.android.systemui.qs.panels.ui.viewmodel.PaginatedGridViewModel
import com.android.systemui.qs.panels.ui.viewmodel.TileViewModel
import com.android.systemui.qs.panels.ui.viewmodel.toolbar.EditModeButtonViewModel
import com.android.systemui.qs.pipeline.shared.TileSpec
import com.android.systemui.res.R
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive

class PaginatedGridLayout
@Inject
constructor(
    private val viewModelFactory: PaginatedGridViewModel.Factory,
    @PaginatedBaseLayoutType private val delegateGridLayout: PaginatableGridLayout,
) : GridLayout by delegateGridLayout {
    @Composable
    override fun ContentScope.TileGrid(
        tiles: List<TileViewModel>,
        modifier: Modifier,
        listening: () -> Boolean,
        enableRevealEffect: Boolean,
    ) {
        val viewModel =
            rememberViewModel(traceName = "PaginatedGridLayout-TileGrid") {
                viewModelFactory.create()
            }
        val delegateGridViewModel =
            rememberViewModel(traceName = "PaginatedGridLayout-TileGrid") {
                delegateGridLayout.viewModelFactory.create()
            }

        val tweaks = LocalQsTweaks.current
        val rows =
            if (tweaks.scroll) {
                ONE_PAGE_ROWS
            } else {
                tweaks.rowsPerPage
                    ?: integerResource(R.integer.quick_settings_paginated_grid_num_rows)
            }
        val pages =
            remember(tiles, rows, *delegateGridViewModel.pageKeys) {
                delegateGridViewModel.splitIntoPages(tiles, rows)
            }

        val pagerState = rememberPagerState(0) { pages.size }

        LaunchedEffect(listening, pagerState) {
            snapshotFlow { listening() }
                .collect {
                    // Whenever we go from not listening to listening, we should be in the first
                    // page. If we did this when going from listening to not listening, opening
                    // edit mode in second page will cause it to go to first page during the
                    // transition.
                    if (listening()) {
                        pagerState.scrollToPage(0)
                    }
                }
        }

        val preview = LocalQsPreviewTiles.current
        if (preview == null) {
            // Used to track if this is currently in the first page or not, for animations
            LaunchedEffect(key1 = pagerState) {
                snapshotFlow { pagerState.currentPage == 0 }.collect { viewModel.inFirstPage = it }
            }
        }

        val selected = preview?.selected
        val reveal = preview?.reveal
        val dragging = preview?.dragging != null
        LaunchedEffect(selected, reveal, pages, dragging) {
            if (dragging) return@LaunchedEffect
            val spec = reveal ?: selected
            val page = pages.indexOfFirst { page -> page.any { it.spec == spec } }
            if (page >= 0) {
                pagerState.animateScrollToPage(page)
                if (reveal != null) preview?.reveal = null
            }
        }
        // A tile held at an edge of the pager asks for the page beside it.
        LaunchedEffect(preview, pagerState) {
            val flips = preview?.flips ?: return@LaunchedEffect
            for (direction in flips) {
                val target =
                    (pagerState.currentPage + direction).coerceIn(0, pagerState.pageCount - 1)
                if (target != pagerState.currentPage) {
                    try {
                        pagerState.animateScrollToPage(target)
                    } catch (e: CancellationException) {
                        ensureActive()
                    }
                }
            }
        }
        val free = delegateGridViewModel.freePlacement
        val grid =
            if (preview != null || free) {
                remember(tiles, rows, *delegateGridViewModel.pageKeys) {
                    delegateGridViewModel.placeTiles(tiles, rows)
                }
            } else {
                null
            }
        val places = grid.takeIf { free }
        if (preview != null) {
            SideEffect { preview.places = grid.orEmpty() }
            DisposableEffect(preview, pagerState) {
                preview.canFlip = { (pagerState.currentPage + it) in 0 until pagerState.pageCount }
                onDispose { preview.canFlip = { true } }
            }
        }

        val motion = LocalQsMotion.current.takeIf { preview == null }
        if (motion != null) {
            DisposableEffect(motion, pagerState) {
                motion.pagePosition = {
                    pagerState.currentPage + pagerState.currentPageOffsetFraction
                }
                onDispose { motion.pagePosition = null }
            }
        }
        val motionSpacing = with(LocalDensity.current) { InterPageSpacing.toPx() }

        Column(modifier) {
            val contentPaddingValue =
                if (pages.size > 1) {
                    InterPageSpacing
                } else {
                    0.dp
                }
            val contentPadding = PaddingValues(horizontal = contentPaddingValue)
            val nestedScrollConnection =
                remember(viewModel) {
                    object : NestedScrollConnection {
                        override suspend fun onPreFling(available: Velocity): Velocity {
                            viewModel.registerSideSwipeGesture()
                            return Velocity.Zero
                        }
                    }
                }

            /* Use negative padding equal with value equal to content padding. That way, each page
             * layout extends to the sides, but the content is as if there was no padding. That
             * way, the clipping bounds of the HorizontalPager extend beyond the tiles in each page.
             */
            if (pages.size == 1 && preview == null) {
                CompositionLocalProvider(LocalQsTilePlaces provides places) {
                    with(delegateGridLayout) {
                        TileGrid(
                            tiles = pages[0],
                            modifier = Modifier.fillMaxWidth(),
                            listening = listening,
                            enableRevealEffect = false,
                        )
                    }
                }
            } else {
                HorizontalPager(
                    state = pagerState,
                    modifier =
                        Modifier.sysuiResTag("qs_pager")
                            .padding(horizontal = { -contentPaddingValue.roundToPx() })
                            .nestedScroll(nestedScrollConnection)
                            .then(
                                if (preview != null) {
                                    Modifier.onGloballyPositioned {
                                        preview.pager = it.boundsInRoot()
                                    }
                                } else {
                                    Modifier
                                }
                            ),
                    contentPadding = contentPadding,
                    pageSpacing = if (pages.size > 1) InterPageSpacing else 0.dp,
                    beyondViewportPageCount = if (dragging && places != null) pages.size else 1,
                    verticalAlignment = Alignment.Top,
                    userScrollEnabled = !dragging,
                ) { index ->
                    val page = pages[index]
                    val previewPage =
                        if (preview != null) QsPreviewPage(index == pages.lastIndex, rows) else null
                    val lifted = preview?.dragging?.let { spec -> page.any { it.spec == spec } }

                    CompositionLocalProvider(
                        LocalQsPreviewPage provides previewPage,
                        LocalQsMotionPage provides index,
                        LocalQsTilePlaces provides places,
                    ) {
                        with(delegateGridLayout) {
                            TileGrid(
                                tiles = page,
                                modifier =
                                    (when {
                                            lifted == true -> Modifier.zIndex(1f)
                                            motion?.pages == QsMotionPages.DEPTH ->
                                                Modifier.zIndex(-index.toFloat())
                                            else -> Modifier
                                        })
                                        .thenIf(motion != null) {
                                            Modifier.qsMotionPage(
                                                motion!!,
                                                pagerState,
                                                index,
                                                motionSpacing,
                                            )
                                        },
                                listening = listening,
                                enableRevealEffect = false,
                            )
                        }
                    }
                }
            }
            FooterBar(
                buildNumberViewModelFactory = viewModel.buildNumberViewModelFactory,
                pagerState = pagerState,
                showArrowsInPager = viewModel.showArrowsInPagerDots,
                editButtonViewModelFactory = viewModel.editModeButtonViewModelFactory,
                isVisible = { listening() && layoutState.isIdle() },
            )
        }
    }
}

val LocalQsTilePlaces = compositionLocalOf<Map<TileSpec, TilePlacement>?> { null }

private const val ONE_PAGE_ROWS = 1000

private object Dimensions {
    val FooterHeight = 48.dp
    val InterPageSpacing = 16.dp
}

@Composable
private fun FooterBar(
    buildNumberViewModelFactory: BuildNumberViewModel.Factory,
    pagerState: PagerState,
    showArrowsInPager: Boolean,
    editButtonViewModelFactory: EditModeButtonViewModel.Factory,
    isVisible: () -> Boolean = { true },
) {
    val editButtonViewModel =
        rememberViewModel(traceName = "PaginatedGridLayout-editButtonViewModel") {
            editButtonViewModelFactory.create()
        }

    // Use requiredHeight so it won't be squished if the view doesn't quite fit. As this is
    // expected to be inside a scrollable container, this should not be an issue.
    // Also, we construct the layout this way to do the following:
    // * PagerDots is centered in the row, taking as much space as it needs.
    // * On the start side, we place the BuildNumber, taking as much space as it needs, but
    //   constrained by the available space left over after PagerDots.
    // * On the end side, we place the edit mode button, with the same constraints as for
    //   BuildNumber (but it will usually fit, as it's just a square button).
    Row(
        modifier = Modifier.requiredHeight(FooterHeight).fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = spacedBy(8.dp),
    ) {
        Row(Modifier.weight(1f)) {
            BuildNumber(viewModelFactory = buildNumberViewModelFactory)
            Spacer(modifier = Modifier.weight(1f))
        }
        PagerDots(
            pagerState = pagerState,
            activeColor = MaterialTheme.colorScheme.onSurfaceVariant,
            nonActiveColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = .5f),
            modifier = Modifier.wrapContentWidth(),
            showArrows = showArrowsInPager,
            clickToCyclePages = !showArrowsInPager,
        )
        Row(Modifier.weight(1f)) {
            Spacer(modifier = Modifier.weight(1f))
            EditModeButton(viewModel = editButtonViewModel, isVisible = isVisible())
        }
    }
}
