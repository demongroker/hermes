package app.hermes.updater

import android.content.Context

/**
 * Owner-managed additions to the signing pins, plus an optional exact-version pin per app.
 *
 * The catalog pins in [AppCatalog] are never removed — this only adds pins to the allow-list,
 * and a version pin only narrows what may install. Everything stays fail-closed: an app with
 * no catalog pin and no extra pin still refuses to install.
 */
object PinStore {

  private const val PREFS = "hermes_pins"
  private const val KEY_EXTRA = "extra_pins_"
  private const val KEY_VERSION = "version_pin_"

  private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

  fun extraPins(ctx: Context, appId: String): List<String> =
    (prefs(ctx).getString(KEY_EXTRA + appId, "") ?: "")
      .split('\n')
      .map { PinRules.normalisePin(it) }
      .filter { it.isNotEmpty() }

  /** Adds a 64-hex pin; returns false when the value is not a SHA-256 hex digest. */
  fun addPin(ctx: Context, appId: String, pin: String): Boolean {
    val norm = PinRules.normalisePin(pin)
    if (!PinRules.isValidPin(norm)) return false
    val current = extraPins(ctx, appId).toMutableList()
    if (norm !in current) current.add(norm)
    prefs(ctx).edit().putString(KEY_EXTRA + appId, current.joinToString("\n")).apply()
    return true
  }

  fun removePin(ctx: Context, appId: String, pin: String) {
    val norm = PinRules.normalisePin(pin)
    val current = extraPins(ctx, appId).filterNot { it == norm }
    prefs(ctx).edit().putString(KEY_EXTRA + appId, current.joinToString("\n")).apply()
  }

  /** Exact-version pin, or null when every version is allowed. */
  fun versionPin(ctx: Context, appId: String): String? =
    prefs(ctx).getString(KEY_VERSION + appId, "")?.trim()?.takeIf { it.isNotEmpty() }

  /** Blank/empty clears the pin. */
  fun setVersionPin(ctx: Context, appId: String, version: String?) {
    val v = version?.trim()?.removePrefix("v")?.takeIf { it.isNotEmpty() }
    val ed = prefs(ctx).edit()
    if (v == null) ed.remove(KEY_VERSION + appId) else ed.putString(KEY_VERSION + appId, v)
    ed.apply()
  }
}
