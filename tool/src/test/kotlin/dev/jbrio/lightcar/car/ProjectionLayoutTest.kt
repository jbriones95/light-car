package dev.jbrio.lightcar.car

import kotlin.test.Test
import kotlin.test.assertEquals

class ProjectionLayoutTest {

    private fun video(
        resolution: Int,
        widthMargin: Int = 0,
        heightMargin: Int = 0,
        codecType: Int = AaEnums.CODEC_VIDEO_H264_BP,
        uiMargins: AaInsets? = null,
        contentInsets: AaInsets? = null,
    ) = AaVideoConfig(
        resolution = resolution,
        fps = AaEnums.FPS_30,
        marginWidth = widthMargin,
        marginHeight = heightMargin,
        dpi = 160,
        additionalDepth = 0,
        codecType = codecType,
        uiMargins = uiMargins,
        contentInsets = contentInsets,
    )

    @Test
    fun `legacy width and height margins split evenly around the frame`() {
        val layout = ProjectionLayout.of(video(AaEnums.RES_720P, widthMargin = 101, heightMargin = 41))
        assertEquals(1280, layout.width)
        assertEquals(720, layout.height)
        assertEquals(50, layout.marginLeft)
        assertEquals(51, layout.marginRight)
        assertEquals(20, layout.marginTop)
        assertEquals(21, layout.marginBottom)
        assertEquals(1179, layout.visibleWidth)
        assertEquals(679, layout.visibleHeight)
        assertEquals(50, layout.contentLeft)
        assertEquals(20, layout.contentTop)
        assertEquals(1179, layout.contentWidth)
        assertEquals(679, layout.contentHeight)
    }

    @Test
    fun `explicit ui margins replace the legacy margin pair`() {
        val layout = ProjectionLayout.of(
            video(
                AaEnums.RES_720P,
                widthMargin = 200,
                heightMargin = 100,
                uiMargins = AaInsets(left = 10, top = 20, right = 30, bottom = 40),
            ),
        )
        assertEquals(10, layout.marginLeft)
        assertEquals(20, layout.marginTop)
        assertEquals(30, layout.marginRight)
        assertEquals(40, layout.marginBottom)
        assertEquals(1240, layout.visibleWidth)
        assertEquals(660, layout.visibleHeight)
    }

    @Test
    fun `content insets shrink the content rectangle`() {
        val layout = ProjectionLayout.of(
            video(
                AaEnums.RES_720P,
                uiMargins = AaInsets(left = 10, top = 20, right = 30, bottom = 40),
                contentInsets = AaInsets(left = 5, top = 6, right = 7, bottom = 8),
            ),
        )
        assertEquals(15, layout.contentLeft)
        assertEquals(26, layout.contentTop)
        assertEquals(1280 - 15 - (30 + 7), layout.contentWidth)
        assertEquals(720 - 26 - (40 + 8), layout.contentHeight)
    }

    @Test
    fun `huge margins and insets leave at least one pixel`() {
        val layout = ProjectionLayout.of(
            video(
                AaEnums.RES_720P,
                uiMargins = AaInsets(left = -5, top = 10_000, right = -1, bottom = 10_000),
                contentInsets = AaInsets(left = 10_000, top = 10_000, right = 10_000, bottom = 10_000),
            ),
        )
        assertEquals(0, layout.marginLeft)
        assertEquals(719, layout.marginTop)
        assertEquals(1, layout.visibleHeight)
        assertEquals(1, layout.contentWidth)
        assertEquals(1, layout.contentHeight)
        assertEquals(1279, layout.contentLeft)
        assertEquals(719, layout.contentTop)
    }

    @Test
    fun `portrait and widescreen resolutions keep their real size`() {
        assertEquals(720 to 1280, ProjectionLayout.of(video(6)).let { it.width to it.height })
        assertEquals(1920 to 720, ProjectionLayout.of(video(3, heightMargin = 360)).let { it.visibleWidth to it.visibleHeight })
    }

