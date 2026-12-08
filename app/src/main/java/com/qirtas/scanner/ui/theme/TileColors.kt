package com.qirtas.scanner.ui.theme

import androidx.compose.ui.graphics.Color

/**
 * Vibrant grid tile palette (final variant: الشبكة الزاهية).
 * Each accent is a (light tint, dark icon) pair for light mode and a
 * (dark tile, light icon) pair for dark mode. All pairs verified
 * 2026-12-08 (see DESIGN.md): light icons 4.96–9.80:1 on their tints
 * (need ≥3:1), ink text 13.77–15.14:1 (need ≥4.5:1); dark icons
 * 5.93–8.74:1 on #232838, text 12.18:1. Never use the raw accent as
 * text on its tint — always the dark/light icon variant.
 */
enum class TileAccent(
    val lightTint: Color,
    val lightIcon: Color,
    val darkIcon: Color
) {
    BLUE(
        lightTint = Color(0xFFDCE6F2),
        lightIcon = Color(0xFF1D3557),
        darkIcon = Color(0xFF8FA8D0)
    ),
    AMBER(
        lightTint = Color(0xFFFBEED3),
        lightIcon = Color(0xFF8A5E00),
        darkIcon = Color(0xFFF2C14E)
    ),
    GREEN(
        lightTint = Color(0xFFD8EFEA),
        lightIcon = Color(0xFF1F6B5E),
        darkIcon = Color(0xFF4DB6A6)
    ),
    CORAL(
        lightTint = Color(0xFFFBE3DA),
        lightIcon = Color(0xFF9C3A17),
        darkIcon = Color(0xFFF08A5C)
    ),
    VIOLET(
        lightTint = Color(0xFFE6E2F9),
        lightIcon = Color(0xFF4A3D99),
        darkIcon = Color(0xFFA99CF0)
    );

    companion object {
        /** Dark-mode tile surface (slightly lighter than surface #1C1F2E). */
        val DarkTileSurface = Color(0xFF232838)
    }
}
