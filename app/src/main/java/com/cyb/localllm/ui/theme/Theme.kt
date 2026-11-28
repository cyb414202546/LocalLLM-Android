package com.cyb.localllm.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

@Immutable
data class ChatPalette(
    val chatCanvas: Color,
    val topBarContainer: Color,
    val inputBarContainer: Color,
    val inputFieldContainer: Color,
    val userBubble: Color,
    val onUserBubble: Color,
    val assistantBubble: Color,
    val onAssistantBubble: Color,
    val hairline: Color,
    val thoughtSurface: Color,
    val codeSurface: Color,
    val timeChipBg: Color,
    val accentGreen: Color,
)

private val LightChatPalette = ChatPalette(
    chatCanvas = LightChatCanvas,
    topBarContainer = LightTopBar,
    inputBarContainer = LightInputBar,
    inputFieldContainer = LightInputField,
    userBubble = LightUserBubble,
    onUserBubble = LightOnUserBubble,
    assistantBubble = LightAssistantBubble,
    onAssistantBubble = LightOnAssistantBubble,
    hairline = LightHairline,
    thoughtSurface = LightThoughtSurface,
    codeSurface = LightCodeSurface,
    timeChipBg = LightTimeChipBg,
    accentGreen = WeChatGreen,
)

private val DarkChatPalette = ChatPalette(
    chatCanvas = DarkChatCanvas,
    topBarContainer = DarkTopBar,
    inputBarContainer = DarkInputBar,
    inputFieldContainer = DarkInputField,
    userBubble = DarkUserBubble,
    onUserBubble = DarkOnUserBubble,
    assistantBubble = DarkAssistantBubble,
    onAssistantBubble = DarkOnAssistantBubble,
    hairline = DarkHairline,
    thoughtSurface = DarkThoughtSurface,
    codeSurface = DarkCodeSurface,
    timeChipBg = DarkTimeChipBg,
    accentGreen = WeChatGreenDark,
)

val LocalChatPalette = staticCompositionLocalOf { LightChatPalette }

private val LightColorScheme = lightColorScheme(
    primary = WeChatGreen,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFD6F6DF),
    onPrimaryContainer = Color(0xFF063A1D),
    secondary = Color(0xFF4A6352),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFD5E8DA),
    onSecondaryContainer = Color(0xFF152A1D),
    tertiary = Color(0xFF2B6B7D),
    onTertiary = Color.White,
    background = LightChatCanvas,
    onBackground = Color(0xFF191C1A),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF191C1A),
    surfaceVariant = Color(0xFFE3E7E4),
    onSurfaceVariant = Color(0xFF5A635D),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFF6F7F6),
    surfaceContainer = Color(0xFFF0F2F0),
    surfaceContainerHigh = Color(0xFFE7EAE8),
    outline = Color(0xFFBCC4BF),
    outlineVariant = Color(0xFFDDE2DF),
)

private val DarkColorScheme = darkColorScheme(
    primary = WeChatGreenDark,
    onPrimary = Color(0xFF00210E),
    primaryContainer = Color(0xFF164D2F),
    onPrimaryContainer = Color(0xFFB9F2CB),
    secondary = Color(0xFFA7C4B0),
    onSecondary = Color(0xFF162D1F),
    secondaryContainer = Color(0xFF2A3E31),
    onSecondaryContainer = Color(0xFFD1E8D8),
    tertiary = Color(0xFF8AC8DB),
    onTertiary = Color(0xFF063542),
    background = DarkChatCanvas,
    onBackground = Color(0xFFE6E9EC),
    surface = Color(0xFF191B1E),
    onSurface = Color(0xFFE6E9EC),
    surfaceVariant = Color(0xFF2A2E33),
    onSurfaceVariant = Color(0xFFA2ABB2),
    surfaceContainerLowest = Color(0xFF111214),
    surfaceContainerLow = Color(0xFF1A1C1F),
    surfaceContainer = Color(0xFF1F2226),
    surfaceContainerHigh = Color(0xFF272B30),
    outline = Color(0xFF4A5158),
    outlineVariant = Color(0xFF2D3238),
)

@Composable
fun LocalLLMTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    val colorScheme = if (darkTheme) DarkColorScheme else LightColorScheme
    val chatPalette = if (darkTheme) DarkChatPalette else LightChatPalette

    CompositionLocalProvider(LocalChatPalette provides chatPalette) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = Typography,
            content = content,
        )
    }
}