    @Test
    fun `picks 720p when the head unit offers up to 1080p`() {
        val configs = listOf(
            video(AaEnums.RES_480P),
            video(AaEnums.RES_720P),
            video(AaEnums.RES_1080P),
        )
        assertEquals(1, AaMessages.chooseVideoIndex(configs, emptyList()))
    }

    @Test
    fun `honours the head unit's preferred configuration indices`() {
        val configs = listOf(
            video(AaEnums.RES_480P),
            video(AaEnums.RES_720P),
            video(AaEnums.RES_1080P),
        )
        // Only the preferred index is allowed, even when a larger config exists.
        assertEquals(2, AaMessages.chooseVideoIndex(configs, listOf(2)))
        // Among [1080p, 480p], 1080p does not fit the 720 limit, so 480p wins.
        assertEquals(0, AaMessages.chooseVideoIndex(configs, listOf(2, 0)))
        // Out-of-range preferences fall back to the offered list.
        assertEquals(1, AaMessages.chooseVideoIndex(configs, listOf(99)))
    }

    @Test
    fun `chooses media 48k stereo and guidance 16k mono audio configs`() {
        val configs = listOf(
            AaAudioConfig(sampleRate = 16_000, bitDepth = 16, channelCount = 1),
            AaAudioConfig(sampleRate = 48_000, bitDepth = 16, channelCount = 2),
            AaAudioConfig(sampleRate = 48_000, bitDepth = 16, channelCount = 1),
        )
        assertEquals(
            1,
            AaMessages.chooseAudioIndex(AaEnums.AUDIO_MEDIA, configs, preferred = emptyList()),
        )
        assertEquals(
            0,
            AaMessages.chooseAudioIndex(AaEnums.AUDIO_GUIDANCE, configs, preferred = emptyList()),
        )
        // The head unit's preferred index wins when valid.
        assertEquals(
            2,
            AaMessages.chooseAudioIndex(AaEnums.AUDIO_MEDIA, configs, preferred = listOf(2)),
        )
    }

    @Test
    fun `a 1080p config whose visible height fits 720 is chosen`() {
        val configs = listOf(
            video(AaEnums.RES_720P),
            video(AaEnums.RES_1080P, heightMargin = 360),
        )
        assertEquals(1, AaMessages.chooseVideoIndex(configs, emptyList()))
    }

    @Test
    fun `prefers h264 configs among the preferred indices`() {
        val configs = listOf(
            video(AaEnums.RES_1080P, codecType = 4), // H.265
            video(AaEnums.RES_720P, codecType = AaEnums.CODEC_VIDEO_H264_BP),
        )
        assertEquals(1, AaMessages.chooseVideoIndex(configs, emptyList()))
    }

    @Test
    fun `video config with ui insets is parsed from discovery`() {
        val bytes = ProtoWriter().apply {
            message(1) {
                uint32(1, AaChannel.VIDEO)
                message(3) {
                    int32(1, AaEnums.CODEC_VIDEO_H264_BP)
                    message(4) {
                        int32(1, AaEnums.RES_720P)
                        int32(2, AaEnums.FPS_30)
                        uint32(3, 40)
                        uint32(4, 20)
                        uint32(5, 160)
                        int32(10, AaEnums.CODEC_VIDEO_H264_BP)
                        message(11) {
                            message(1) {
                                uint32(1, 4)
                                uint32(2, 6)
                                uint32(3, 8)
                                uint32(4, 10)
                            }
                            message(2) {
                                uint32(1, 12)
                                uint32(2, 14)
                                uint32(3, 16)
                                uint32(4, 18)
                            }
                        }
                    }
                }
            }
        }.toByteArray()
        val config = AaMessages.parseServiceDiscoveryResponse(bytes)
            .channels.single().avChannel!!.videoConfigs.single()
        assertEquals(40, config.marginWidth)
        assertEquals(20, config.marginHeight)
        assertEquals(AaInsets(left = 8, top = 4, right = 10, bottom = 6), config.uiMargins)
        assertEquals(AaInsets(left = 16, top = 12, right = 18, bottom = 14), config.contentInsets)
    }
}
