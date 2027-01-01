package app.hermes.updater

import android.content.Context

/** App-level switch for update notifications (Settings sheet). Default: on. */
object NotifyPrefs {
  private const val PREFS = "hermes_settings"
  private const val KEY_NOTIFICATIONS = "notifications_enabled"

  fun enabled(ctx: Context): Boolean =
    ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
      .getBoolean(KEY_NOTIFICATIONS, true)

  fun setEnabled(ctx: Context, enabled: Boolean) {
    ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
      .edit().putBoolean(KEY_NOTIFICATIONS, enabled).apply()
  }
}
