package app.hermes.updater.ui

/** Pure, testable copy for the 0.2.1 chrome (header, chips, sheets). */
object UiCopy {

  /** One header line: "All up to date · checked 12:14" when clean, else the overall state. */
  fun headerLine(overall: StatusLine, lastChecked: String?): String =
    if (overall.tone == Tone.GOOD) {
      if (lastChecked == null) "All up to date" else "All up to date · checked $lastChecked"
    } else overall.text

  /** Short status-chip label for a card. Keeps failure text intact. */
  fun chipLabel(line: StatusLine, checking: Boolean): String = when {
    checking && line.tone == Tone.NEUTRAL -> "Checking…"
    line.tone == Tone.GOOD -> "Up to date"
    line.tone == Tone.BAD -> line.text
    line.tone == Tone.WARN -> line.text
    line.tone == Tone.BUSY ->
      if (line.text.startsWith("Downloading")) "Downloading" else "Working…"
    else -> "Checking…"
  }

  /** While downloading the action pill becomes "42% · Cancel" (or "… · Cancel"). */
  fun downloadAction(percent: Int?): String =
    "${percent?.let { "$it%" } ?: "…"} · Cancel"

  /** Network chip shown under the header. Null = no active network, treated as metered. */
  fun networkChip(unmetered: Boolean?): String =
    if (unmetered == true) "Wi-Fi" else "Metered — asks first"

  fun formatSize(bytes: Long): String = when {
    bytes <= 0L -> "size unknown"
    bytes >= 1024L * 1024L -> String.format("%.1f MB", bytes / (1024.0 * 1024.0))
    bytes >= 1024L -> String.format("%.1f KB", bytes / 1024.0)
    else -> "$bytes B"
  }

  fun releaseDate(publishedAt: String?): String =
    publishedAt?.takeIf { it.length >= 10 }?.substring(0, 10) ?: "unknown"

  fun pinPrefix(pin: String): String = pin.take(8)
}
