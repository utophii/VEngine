package com.utophii.effects

import net.kyori.adventure.text.Component
import net.kyori.adventure.text.TextComponent
import net.kyori.adventure.text.format.Style
import net.kyori.adventure.text.format.TextDecoration
import org.bukkit.map.MinecraftFont

// measure a parsed phrase once in font pixels
internal class PathText(line: Component) {
    class Glyph(val content: Component, val center: Double, val advance: Int)

    var width = 0
        private set

    val glyphs: List<Glyph> = buildList {
        fun visit(part: Component, parent: Style) {
            if (size == DisplayEntityPool.MAX_DISPLAYS) return
            val style = parent.merge(part.style())
            val bold = if (style.decoration(TextDecoration.BOLD) == TextDecoration.State.TRUE) 1 else 0
            if (part is TextComponent) {
                for (match in GRAPHEME.findAll(part.content())) {
                    val cluster = match.value
                    if (cluster.isBlank()) {
                        width += SPACE_ADVANCE + bold
                        continue
                    }
                    // the bitmap excludes the one-pixel gap following each glyph
                    val sprite = MinecraftFont.Font.getChar(cluster.first())
                    val advance = (sprite?.let { it.width + 1 } ?: FALLBACK_ADVANCE) + bold
                    add(Glyph(Component.text(cluster, style), width + advance * 0.5, advance))
                    width += advance
                    if (size == DisplayEntityPool.MAX_DISPLAYS) return
                }
            } else {
                // a translation or keybind is resolved on the client
                val advance = FALLBACK_ADVANCE + bold
                add(Glyph(part.children(emptyList()).style(style), width + advance * 0.5, advance))
                width += advance
            }
            for (child in part.children()) visit(child, style)
        }
        visit(line, Style.empty())
    }

    companion object {
        const val BLOCKS_PER_PIXEL = 0.025
        const val LINE_HEIGHT = 10
        private val GRAPHEME = Regex("\\X")
        private const val SPACE_ADVANCE = 4
        private const val FALLBACK_ADVANCE = 6
    }
}