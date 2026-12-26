package dev.jbrio.lightcar.video

import com.thelightphone.sdk.ui.LightIconConfiguration
import com.thelightphone.sdk.ui.LightIcons
import java.util.Locale

internal enum class GuidanceGlyph {
    Arrival,
    Ferry,
    Roundabout,
    UTurnLeft,
    UTurnRight,
    SlightLeft,
    Left,
    Straight,
    SlightRight,
    Right,
}

/**
 * Official Light SDK direction icon for the projected guidance glyph, matching
 * the phone UI's LightIcons.DIRECTIONS_* set. Left turns use the left-pointing
 * arrows and right turns the mirrored right-pointing ones, so the arrow always
 * matches the spoken/instruction text.
 */
internal val GuidanceGlyph.icon: LightIconConfiguration
    get() = when (this) {
        GuidanceGlyph.Arrival -> LightIcons.DIRECTIONS_ARRIVAL
        GuidanceGlyph.Ferry -> LightIcons.DIRECTIONS_FERRY
        GuidanceGlyph.Roundabout -> LightIcons.DIRECTIONS_ROUNDABOUT
        GuidanceGlyph.UTurnLeft -> LightIcons.DIRECTIONS_U_TURN_LEFT
        GuidanceGlyph.UTurnRight -> LightIcons.DIRECTIONS_U_TURN_RIGHT
        GuidanceGlyph.SlightLeft -> LightIcons.DIRECTIONS_SLIGHT_LEFT
        GuidanceGlyph.Left -> LightIcons.DIRECTIONS_LEFT
        GuidanceGlyph.Straight -> LightIcons.DIRECTIONS_STRAIGHT
        GuidanceGlyph.SlightRight -> LightIcons.DIRECTIONS_SLIGHT_RIGHT
        GuidanceGlyph.Right -> LightIcons.DIRECTIONS_RIGHT
    }

/**
 * Structured maneuver keys win over the instruction text so street names such
 * as "Right Fork Road" or "Left Court" cannot flip the arrow. Older apps that
 * do not send [maneuver] still get a title heuristic that picks the direction
 * word that appears first ("Turn right onto Left Street" is a right turn).
 */
internal fun guidanceGlyphFor(maneuver: String, title: String): GuidanceGlyph {
    when (maneuver.trim().lowercase(Locale.US).replace('-', '_').replace(' ', '_')) {
        "arrival", "arrive", "arrived", "destination" -> return GuidanceGlyph.Arrival
        "ferry", "boat", "take_ferry", "take_the_ferry" -> return GuidanceGlyph.Ferry
        "roundabout", "round_about", "enter_roundabout", "leave_roundabout",
        "stay_on_roundabout", "exit_roundabout",
        -> return GuidanceGlyph.Roundabout
        "uturn_left", "u_turn_left", "uturnleft" -> return GuidanceGlyph.UTurnLeft
        "uturn_right", "u_turn_right", "uturnright" -> return GuidanceGlyph.UTurnRight
        "slight_left", "turn_slight_left", "keep_left", "bear_left" -> return GuidanceGlyph.SlightLeft
        "slight_right", "turn_slight_right", "keep_right", "bear_right" -> return GuidanceGlyph.SlightRight
        "left", "turn_left", "sharp_left", "turn_sharp_left" -> return GuidanceGlyph.Left
        "right", "turn_right", "sharp_right", "turn_sharp_right" -> return GuidanceGlyph.Right
        "straight", "continue", "go_straight", "no_turn", "start", "depart" -> return GuidanceGlyph.Straight
    }
    return guidanceGlyphForTitle(title)
}

internal fun guidanceGlyphForTitle(title: String): GuidanceGlyph {
    val text = title.lowercase(Locale.US)
    val uTurn = firstWholeWord(text, listOf("u-turn", "u turn", "uturn"))
    val left = firstWholeWord(text, listOf("left"))
    val right = firstWholeWord(text, listOf("right"))
    val direction = listOfNotNull(
        uTurn?.let { it to GuidanceGlyph.UTurnLeft },
        left?.let { it to GuidanceGlyph.Left },
        right?.let { it to GuidanceGlyph.Right },
    ).minByOrNull { it.first }
    if (direction != null) {
        val index = direction.first
        if (direction.second == GuidanceGlyph.UTurnLeft) {
            val phrase = text.substring(index, minOf(text.length, index + 16))
            return if (firstWholeWord(phrase, listOf("right")) != null) {
                GuidanceGlyph.UTurnRight
            } else {
                GuidanceGlyph.UTurnLeft
            }
        }
        val prefix = text.substring(maxOf(0, index - 16), index)
        val slight = listOf("slight", "keep", "bear", "exit", "fork", "merge", "ramp", "stay")
            .any { prefix.contains(it) }
        return when (direction.second) {
            GuidanceGlyph.Left -> if (slight) GuidanceGlyph.SlightLeft else GuidanceGlyph.Left
            else -> if (slight) GuidanceGlyph.SlightRight else GuidanceGlyph.Right
        }
    }
    return when {
        text.contains("arriv") || text.contains("destination reached") -> GuidanceGlyph.Arrival
        text.contains("ferry") || text.contains("boat") -> GuidanceGlyph.Ferry
        text.contains("roundabout") || text.contains("round about") -> GuidanceGlyph.Roundabout
        else -> GuidanceGlyph.Straight
    }
}

/** Finds the first whole-word occurrence of any of [words], so "left" in "leftover" does not match. */
private fun firstWholeWord(text: String, words: List<String>): Int? {
    var best: Int? = null
    for (word in words) {
        var index = text.indexOf(word)
        while (index >= 0) {
            val startOk = index == 0 || !text[index - 1].isLetter()
            val end = index + word.length
            val endOk = end >= text.length || !text[end].isLetter()
            if (startOk && endOk) {
                if (best == null || index < best) best = index
                break
            }
            index = text.indexOf(word, index + 1)
        }
    }
    return best
}
