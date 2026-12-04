package app.orchard.tv.apps

import app.orchard.tv.system.SourceKind
import app.orchard.tv.system.TvSource

/**
 * The name an input's picture takes in the owner's icon library (`docs/tile-icons`). An input's id
 * holds ':' and '/', which a file on Windows cannot, and firmware ids change with the board, so the
 * name is made from the kind of plug and its port instead: `source-hdmi1`, `source-dp2`,
 * `source-atv`, `source-dtmb`, `source-av`, `source-usb`. A wrong or missing name is a 404 and the
 * tile keeps its drawn look, as with an app that has no picture there. A picture sent from the
 * phone still wins.
 */
object SourceIcons {
    fun name(source: TvSource): String = when (source.kind) {
        SourceKind.Hdmi -> "source-hdmi" + (port(source) ?: 1)
        SourceKind.DisplayPort -> "source-dp" + (port(source) ?: 1)
        SourceKind.Usb -> "source-usb"
        // The first AV port keeps the plain name; a second one is numbered. Only the label counts
        // here: the hardware id says nothing about the port (this TV's only AV is HW2).
        SourceKind.Av -> "source-av" + (labelPort(source)?.takeIf { it > 1 } ?: "")
        SourceKind.Tuner -> if (isDigital(source)) "source-dtmb" else "source-atv"
        SourceKind.Other -> "source-" + slug(source.id)
    }

    /**
     * The port [source] stands for: the number in its label ("HDMI 2 (eARC)"), else the firmware
     * player's own number (`xiaomi:23` is HDMI 1 — ports count up from 22), else its hardware id.
     */
    private fun port(source: TvSource): Int? {
        labelPort(source)?.let { return it }
        source.id.substringAfterLast(':').toIntOrNull()?.let { if (it in 23..26) return it - 22 }
        source.hardware?.let { return it }
        DIGITS.find(source.id.substringAfterLast('/'))?.value?.toIntOrNull()?.let { return it }
        return null
    }

    /** The port a label names ("HDMI 2 (eARC)"), when it names one at all. */
    private fun labelPort(source: TvSource): Int? =
        DIGITS.find(source.label)?.value?.toIntOrNull()?.takeIf { it in 1..99 }

    /** A tuner is digital when it says so; everything else (ATV, analog) is the aerial one. */
    private fun isDigital(source: TvSource): Boolean {
        val all = (source.label + " " + source.firmwareLabel.orEmpty() + " " + source.id).uppercase()
        return listOf("DTMB", "DTV", "DIGITAL", "数字", "地面").any { it.uppercase() in all }
    }

    private fun slug(id: String): String = id.lowercase()
        .map { if (it.isLetterOrDigit()) it else '-' }
        .joinToString("")
        .replace(Regex("-+"), "-")
        .trim('-')
        .take(40)
        .ifEmpty { "other" }

    private val DIGITS = Regex("[0-9]+")
}
