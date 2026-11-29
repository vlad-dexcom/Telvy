package tv.telvy.core.designsystem.adaptive

import androidx.compose.runtime.Composable

/**
 * UI form factor the layout is designed for. Not the runtime platform (`core:common` `Platform`):
 * one Android APK runs as [Tv] or [Phone], so the two enums answer different questions.
 */
public enum class DeviceType { Tv, Phone, Desktop }

/**
 * Android: [DeviceType.Tv] when `UiModeManager` reports `UI_MODE_TYPE_TELEVISION` or `FEATURE_LEANBACK` is present,
 * else [DeviceType.Phone] (tablets, foldables and ChromeOS devices included). Desktop: always [DeviceType.Desktop].
 */
@Composable
public expect fun rememberDeviceType(): DeviceType
