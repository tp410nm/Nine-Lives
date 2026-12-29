package com.example.ui.theme

import androidx.compose.ui.graphics.Color

// Nine Lives cloud console palette
val BrandBlue = Color(0xFF2563EB)
val BrandBlueDark = Color(0xFF1D4ED8)
val BrandBlueSoft = Color(0xFFEFF6FF)
val BrandBlueBorder = Color(0xFFBFDBFE)

val CanvasLight = Color(0xFFF8FAFC)
val SurfaceWhite = Color(0xFFFFFFFF)
val SurfaceSubtle = Color(0xFFF1F5F9)
val BorderLight = Color(0xFFE2E8F0)
val TextPrimary = Color(0xFF0F172A)
val TextSecondary = Color(0xFF475569)
val TextMuted = Color(0xFF94A3B8)

val StatusEmerald = Color(0xFF059669)
val StatusEmeraldSoft = Color(0xFFECFDF5)
val StatusAmber = Color(0xFFD97706)
val StatusAmberSoft = Color(0xFFFFFBEB)
val StatusRed = Color(0xFFDC2626)
val StatusRedSoft = Color(0xFFFEF2F2)
val StatusIndigo = Color(0xFF4F46E5)
val StatusIndigoSoft = Color(0xFFEEF2FF)

// Dark palette tokens
val CanvasDark = Color(0xFF0B1120)
val SurfaceDark = Color(0xFF111827)
val SurfaceDarkElevated = Color(0xFF1E293B)
val BorderDark = Color(0xFF334155)
val TextPrimaryDark = Color(0xFFF8FAFC)
val TextSecondaryDark = Color(0xFFCBD5E1)
val BrandBlueDarkMode = Color(0xFF60A5FA)

// Distinct colors for up to 9 Google Drive account segments
val AccountPaletteHex = listOf(
    "#2563EB", // Royal Blue
    "#059669", // Emerald
    "#7C3AED", // Violet
    "#0891B2", // Cyan
    "#D97706", // Amber
    "#E11D48", // Rose
    "#4F46E5", // Indigo
    "#0D9488", // Teal
    "#EA580C"  // Orange
)

fun parseHexColor(hex: String, fallback: Color = BrandBlue): Color {
    return try {
        val cleaned = hex.removePrefix("#")
        val colorLong = cleaned.toLong(16)
        when (cleaned.length) {
            6 -> Color(0xFF000000L or colorLong)
            8 -> Color(colorLong)
            else -> fallback
        }
    } catch (_: Exception) {
        fallback
    }
}
