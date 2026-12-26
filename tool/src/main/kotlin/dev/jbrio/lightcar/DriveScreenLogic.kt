package dev.jbrio.lightcar

import com.thelightphone.sdk.car.LightCarProtocol

/** Which root view the phone-side Drive preview shows for [DriveUiState]. */
enum class PreviewPage { App, Launcher, Empty }

fun DriveUiState.previewPage(): PreviewPage = when {
    openedApp != null -> PreviewPage.App
    apps.isNotEmpty() -> PreviewPage.Launcher
    else -> PreviewPage.Empty
}

/** Which row the Session page shows for car audio. */
enum class CarAudioRow { Active, TurnOn, Off }

fun carAudioRow(active: Boolean, projecting: Boolean): CarAudioRow = when {
    active -> CarAudioRow.Active
    projecting -> CarAudioRow.TurnOn
    else -> CarAudioRow.Off
}

/** The error text shown on the Session page: phone voice errors win over video errors. */
fun previewError(voiceError: String?, videoError: String): String? =
    voiceError?.takeIf { it.isNotBlank() } ?: videoError.takeIf { it.isNotBlank() }

enum class PreviewControlIcon { Back, Previous, Play, Pause, Next, Library }

sealed interface PreviewControlAction {
    data object Back : PreviewControlAction
    data class AppCommand(val command: String) : PreviewControlAction
    data object ToggleLibrary : PreviewControlAction
}

/** One button on the phone preview's transport bar. */
data class PreviewControl(
    val label: String,
    val icon: PreviewControlIcon,
    val action: PreviewControlAction,
)

fun mediaPreviewControls(app: ProjectedApp, showLibrary: Boolean): List<PreviewControl> {
    val showPause = app.playing || app.buffering
    return listOf(
        PreviewControl("BACK", PreviewControlIcon.Back, PreviewControlAction.Back),
        PreviewControl("PREV", PreviewControlIcon.Previous, PreviewControlAction.AppCommand(LightCarProtocol.CMD_PREVIOUS)),
        PreviewControl(
            if (showPause) "PAUSE" else "PLAY",
            if (showPause) PreviewControlIcon.Pause else PreviewControlIcon.Play,
            PreviewControlAction.AppCommand(LightCarProtocol.CMD_TOGGLE),
        ),
        PreviewControl("NEXT", PreviewControlIcon.Next, PreviewControlAction.AppCommand(LightCarProtocol.CMD_NEXT)),
        PreviewControl(
            if (showLibrary) "PLAYER" else "LIBRARY",
            PreviewControlIcon.Library,
            PreviewControlAction.ToggleLibrary,
        ),
    )
}

fun navigationPreviewControls(app: ProjectedApp): List<PreviewControl> = listOf(
    PreviewControl("BACK", PreviewControlIcon.Back, PreviewControlAction.Back),
    PreviewControl(
        app.navigationActionLabel,
        if (app.playing) PreviewControlIcon.Pause else PreviewControlIcon.Play,
        PreviewControlAction.AppCommand(LightCarProtocol.CMD_TOGGLE),
    ),
    PreviewControl("NEXT", PreviewControlIcon.Next, PreviewControlAction.AppCommand(LightCarProtocol.CMD_NEXT)),
)
