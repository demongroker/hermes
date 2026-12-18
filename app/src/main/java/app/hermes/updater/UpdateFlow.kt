package app.hermes.updater

import android.content.Context
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/** UI state of one app's update flow. */
sealed interface FlowState {
  data object Idle : FlowState
  data class Downloading(val percent: Int) : FlowState // -1 = unknown total
  data object Verifying : FlowState
  data class Blocked(val message: String) : FlowState
  data object Installing : FlowState
  /** The system installer / confirm dialog is in front of the user — no result yet. */
  data object WaitingForInstall : FlowState
  data class Failed(val message: String) : FlowState

  /** The install succeeded during this session; the card can offer Open immediately. */
  data class Installed(val version: String?) : FlowState

  /**
   * The connection dropped mid-download. The partial file is kept and the worker asks
   * WorkManager to run again, so the transfer resumes instead of starting over.
   */
  data class WaitingForNetwork(val message: String) : FlowState
}

/** Plain-English refusal wording — every gate refusal is explainable. */
fun Refusal.message(): String = when (this) {
  Refusal.NO_PIN -> "No signing pin for this app — install refused."
  Refusal.HASH_MISSING -> "No published checksum — install refused."
  Refusal.HASH_MISMATCH -> "Checksum mismatch — the download is corrupt or was tampered with."
  Refusal.CERT_MISSING -> "The APK carries no readable signing certificate — install refused."
  Refusal.CERT_MISMATCH -> "Signed by an unknown certificate, not the pinned developer — install refused."
  Refusal.INSTALLED_CERT_MISSING -> "Signature does not match the installed app — an update must continue the same app."
  Refusal.TRUNCATED -> "File too small — truncated download, install refused."
  Refusal.VERSION_PIN -> "Version pinned to another release — install refused."
}

/**
 * Download → verify → install, single-flight. Nothing reaches the system installer unless
 * [ApkInstaller.verify] (the full fail-closed gate) returned Allowed. Unverified files are
 * deleted on refusal; the APK lives in the app's cache dir, shared via FileProvider only.
 */
class UpdateFlow(
  private val context: Context,
  private val client: GitHubClient,
  private val installer: ApkInstaller,
) {
  private val busy = AtomicBoolean(false)

  val isBusy: Boolean get() = busy.get()

  /**
   * Runs the whole flow on the calling dispatcher (use IO). [onState] is safe to call from
   * any thread (Compose snapshot state). Returns when the installer intent was fired or the
   * flow was refused/failed.
   *
   * @return true when the flow is **finished** (installed, refused or permanently failed);
   *         false when the network dropped mid-download and the caller should ask WorkManager
   *         to run again — the `.part` file is deliberately kept so the retry resumes.
   */
  suspend fun run(
    app: CatalogApp,
    release: LatestRelease,
    onState: (FlowState) -> Unit,
    shouldStop: () -> Boolean = { false },
    install: suspend (File) -> InstallPhase = { dest ->
      InstallCoordinator.begin(app.packageName)
      if (!installer.install(app.packageName, dest)) {
        InstallCoordinator.apply(app.packageName, InstallEvent.Failed)
        InstallPhase.FAILED
      } else InstallPhase.OPENING
    },
  ): Boolean {
    if (!busy.compareAndSet(false, true)) {
      onState(FlowState.Failed("Another download is already running."))
      return true
    }
    val dir = File(context.cacheDir, "updates").apply { mkdirs() }
    val dest = File(dir, "${app.id}-${release.tag}.apk")
    val part = File(dir, "${dest.name}.part")
    try {
      // Pre-download gate (P-125): everything knowable before a byte moves — pin, checksum
      // asset, minimum size and the optional exact-version pin — must pass first, so a bad
      // release is refused before any data is spent on a metered connection.
      val expected = release.sha256Asset?.let { runCatching { client.fetchText(it.url) }.getOrNull() }
      val preflight = Preflight.check(
        pinnedCerts = PinRules.effectivePins(app.certPins, PinStore.extraPins(context, app.id)),
        hasChecksumAsset = release.sha256Asset != null,
        expectedSha256 = expected,
        apkBytes = release.apk.sizeBytes,
        versionPin = PinStore.versionPin(context, app.id),
        releaseVersion = release.tag.removePrefix("v"),
      )
      if (preflight is GateResult.Blocked) {
        onState(FlowState.Blocked(preflight.reason.message()))
        return true
      }
      onState(FlowState.Downloading(-1))
      val result = client.download(release.apk.url, part, shouldStop) { pct -> onState(FlowState.Downloading(pct)) }
      if (result is DownloadResult.Cancelled) {
        // Keep .part so tapping Update again resumes instead of restarting.
        onState(FlowState.Failed("Download cancelled"))
        return true
      }
      if (result !is DownloadResult.Ok) {
        if (result.transient) {
          // Keep the partial file: the next attempt sends Range: bytes=<done>- and resumes.
          onState(FlowState.WaitingForNetwork(WAITING_MESSAGE))
          return false
        }
        part.delete()
        onState(FlowState.Failed(failureMessage(result)))
        return true
      }
      part.renameTo(dest)
      onState(FlowState.Verifying)
      when (val result = installer.verify(app, dest, expected)) {
        is GateResult.Blocked -> {
          dest.delete()
          onState(FlowState.Blocked(result.reason.message()))
        }
        GateResult.Allowed -> {
          onState(FlowState.Installing)
          // Record the hand-off: from here the installer's own result (or the timeout
          // fallback) decides what the card shows next.
          val phase = install(dest)
          if (phase != InstallPhase.SUCCEEDED) {
            val message = if (!installer.canInstallApps() && phase == InstallPhase.FAILED) {
              "Allow \"install unknown apps\" for Hermes, then try again."
            } else {
              InstallStateMachine.message(phase) ?: "Install failed"
            }
            onState(FlowState.Failed(message))
          }
        }
      }
      return true
    } catch (t: Throwable) {
      // An unexpected throw is treated as a network problem rather than a broken update: the
      // file stays partial and the worker retries. The fail-closed verify/install gate below
      // is untouched, so a retry can never install something unverified.
      onState(FlowState.WaitingForNetwork(WAITING_MESSAGE))
      return false
    } finally {
      busy.set(false)
    }
  }

  private fun failureMessage(result: DownloadResult): String = when (result) {
    is DownloadResult.HttpError -> "Download failed (HTTP ${result.code}) — try again."
    is DownloadResult.Rejected -> "Download refused: ${result.reason}."
    is DownloadResult.Offline -> "Download failed — check the connection and try again."
    DownloadResult.Cancelled -> "Download cancelled."
    DownloadResult.Ok -> "Download failed — check the connection and try again."
  }

  private companion object {
    const val WAITING_MESSAGE = "Connection lost — the download will resume when it is back"
  }
}
