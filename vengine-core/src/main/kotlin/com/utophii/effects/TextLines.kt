package com.utophii.effects

import com.utophii.api.DisplayOptions
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.TextColor
import net.kyori.adventure.text.minimessage.MiniMessage

// MiniMessage lines of one TEXT look, parsed once, and the point colors applied to them.
// A model index selects a visible path glyph or cycles through whole lines
internal class TextLines(val source: List<String>, private val layout: DisplayOptions.TextLayout = DisplayOptions.TextLayout.POINTS) {
    private val lines = source.ifEmpty { listOf("") }.map(MINI_MESSAGE::deserialize)
    val path = if (layout == DisplayOptions.TextLayout.PATH) PathText(lines.single()) else null

    fun line(index: Int): Component = path?.glyphs?.get(index)?.content ?: lines[index % lines.size]

    // the line of a TEXT model with the point color applied to its glyphs when the target is TEXT
    fun content(display: DisplayOptions, index: Int, tinted: Boolean, tint: Int): Component {
        val line = line(index)
        return if (tinted && display.colorTarget == DisplayOptions.ColorTarget.TEXT) recolor(line, TextColor.color(tint and RGB_MASK)) else line
    }

    companion object {
        private val MINI_MESSAGE = MiniMessage.miniMessage()
        private const val RGB_MASK = 0xFFFFFF
        private const val OPAQUE_ALPHA = 255

        // reuses the parsed lines while the text of the look is unchanged
        fun of(previous: TextLines?, display: DisplayOptions): TextLines =
            previous?.takeIf { it.layout == display.layout && it.source == display.text } ?: TextLines(display.text, display.layout)

        // every node gets the color, so fragments with their own <red> or <gradient> are tinted too.
        // Content, nesting, decorations, font and events stay as they are
        fun recolor(component: Component, color: TextColor): Component {
            val tinted = component.color(color)
            val children = component.children()
            return if (children.isEmpty()) tinted else tinted.children(children.map { recolor(it, color) })
        }

        // RGB of the point with the alpha of display.background, opaque when no background is configured
        fun background(display: DisplayOptions, tint: Int): Int =
            ((display.textBackground?.alpha ?: OPAQUE_ALPHA) shl 24) or (tint and RGB_MASK)

        fun tintsBackground(display: DisplayOptions): Boolean =
            display.type == DisplayOptions.Type.TEXT && display.colorTarget == DisplayOptions.ColorTarget.BACKGROUND

        fun tintsText(display: DisplayOptions): Boolean =
            display.type == DisplayOptions.Type.TEXT && display.colorTarget == DisplayOptions.ColorTarget.TEXT
    }
}