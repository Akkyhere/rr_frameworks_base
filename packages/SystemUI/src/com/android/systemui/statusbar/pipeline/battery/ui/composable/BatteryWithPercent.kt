/*
 * Copyright (C) 2025 crDroid Android Project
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

package com.android.systemui.statusbar.pipeline.battery.ui.composable

import android.graphics.Rect
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.onLayoutRectChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.android.systemui.statusbar.phone.domain.interactor.IsAreaDark
import com.android.systemui.statusbar.pipeline.battery.data.repository.BatteryRepository
import com.android.systemui.statusbar.pipeline.battery.shared.ui.BatteryColors
import com.android.systemui.statusbar.pipeline.battery.ui.viewmodel.BatteryViewModel
import com.android.systemui.statusbar.pipeline.shared.ui.view.StatusBarIconColor
import com.android.systemui.statusbar.pipeline.shared.ui.view.StatusBarIconSize

@Composable
fun BatteryWithPercent(
    viewModel: BatteryViewModel,
    isDarkProvider: () -> IsAreaDark,
    modifier: Modifier = Modifier,
    showPercent: Boolean = true,
    showEstimate: Boolean = false,
    place: Int = 0,
) {
    val scale = StatusBarIconSize.rememberScale(StatusBarIconSize.BATTERY)
    val iconColors by StatusBarIconColor.colors.collectAsState()

    val batteryHeight =
        with(LocalDensity.current) {
            BatteryViewModel.getStatusBarBatteryHeight(LocalContext.current).toDp()
        } * scale

    val textStyle =
        with(LocalDensity.current) {
            val style = BatteryViewModel.getStatusBarBatteryTextStyle(LocalContext.current)
            style.copy(
                fontSize = style.fontSize * scale,
                platformStyle = PlatformTextStyle(
                    includeFontPadding = false
                ),
                lineHeightStyle = LineHeightStyle(
                    alignment = LineHeightStyle.Alignment.Center,
                    trim = LineHeightStyle.Trim.Both,
                )
            )
        }

    var bounds by remember { mutableStateOf(Rect()) }

    val colorProducer = {
        val dark = isDarkProvider().isDarkTheme(bounds)
        val stock =
            if (dark) BatteryColors.DarkTheme.Default.fill else BatteryColors.LightTheme.Default.fill
        Color(iconColors.color(StatusBarIconColor.BATTERY or place, dark, stock.toArgb()))
    }

    Row(
        modifier =
            modifier.wrapContentWidth().onLayoutRectChanged { relativeLayoutBounds ->
                bounds =
                    with(relativeLayoutBounds.boundsInScreen) { Rect(left, top, right, bottom) }
            },
        horizontalArrangement = Arrangement.spacedBy(4.dp * scale),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val bigPercent = viewModel.batteryIconStyle == BatteryRepository.ICON_STYLE_BIG_PERCENT
        if (viewModel.batteryIconStyle != BatteryRepository.ICON_STYLE_TEXT && !bigPercent) {
            UnifiedBattery(
                viewModel = viewModel,
                isDarkProvider = isDarkProvider,
                place = place,
                modifier =
                    Modifier.height(
                            if (isCircleBatteryStyle(viewModel.batteryIconStyle)) {
                                batteryHeight * CIRCLE_BATTERY_SCALE
                            } else {
                                batteryHeight
                            }
                        )
                        .wrapContentWidth(),
            )
        }

        if (showPercent) {
            viewModel.batteryPercent?.let {
                if (bigPercent) {
                    // RR: the number bold and larger, the percent sign small.
                    val big = textStyle.fontSize * 1.25f
                    val small = textStyle.fontSize * 0.7f
                    BasicText(
                        text =
                            buildAnnotatedString {
                                for (c in it) {
                                    withStyle(
                                        if (c.isDigit()) {
                                            SpanStyle(fontSize = big, fontWeight = FontWeight.Bold)
                                        } else {
                                            SpanStyle(fontSize = small)
                                        }
                                    ) {
                                        append(c)
                                    }
                                }
                            },
                        color = colorProducer,
                        style = textStyle,
                        maxLines = 1,
                        modifier = Modifier.align(Alignment.CenterVertically),
                    )
                } else {
                    BasicText(
                        text = it,
                        color = colorProducer,
                        style = textStyle,
                        maxLines = 1,
                        modifier = Modifier.align(Alignment.CenterVertically)
                    )
                }
            }
        }

        if (showEstimate) {
            viewModel.batteryTimeRemainingEstimate?.let {
                BasicText(
                    text = it,
                    color = colorProducer,
                    style = textStyle,
                    maxLines = 1,
                    modifier = Modifier.basicMarquee(iterations = 1),
                )
            }
        }
    }
}
