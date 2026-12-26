package dev.jbrio.lightcar.video

import com.thelightphone.sdk.ui.LightIcons
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class GuidanceGlyphTest {
    @Test
    fun `every maneuver key from the maps app maps to its own glyph`() {
        assertEquals(GuidanceGlyph.Straight, guidanceGlyphFor("straight", ""))
        assertEquals(GuidanceGlyph.SlightLeft, guidanceGlyphFor("slight_left", ""))
        assertEquals(GuidanceGlyph.Left, guidanceGlyphFor("left", ""))
        assertEquals(GuidanceGlyph.Left, guidanceGlyphFor("sharp_left", ""))
        assertEquals(GuidanceGlyph.SlightRight, guidanceGlyphFor("slight_right", ""))
        assertEquals(GuidanceGlyph.Right, guidanceGlyphFor("right", ""))
        assertEquals(GuidanceGlyph.Right, guidanceGlyphFor("sharp_right", ""))
        assertEquals(GuidanceGlyph.UTurnLeft, guidanceGlyphFor("uturn_left", ""))
        assertEquals(GuidanceGlyph.UTurnRight, guidanceGlyphFor("uturn_right", ""))
        assertEquals(GuidanceGlyph.Roundabout, guidanceGlyphFor("roundabout", ""))
        assertEquals(GuidanceGlyph.Arrival, guidanceGlyphFor("arrival", ""))
        assertEquals(GuidanceGlyph.Ferry, guidanceGlyphFor("ferry", ""))
    }

    @Test
    fun `maneuver keys ignore case, spacing, dashes and word variants`() {
        assertEquals(GuidanceGlyph.Left, guidanceGlyphFor(" LEFT ", "Turn right"))
        assertEquals(GuidanceGlyph.SlightRight, guidanceGlyphFor("Slight-Right", ""))
        assertEquals(GuidanceGlyph.UTurnLeft, guidanceGlyphFor("U-Turn-Left", ""))
        assertEquals(GuidanceGlyph.UTurnRight, guidanceGlyphFor("u_turn_right", ""))
        assertEquals(GuidanceGlyph.Right, guidanceGlyphFor("turn_right", ""))
        assertEquals(GuidanceGlyph.Straight, guidanceGlyphFor("no_turn", "Turn left"))
        assertEquals(GuidanceGlyph.Arrival, guidanceGlyphFor("arrived", ""))
    }

    @Test
    fun `structured maneuver wins over conflicting street names`() {
        assertEquals(GuidanceGlyph.Left, guidanceGlyphFor("left", "Turn left onto Right Fork Road"))
        assertEquals(GuidanceGlyph.Right, guidanceGlyphFor("right", "Turn right onto Left Court"))
        assertEquals(GuidanceGlyph.SlightLeft, guidanceGlyphFor("slight_left", "Keep right onto Left Street"))
        assertEquals(GuidanceGlyph.SlightRight, guidanceGlyphFor("slight_right", "Keep right onto Left Lane"))
        assertEquals(GuidanceGlyph.UTurnLeft, guidanceGlyphFor("uturn_left", "Make a U-turn"))
        assertEquals(GuidanceGlyph.UTurnRight, guidanceGlyphFor("uturn_right", "Make a U-turn"))
        assertEquals(GuidanceGlyph.Roundabout, guidanceGlyphFor("roundabout", "Turn left at the roundabout"))
        assertEquals(GuidanceGlyph.Arrival, guidanceGlyphFor("arrival", "Turn right onto Arrival Way"))
        assertEquals(GuidanceGlyph.Ferry, guidanceGlyphFor("ferry", "Turn left onto Ferry Road"))
    }

    @Test
    fun `older apps without maneuver keys fall back to the leading action`() {
        assertEquals(GuidanceGlyph.Left, guidanceGlyphFor("", "Turn left onto Main Street"))
        assertEquals(GuidanceGlyph.Right, guidanceGlyphFor("", "Turn right onto Main Street"))
        assertEquals(GuidanceGlyph.Right, guidanceGlyphFor("", "Turn right onto Left Street"))
        assertEquals(GuidanceGlyph.Left, guidanceGlyphFor("", "Turn left onto Right Fork Road"))
        assertEquals(GuidanceGlyph.Left, guidanceGlyphFor("", "Turn sharp left onto Main Street"))
        assertEquals(GuidanceGlyph.Right, guidanceGlyphFor("", "Turn sharp right onto Main Street"))
        assertEquals(GuidanceGlyph.SlightLeft, guidanceGlyphFor("", "Keep left toward Highway 10"))
        assertEquals(GuidanceGlyph.SlightRight, guidanceGlyphFor("", "Keep right toward Left Lane"))
        assertEquals(GuidanceGlyph.SlightLeft, guidanceGlyphFor("", "Slight left onto Right Street"))
        assertEquals(GuidanceGlyph.SlightRight, guidanceGlyphFor("", "Exit right onto Left Road"))
        assertEquals(GuidanceGlyph.UTurnLeft, guidanceGlyphFor("", "Make a U-turn"))
        assertEquals(GuidanceGlyph.Roundabout, guidanceGlyphFor("", "Enter the roundabout"))
        assertEquals(GuidanceGlyph.Roundabout, guidanceGlyphFor("", "At the roundabout, take the second exit"))
        assertEquals(GuidanceGlyph.Arrival, guidanceGlyphFor("", "You have arrived"))
        assertEquals(GuidanceGlyph.Ferry, guidanceGlyphFor("", "Take the ferry to Bainbridge Island"))
        assertEquals(GuidanceGlyph.Straight, guidanceGlyphFor("", "Continue straight"))
        assertEquals(GuidanceGlyph.Straight, guidanceGlyphFor("", "Leftover Bakery"))
        assertEquals(GuidanceGlyph.Right, guidanceGlyphFor("", "Turn right onto Ferry Road"))
        assertEquals(GuidanceGlyph.Left, guidanceGlyphFor("", "Turn left onto Arrival Way"))
    }

    @Test
    fun `every guidance glyph uses its official Light SDK direction icon`() {
        assertEquals(LightIcons.DIRECTIONS_STRAIGHT, GuidanceGlyph.Straight.icon)
        assertEquals(LightIcons.DIRECTIONS_SLIGHT_LEFT, GuidanceGlyph.SlightLeft.icon)
        assertEquals(LightIcons.DIRECTIONS_LEFT, GuidanceGlyph.Left.icon)
        assertEquals(LightIcons.DIRECTIONS_SLIGHT_RIGHT, GuidanceGlyph.SlightRight.icon)
        assertEquals(LightIcons.DIRECTIONS_RIGHT, GuidanceGlyph.Right.icon)
        assertEquals(LightIcons.DIRECTIONS_U_TURN_LEFT, GuidanceGlyph.UTurnLeft.icon)
        assertEquals(LightIcons.DIRECTIONS_U_TURN_RIGHT, GuidanceGlyph.UTurnRight.icon)
        assertEquals(LightIcons.DIRECTIONS_ROUNDABOUT, GuidanceGlyph.Roundabout.icon)
        assertEquals(LightIcons.DIRECTIONS_ARRIVAL, GuidanceGlyph.Arrival.icon)
        assertEquals(LightIcons.DIRECTIONS_FERRY, GuidanceGlyph.Ferry.icon)
    }

    @Test
    fun `every guidance glyph has a distinct projected icon`() {
        val icons = GuidanceGlyph.entries.map { it.icon }
        val resources = icons.map { it.drawableResource }
        assertTrue(resources.all { it != 0 }, "Every glyph needs a drawable resource: $resources")
        assertEquals(GuidanceGlyph.entries.size, icons.toSet().size, "Glyphs must not share icons: $icons")
        assertEquals(GuidanceGlyph.entries.size, resources.toSet().size, "Glyphs must not share drawables: $resources")
    }
}
