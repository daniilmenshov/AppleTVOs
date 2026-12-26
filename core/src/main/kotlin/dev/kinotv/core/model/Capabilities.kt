package dev.kinotv.core.model

data class Capabilities(
    val systemAnimatorScale: Float = 1.0f,
    val systemFontScale: Float = 1.0f,
    val receiverIpcAvailable: Boolean = false,
    val isDebugBuild: Boolean = false,
    val supportedLocales: Set<String> = Layout.ALLOWED_LOCALES,
    val canOpenSystemSettings: Boolean = true,
    val projectivyInstalled: Boolean = false,
    val silkInstalled: Boolean = false,
    val appstoreInstalled: Boolean = false,
    val airshowInstalled: Boolean = false
)
