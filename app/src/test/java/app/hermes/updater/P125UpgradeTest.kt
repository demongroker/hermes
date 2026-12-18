package app.hermes.updater

import app.hermes.updater.ui.CatalogCopy
import app.hermes.updater.ui.Tone
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * P-125 — the 0.2.0 upgrade: explicit per-app state lines, pre-download verification,
 * pin/version pins, Open after install, self-update wording and the persistent header.
 */
class P125UpgradeTest {

  private val sha = "57c098815fbabd0982e6e26c2b0d8668bfa1f70a4b5c1ca1832651d43a3746ec"
  private val pin = "241d8ec55894b9b9c2f6ea4e088dae8c4b8220249090d610b63d01029d1bb03c"

  // ---- item 1: per-app state line ------------------------------------------------------

  @Test
  fun everyCardHasAnExplicitStateIncludingUpToDateAndWaitingOnInstall() {
    val upToDate = CatalogCopy.status(
      pinned = true, installed = "0.2.0", latest = "0.2.0",
      failed = false, available = false, state = FlowState.Idle,
    )
    assertEquals("Up to date", upToDate.text)
    assertEquals(Tone.GOOD, upToDate.tone)

    val waiting = CatalogCopy.status(
      pinned = true, installed = "0.1.33", latest = "0.2.0",
      failed = false, available = true, state = FlowState.WaitingForInstall,
    )
    assertEquals("Waiting on install", waiting.text)
    assertEquals(Tone.BUSY, waiting.tone)
    assertTrue(CatalogCopy.isRunning(FlowState.WaitingForInstall))
  }

  @Test
  fun failureReasonsReachTheCard() {
    assertEquals(
      Refusal.HASH_MISMATCH.message(),
      CatalogCopy.status(
        pinned = true, installed = "1.0.0", latest = "1.0.1", failed = false,
        available = true, state = FlowState.Blocked(Refusal.HASH_MISMATCH.message()),
      ).text,
    )
    assertTrue(Refusal.HASH_MISMATCH.message().contains("Checksum mismatch"))
    assertTrue(Refusal.CERT_MISMATCH.message().contains("certificate"))
    assertTrue(Refusal.VERSION_PIN.message().contains("Version pinned"))
    val checkFailed = CatalogCopy.status(
      pinned = true, installed = "1.0.0", latest = null, failed = true,
      available = false, state = FlowState.Idle, checkError = "GitHub replied HTTP 502",
    )
    assertEquals("Release check failed — GitHub replied HTTP 502", checkFailed.text)
    assertEquals(Tone.BAD, checkFailed.tone)
  }

  @Test
  fun justInstalledCardSaysInstalledAndOffersOpen() {
    val s = CatalogCopy.status(
      pinned = true, installed = "0.2.0", latest = "0.2.0", failed = false,
      available = false, state = FlowState.Idle, justInstalled = true,
    )
    assertEquals("Installed — tap Open", s.text)
    assertEquals(Tone.GOOD, s.tone)
    assertEquals(
      "Open",
      CatalogCopy.action(false, true, "0.2.0", "0.2.0", false, false, justInstalled = true),
    )
  }

  @Test
  fun hermesCardGetsItsOwnSelfUpdateOpenLabel() {
    assertEquals(
      "Open Hermes",
      CatalogCopy.action(
        false, true, "0.2.0", "0.2.0", false, false,
        justInstalled = true, selfUpdate = true,
      ),
    )
    assertNull(CatalogCopy.action(false, true, "0.2.0", "0.2.0", false, false))
  }

  // ---- item 6: persistent header --------------------------------------------------------

  @Test
  fun headerOverallStateCoversCheckingBusyAvailableAndClean() {
    assertEquals("Checking…", CatalogCopy.overall(0, checking = true, busy = false).text)
    assertEquals("Busy — updating", CatalogCopy.overall(2, checking = false, busy = true).text)
    assertEquals("1 update available", CatalogCopy.overall(1, checking = false, busy = false).text)
    assertEquals("3 updates available", CatalogCopy.overall(3, checking = false, busy = false).text)
    val clean = CatalogCopy.overall(0, checking = false, busy = false)
    assertEquals("Up to date", clean.text)
    assertEquals(Tone.GOOD, clean.tone)
  }

