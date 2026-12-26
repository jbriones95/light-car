package dev.jbrio.lightcar

import com.thelightphone.sdk.car.LightCarProtocol
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class DrivePreviewLogicTest {
    private val media = ProjectedApp(
        packageName = "com.sublunar.amp",
        label = "Amp",
        kind = ProjectedAppKind.MEDIA,
        ready = true,
    )
    private val maps = ProjectedApp(
        packageName = "dev.jbrio.lightmaps",
        label = "Light Maps",
        kind = ProjectedAppKind.NAVIGATION,
        ready = true,
    )

    @Test
    fun `preview page picks the open app launcher or empty state`() {
        assertEquals(
            PreviewPage.App,
            DriveUiState(apps = listOf(media), selectedApp = media.packageName).previewPage(),
        )
        assertEquals(
            PreviewPage.Launcher,
            DriveUiState(apps = listOf(media)).previewPage(),
        )
        assertEquals(PreviewPage.Empty, DriveUiState().previewPage())
        assertEquals(
            PreviewPage.Launcher,
            DriveUiState(apps = listOf(media), selectedApp = "gone").previewPage(),
        )
        assertEquals(
            PreviewPage.Empty,
            DriveUiState(selectedApp = "gone").previewPage(),
        )
    }

    @Test
    fun `car audio row follows capture and projection state`() {
        assertEquals(CarAudioRow.Active, carAudioRow(active = true, projecting = true))
        assertEquals(CarAudioRow.Active, carAudioRow(active = true, projecting = false))
        assertEquals(CarAudioRow.TurnOn, carAudioRow(active = false, projecting = true))
        assertEquals(CarAudioRow.Off, carAudioRow(active = false, projecting = false))
    }

    @Test
    fun `preview error prefers phone voice error and ignores blanks`() {
        assertEquals("voice failed", previewError("voice failed", "video failed"))
        assertEquals("video failed", previewError(null, "video failed"))
        assertEquals("video failed", previewError("   ", "video failed"))
        assertNull(previewError(null, ""))
        assertNull(previewError(" ", "  "))
    }

    @Test
    fun `media preview controls follow playing buffering and library state`() {
        val paused = mediaPreviewControls(media, showLibrary = false)
        assertEquals(
            listOf("BACK", "PREV", "PLAY", "NEXT", "LIBRARY"),
            paused.map { it.label },
        )
        assertEquals(PreviewControlAction.Back, paused[0].action)
        assertEquals(PreviewControlAction.AppCommand(LightCarProtocol.CMD_PREVIOUS), paused[1].action)
        assertEquals(PreviewControlAction.AppCommand(LightCarProtocol.CMD_TOGGLE), paused[2].action)
        assertEquals(PreviewControlIcon.Play, paused[2].icon)
        assertEquals(PreviewControlAction.AppCommand(LightCarProtocol.CMD_NEXT), paused[3].action)
        assertEquals(PreviewControlAction.ToggleLibrary, paused[4].action)

        val playing = mediaPreviewControls(media.copy(playing = true), showLibrary = false)
        assertEquals("PAUSE", playing[2].label)
        assertEquals(PreviewControlIcon.Pause, playing[2].icon)

        val buffering = mediaPreviewControls(media.copy(buffering = true), showLibrary = true)
        assertEquals("PAUSE", buffering[2].label)
        assertEquals("PLAYER", buffering[4].label)
        assertEquals(PreviewControlAction.ToggleLibrary, buffering[4].action)
    }

    @Test
    fun `navigation preview controls toggle start and stop`() {
        val idle = navigationPreviewControls(maps)
        assertEquals(listOf("BACK", "START", "NEXT"), idle.map { it.label })
        assertEquals(
            listOf(
                PreviewControlIcon.Back,
                PreviewControlIcon.Play,
                PreviewControlIcon.Next,
            ),
            idle.map { it.icon },
        )
        assertEquals(PreviewControlAction.AppCommand(LightCarProtocol.CMD_TOGGLE), idle[1].action)

        val navigating = navigationPreviewControls(maps.copy(playing = true))
        assertEquals("STOP", navigating[1].label)
        assertEquals(PreviewControlIcon.Pause, navigating[1].icon)
    }
}
