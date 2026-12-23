package com.termux.agent.presentation.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight

private val Default = Typography()

private fun TextStyle.asTerminalHeading(): TextStyle =
    copy(fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold)

internal val TermuxTypography = Typography(
    headlineMedium = Default.headlineMedium.asTerminalHeading(),
    headlineSmall = Default.headlineSmall.asTerminalHeading(),
    titleLarge = Default.titleLarge.asTerminalHeading().copy(fontSize = Default.titleMedium.fontSize * 1.2f)
)
