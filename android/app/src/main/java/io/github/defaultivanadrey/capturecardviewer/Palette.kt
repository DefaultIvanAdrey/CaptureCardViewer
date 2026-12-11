package io.github.defaultivanadrey.capturecardviewer

enum class Palette(
    val label: String,
    val background: Int,
    val panel: Int,
    val foreground: Int,
    val accent: Int,
) {
    GRUVBOX("Gruvbox", 0xFF1D2021.toInt(), 0xE6282828.toInt(), 0xFFEBDBB2.toInt(), 0xFFFABD2F.toInt()),
    CHARCOAL("Charcoal", 0xFF121212.toInt(), 0xE61E1E1E.toInt(), 0xFFE0E0E0.toInt(), 0xFF9CC3FF.toInt());

    fun next(): Palette = entries[(ordinal + 1) % entries.size]

    companion object {
        fun byName(name: String?): Palette = entries.firstOrNull { it.name == name } ?: GRUVBOX
    }
}