  // ---- item 2: verification before download ---------------------------------------------

  @Test
  fun preflightRefusesBeforeAnyByteIsFetched() {
    assertEquals(
      GateResult.Blocked(Refusal.NO_PIN),
      Preflight.check(emptyList(), true, sha, 5_000_000),
    )
    assertEquals(
      GateResult.Blocked(Refusal.HASH_MISSING),
      Preflight.check(listOf(pin), false, sha, 5_000_000),
    )
    assertEquals(
      GateResult.Blocked(Refusal.HASH_MISSING),
      Preflight.check(listOf(pin), true, null, 5_000_000),
    )
    assertEquals(
      GateResult.Blocked(Refusal.HASH_MISSING),
      Preflight.check(listOf(pin), true, "abcd", 5_000_000),
    )
    assertEquals(
      GateResult.Blocked(Refusal.TRUNCATED),
      Preflight.check(listOf(pin), true, sha, 1024),
    )
    assertEquals(
      GateResult.Allowed,
      Preflight.check(listOf(pin), true, sha, 5_000_000),
    )
  }

  @Test
  fun versionPinIsEnforcedInPreflight() {
    assertEquals(
      GateResult.Blocked(Refusal.VERSION_PIN),
      Preflight.check(listOf(pin), true, sha, 5_000_000, versionPin = "0.1.33", releaseVersion = "0.2.0"),
    )
    assertEquals(
      GateResult.Allowed,
      Preflight.check(listOf(pin), true, sha, 5_000_000, versionPin = "0.2.0", releaseVersion = "0.2.0"),
    )
  }

  @Test
  fun sourceChecksTheReleaseBeforeDownloading() {
    val root = File(System.getProperty("user.dir")).parentFile
    val flow = File(root, "app/src/main/java/app/hermes/updater/UpdateFlow.kt").readText()
    val pre = flow.indexOf("Preflight.check(")
    val download = flow.indexOf("client.download(")
    assertTrue("preflight must exist", pre >= 0)
    assertTrue("preflight must run before client.download", pre in 0 until download)
  }

  // ---- item 3: pin allow-list and version pin -------------------------------------------

  @Test
  fun pinRulesValidateNormaliseAndExtendTheAllowList() {
    assertTrue(PinRules.isValidPin(pin))
    assertTrue(PinRules.isValidPin("SHA256:${pin.uppercase()}"))
    assertFalse(PinRules.isValidPin("not-a-pin"))
    assertFalse(PinRules.isValidPin(""))
    assertEquals(listOf(pin), PinRules.effectivePins(emptyList(), listOf(pin, pin)))
    assertEquals(listOf(pin), PinRules.effectivePins(listOf(pin), emptyList()))
  }

  @Test
  fun versionPinNarrowsWhatThePlannerOffers() {
    assertTrue(PinRules.versionAllowed(null, "0.2.0"))
    assertTrue(PinRules.versionAllowed("v0.2.0", "0.2.0"))
    assertFalse(PinRules.versionAllowed("0.1.33", "0.2.0"))
    assertFalse(PinRules.versionAllowed("0.2.0", null))

    val app = CatalogApp(
      id = "hermes", displayName = "Hermes", packageName = "app.hermes.updater",
      repo = "demongroker/hermes", assetPrefix = "hermes-", certPins = listOf(pin),
    )
    fun row(latest: String?, versionPin: String?) = UpdateRow(
      app = app, installed = "0.1.33", latest = latest, available = true,
      pinned = true, versionPin = versionPin,
    )
    assertTrue(UpdatePlanner.isUpdate(row("0.2.0", null)))
    assertTrue(UpdatePlanner.isUpdate(row("0.2.0", "0.2.0")))
    assertFalse(UpdatePlanner.isUpdate(row("0.2.0", "0.1.33")))
    assertFalse(UpdatePlanner.isUpdate(row("0.2.0", "0.3.0")))
  }
}
