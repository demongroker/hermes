package app.hermes.updater

/** Why an install was refused, in words the UI can show. */
enum class Refusal {
  NO_PIN,
  HASH_MISSING,
  HASH_MISMATCH,
  CERT_MISSING,
  CERT_MISMATCH,
  INSTALLED_CERT_MISSING,
  TRUNCATED,
  VERSION_PIN,
}

sealed interface GateResult {
  data object Allowed : GateResult
  data class Blocked(val reason: Refusal) : GateResult
}

/**
 * The install gate. Everything here is pure so the rules can be tested exhaustively; the
 * Android side only reads hashes and certificates and passes them in.
 *
 * Fail closed on every axis:
 *  - no expected hash         -> HASH_MISSING
 *  - hash differs             -> HASH_MISMATCH
 *  - the file is too small    -> TRUNCATED
 *  - no catalog pin           -> NO_PIN
 *  - download carries no cert -> CERT_MISSING
 *  - downloaded cert does not match the pin            -> CERT_MISMATCH
 *  - downloaded cert does not match the installed app  -> INSTALLED_CERT_MISSING
 *
 * An absent package (`installedCerts == null`) is not a mismatch: installing an app for the first
 * time must work. Only a package that is actually present and carries a different (or unreadable)
 * signer is refused.
 */
object UpdateGate {

  /** Anything under this is a truncated download, whatever the hash says. */
  const val MIN_APK_BYTES = 1L * 1024 * 1024

  fun decide(
    expectedSha256: String?,
    actualSha256: String?,
    sizeBytes: Long,
    pinnedCerts: List<String>,
    downloadedCerts: List<String>,
    installedCerts: List<String>?,
  ): GateResult {
    val expected = normalise(expectedSha256)
    if (expected.isEmpty()) return GateResult.Blocked(Refusal.HASH_MISSING)
    if (sizeBytes < MIN_APK_BYTES) return GateResult.Blocked(Refusal.TRUNCATED)
    val actual = normalise(actualSha256)
    if (actual != expected) return GateResult.Blocked(Refusal.HASH_MISMATCH)

    val pins = pinnedCerts.map(::normalise).filter { it.isNotEmpty() }.toSet()
    if (pins.isEmpty()) return GateResult.Blocked(Refusal.NO_PIN)

    val downloaded = downloadedCerts.map(::normalise).filter { it.isNotEmpty() }.toSet()
    if (downloaded.isEmpty()) return GateResult.Blocked(Refusal.CERT_MISSING)
    if (downloaded.none { it in pins }) return GateResult.Blocked(Refusal.CERT_MISMATCH)

    // Null means no such package is installed, so there is nothing to be incompatible with and a
    // fresh install may proceed. A package that IS present must share a signer with the download;
    // a present-but-unreadable (empty) signer list stays fail-closed.
    val installed = installedCerts?.map(::normalise)?.filter { it.isNotEmpty() }?.toSet()
    if (installed != null && downloaded.none { it in installed }) {
      return GateResult.Blocked(Refusal.INSTALLED_CERT_MISSING)
    }

    return GateResult.Allowed
  }

  /** Hashes and digests are compared as lowercase hex, first token only (`sha256sum` output). */
  fun normalise(value: String?): String =
    value?.trim()?.lowercase()?.substringBefore(' ')?.replace(":", "")?.removePrefix("sha256:") ?: ""
}

/**
 * Rules for the owner-managed pin allow-list and the optional exact-version pin.
 * Pure so the fail-closed behaviour can be unit-tested.
 */
object PinRules {

  private val HEX64 = Regex("^[0-9a-f]{64}$")

  fun normalisePin(value: String?): String =
    value?.trim()?.lowercase()?.removePrefix("sha256:")?.replace(":", "") ?: ""

  fun isValidPin(value: String?): Boolean = HEX64.matches(normalisePin(value))

  /** The catalog pins plus any owner-added pins, normalised and de-duplicated. */
  fun effectivePins(catalogPins: List<String>, extras: List<String>): List<String> =
    (catalogPins + extras).map(::normalisePin).filter { it.isNotEmpty() }.distinct()

  /**
   * An exact-version pin admits only that version (leading "v" ignored). No pin = every
   * version is allowed; a pin with no release read yet allows nothing (fail closed).
   */
  fun versionAllowed(versionPin: String?, latest: String?): Boolean {
    val pin = versionPin?.trim()?.removePrefix("v")?.takeIf { it.isNotEmpty() } ?: return true
    val candidate = latest?.trim()?.removePrefix("v") ?: return false
    return candidate == pin
  }
}

/**
 * The pre-download gate: what can be known about a release before a single APK byte is
 * fetched. A refused preflight must stop on a metered connection instead of downloading a
 * release that could never install.
 */
object Preflight {

  fun check(
    pinnedCerts: List<String>,
    hasChecksumAsset: Boolean,
    expectedSha256: String?,
    apkBytes: Long,
    versionPin: String? = null,
    releaseVersion: String? = null,
  ): GateResult {
    if (!PinRules.versionAllowed(versionPin, releaseVersion)) {
      return GateResult.Blocked(Refusal.VERSION_PIN)
    }
    if (pinnedCerts.map { PinRules.normalisePin(it) }.none { it.isNotEmpty() }) {
      return GateResult.Blocked(Refusal.NO_PIN)
    }
    val expected = UpdateGate.normalise(expectedSha256)
    if (!hasChecksumAsset || expected.isEmpty() || expected.length != 64) {
      return GateResult.Blocked(Refusal.HASH_MISSING)
    }
    if (apkBytes < UpdateGate.MIN_APK_BYTES) {
      return GateResult.Blocked(Refusal.TRUNCATED)
    }
    return GateResult.Allowed
  }
}
