package app.hermes.updater

import app.hermes.updater.ui.StatusLine
import app.hermes.updater.ui.Tone
import app.hermes.updater.ui.UiCopy
import org.junit.Assert.assertEquals
import org.junit.Test

class UiCopyTest {

  @Test
  fun headerLineIsOneLineWithCheckTime() {
    assertEquals(
      "All up to date · checked 12:14",
      UiCopy.headerLine(StatusLine("Up to date", Tone.GOOD), "12:14"),
    )
    assertEquals(
      "All up to date",
      UiCopy.headerLine(StatusLine("Up to date", Tone.GOOD), null),
    )
    assertEquals(
      "2 updates available",
      UiCopy.headerLine(StatusLine("2 updates available", Tone.WARN), "12:14"),
    )
  }

  @Test
  fun chipLabelsStayShortExceptFailures() {
    assertEquals("Checking…", UiCopy.chipLabel(StatusLine("Checking…", Tone.NEUTRAL), true))
    assertEquals("Up to date", UiCopy.chipLabel(StatusLine("Up to date", Tone.GOOD), false))
    assertEquals("Update available", UiCopy.chipLabel(StatusLine("Update available", Tone.WARN), false))
    assertEquals("Downloading", UiCopy.chipLabel(StatusLine("Downloading 42%", Tone.BUSY), false))
    assertEquals("Working…", UiCopy.chipLabel(StatusLine("Verifying checksum and signature…", Tone.BUSY), false))
    assertEquals(
      "No signing pin — installs refused (fail closed)",
      UiCopy.chipLabel(StatusLine("No signing pin — installs refused (fail closed)", Tone.BAD), false),
    )
  }

  @Test
  fun downloadingPillShowsPercentAndCancel() {
    assertEquals("42% · Cancel", UiCopy.downloadAction(42))
    assertEquals("… · Cancel", UiCopy.downloadAction(null))
  }

  @Test
  fun networkChipDistinguishesWifiFromMetered() {
    assertEquals("Wi-Fi", UiCopy.networkChip(true))
    assertEquals("Metered — asks first", UiCopy.networkChip(false))
    assertEquals("Metered — asks first", UiCopy.networkChip(null))
  }

  @Test
  fun sizeAndDateAreHumanReadable() {
    assertEquals("size unknown", UiCopy.formatSize(0))
    assertEquals("1.5 KB", UiCopy.formatSize(1536))
    assertEquals("12.5 MB", UiCopy.formatSize(13_107_200))
    assertEquals("2026-12-18", UiCopy.releaseDate("2026-12-18T14:38:14Z"))
    assertEquals("unknown", UiCopy.releaseDate(null))
    assertEquals("deadbeef", UiCopy.pinPrefix("deadbeefcafebabe"))
  }
}
