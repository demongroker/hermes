package app.hermes.updater

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Bundle
import android.text.format.DateFormat
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExitToApp
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import androidx.core.view.WindowCompat
import app.hermes.updater.ui.CatalogCopy
import app.hermes.updater.ui.HermesTheme
import app.hermes.updater.ui.LocalHermesTones
import app.hermes.updater.ui.Tone
import app.hermes.updater.ui.UiCopy
import app.hermes.updater.ui.hermesCardBorder
import java.util.Date
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {

  /** Bumped in [onResume] so returning from the installer refreshes every card. */
  private val resumeTick = mutableStateOf(0)

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    // Android 13+ gates notifications behind a runtime permission; ask once at startup.
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
      checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
    ) {
      requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
    }
    val installer = ApkInstaller(this)
    val sharer = ApkSharer(this)
    val client = GitHubClient(tokenProvider = { TokenStore(this).token() })
    val flow = UpdateFlow(this, client, installer)
    UpdateWorker.schedule(this)

    setContent {
      HermesTheme {
        // Material's light theme keeps white status-bar icons otherwise: force dark icons
        // on light surfaces and white icons in dark mode, reacting to theme changes.
        val dark = isSystemInDarkTheme()
        val view = LocalView.current
        SideEffect {
          val window = (view.context as? android.app.Activity)?.window ?: return@SideEffect
          WindowCompat.getInsetsController(window, view).apply {
            isAppearanceLightStatusBars = !dark
            isAppearanceLightNavigationBars = !dark
          }
        }
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
          AppList(installer = installer, sharer = sharer, client = client, flow = flow)
        }
      }
    }
  }

  override fun onResume() {
    super.onResume()
    // Coming back from the system installer must refresh the cards immediately, not on the
    // next 24 h check: this is what clears "Opening the system installer…".
    resumeTick.value++
  }

  @OptIn(ExperimentalMaterial3Api::class)
  @Composable
  private fun AppList(
    installer: ApkInstaller,
    sharer: ApkSharer,
    client: GitHubClient,
    flow: UpdateFlow,
  ) {
    var rows by remember { mutableStateOf<List<UpdateRow>>(emptyList()) }
    var status by remember { mutableStateOf("Checking… (0/${AppCatalog.apps.size})") }
    var lastChecked by remember { mutableStateOf<String?>(null) }
    var checking by remember { mutableStateOf(true) }
    var refreshKey by remember { mutableStateOf(0) }
    var showSettings by remember { mutableStateOf(false) }
    var detailId by remember { mutableStateOf<String?>(null) }
    var unmetered by remember { mutableStateOf(isUnmetered(this)) }
    val releaseInfo = remember { mutableStateMapOf<String, LatestRelease>() }
    val flowStates = remember { mutableStateMapOf<String, FlowState>() }
    // Worker progress: survives the Activity, so a download that started earlier
    // (or that finished while the app was backgrounded) still shows here.
    val downloadStates by DownloadWorker.states.collectAsState()
    // Apps whose install just succeeded in this session: their card offers Open straight away.
    val freshInstalled = remember { mutableStateMapOf<String, Boolean>() }
    LaunchedEffect(downloadStates) {
      downloadStates.forEach { (id, st) ->
        if (st is FlowState.Installed) freshInstalled[id] = true
      }
    }
    var confirmRow by remember { mutableStateOf<UpdateRow?>(null) }
    var confirmBatch by remember { mutableStateOf<List<UpdateRow>?>(null) }
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val timeFormat = remember { DateFormat.getTimeFormat(this) }
    var notifyEnabled by remember { mutableStateOf(NotifyPrefs.enabled(this)) }

    // Installer verdicts (success / cancelled / failed / timeout) live outside Compose state,
    // so the card can never keep showing a stale "Working…".
    val installPhases by InstallCoordinator.phases.collectAsState()

    LaunchedEffect(resumeTick.value) {
      if (resumeTick.value > 0) refreshKey++
    }

    fun toastOrSnack(message: String, action: String? = null, onAction: (() -> Unit)? = null) {
      scope.launch {
        val result = snackbar.showSnackbar(message, actionLabel = action, withDismissAction = action == null)
        if (result == SnackbarResult.ActionPerformed) onAction?.invoke()
      }
    }

    LaunchedEffect(refreshKey) {
      checking = true
      status = "Checking… (0/${AppCatalog.apps.size})"
      unmetered = isUnmetered(this@MainActivity)
      // Render the list IMMEDIATELY from local package info — never a blank screen while
      // the network calls run. Each app's "latest" fills in as its own call returns.
      rows = withContext(Dispatchers.IO) {
        AppCatalog.apps.map { app ->
          UpdateRow(
            app = app,
            installed = installer.installedInfo(app.packageName)?.versionName
              ?: CatalogCopy.NOT_INSTALLED,
            latest = null,
            available = false,
            pinned = PinRules.effectivePins(
              app.certPins,
              PinStore.extraPins(this@MainActivity, app.id),
            ).isNotEmpty(),
            versionPin = PinStore.versionPin(this@MainActivity, app.id),
          )
        }
      }
      try {
        var done = 0
        coroutineScope {
          AppCatalog.apps.forEach { app ->
            launch {
              val result = withContext(Dispatchers.IO) { CheckRetry.latestRelease(client, app) }
              val ok = result as? ReleaseResult.Ok
              val latest = ok?.release?.tag?.removePrefix("v")
              val error = if (latest == null) result.message else null
              if (ok != null) releaseInfo[app.id] = ok.release
              rows = rows.map { r ->
                if (r.app.id != app.id) r
                else {
                  // The card's "update available" flag and the batch decision are the SAME
                  // function — the header count and the enqueue list cannot drift apart.
                  val checked = r.copy(latest = latest, failed = latest == null, checkError = error)
                  checked.copy(available = UpdatePlanner.isUpdate(checked))
                }
              }
              if (latest == null) {
                // A failed check must never leave the row stuck on "Working…".
                flowStates.remove(app.id)
                DownloadWorker.clear(app.id)
              }
              done++
              status = if (done == AppCatalog.apps.size) "Checked ${AppCatalog.apps.size} apps"
              else "Checking… ($done/${AppCatalog.apps.size})"
            }
          }
        }
        // On install success or app resume, re-read installed versions (done above) and
        // clear any stale installer/progress state for cards that are now settled.
        rows.filter { UpdateCardSync.isSettled(it.installed, it.latest) }.forEach { row ->
          // A fresh install keeps its Installed state so the card can offer Open immediately.
          if (downloadStates[row.app.id] !is FlowState.Installed) {
            flowStates.remove(row.app.id)
            DownloadWorker.clear(row.app.id)
          }
          InstallCoordinator.clear(row.app.packageName)
        }
        lastChecked = timeFormat.format(Date())
      } finally { checking = false }
    }

    // Pure: the same list feeds the header count and the batch enqueue call.
    val pending = UpdatePlanner.pending(rows)
    val runningAny = rows.any { row ->
      CatalogCopy.isRunning(downloadStates[row.app.id] ?: flowStates[row.app.id] ?: FlowState.Idle)
    }
    val overall = CatalogCopy.overall(pending.size, checking, runningAny)

    fun startFlow(row: UpdateRow) {
      // Hand the download to WorkManager: a coroutine in this scope dies when the Activity
      // stops, which is exactly why switching apps killed the Vela update at 3% with no
      // notification. The worker runs in the background and posts a progress notification.
      DownloadWorker.enqueue(applicationContext, row.app.packageName)
    }

    fun startBatch(batch: List<UpdateRow>) {
      // One worker per app, each under its own unique name — parallel downloads, single-flight
      // per app. flowStates gives immediate feedback before the workers publish their own state.
      DownloadWorker.enqueueAll(applicationContext, batch.map { it.app.packageName })
    }

    fun openApp(row: UpdateRow) {
      val intent = DownloadWorker.launchIntent(this, row.app.packageName) ?: return
      runCatching { startActivity(intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }

    fun onShareTap(row: UpdateRow) {
      // Copying a tens-of-MB APK must not run on the main thread; the chooser is started from
      // inside [ApkSharer.share] once the copy is done.
      scope.launch {
        val error = withContext(Dispatchers.IO) { sharer.share(row.app) }
        if (error != null) {
          toastOrSnack(error, action = "Retry") { onShareTap(row) }
        }
      }
    }

    fun onCancelTap(row: UpdateRow) {
      DownloadWorker.cancel(applicationContext, row.app.packageName)
      toastOrSnack("Download cancelled", action = "Retry") { startFlow(row) }
    }

    fun onUpdateTap(row: UpdateRow) {
      val nowUnmetered = isUnmetered(this)
      unmetered = nowUnmetered
      if (NetworkPolicy.decide(nowUnmetered) == NetworkDecision.ASK_FIRST) {
        confirmRow = row
      } else {
        startFlow(row)
      }
    }

    fun onUpdateAllTap(batch: List<UpdateRow>) {
      // One confirmation for the whole batch, not one per app.
      val nowUnmetered = isUnmetered(this)
      unmetered = nowUnmetered
      if (NetworkPolicy.decide(nowUnmetered) == NetworkDecision.ASK_FIRST) {
        confirmBatch = batch
      } else {
        startBatch(batch)
      }
    }

    confirmBatch?.let { batch ->
      AlertDialog(
        onDismissRequest = { confirmBatch = null },
        title = { Text("Metered connection") },
        text = {
          Text(
            "You are on mobile data. Download ${batch.size} update(s) " +
              "(${batch.joinToString { it.app.displayName }}) now? Hermes verifies the " +
              "checksum and the signing certificate of every APK before anything is installed.",
          )
        },
        confirmButton = {
          TextButton(onClick = { confirmBatch = null; startBatch(batch) }) { Text("Download") }
        },
        dismissButton = {
          TextButton(onClick = { confirmBatch = null }) { Text("Not now") }
        },
      )
    }

    confirmRow?.let { row ->
      AlertDialog(
        onDismissRequest = { confirmRow = null },
        title = { Text("Metered connection") },
        text = {
          Text(
            "You are on mobile data. Download ${row.app.displayName} " +
              "${row.latest ?: ""} now? Hermes verifies the checksum and the signing " +
              "certificate before anything is installed.",
          )
        },
        confirmButton = {
          TextButton(onClick = { confirmRow = null; startFlow(row) }) { Text("Download") }
        },
        dismissButton = {
          TextButton(onClick = { confirmRow = null }) { Text("Not now") }
        },
      )
    }

    fun rowState(row: UpdateRow): FlowState {
      val base = downloadStates[row.app.id] ?: flowStates[row.app.id] ?: FlowState.Idle
      val installPhase = installPhases[row.app.packageName] ?: InstallPhase.IDLE
      return when {
        UpdateCardSync.isSettled(row.installed, row.latest) && base !is FlowState.Installed ->
          FlowState.Idle
        base is FlowState.Downloading || base is FlowState.Verifying ||
          base is FlowState.WaitingForInstall -> base
        installPhase != InstallPhase.IDLE -> InstallStateMachine.flowState(installPhase)
        base is FlowState.Installed -> FlowState.Idle
        else -> base
      }
    }

    Scaffold(
      snackbarHost = { SnackbarHost(snackbar) },
      containerColor = MaterialTheme.colorScheme.background,
    ) { pad ->
      Column(
        Modifier
          .fillMaxSize()
          .safeDrawingPadding()
          .padding(pad)
          .padding(horizontal = 16.dp, vertical = 8.dp),
      ) {
        // One top bar: identity + single status line + network chip on the left, the batch
        // control, refresh and overflow on the right.
        Row(
          Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.SpaceBetween,
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Column(Modifier.weight(1f)) {
            Text(
              "Hermes",
              style = MaterialTheme.typography.headlineSmall,
              color = MaterialTheme.colorScheme.primary,
            )
            Text(
              UiCopy.headerLine(overall, lastChecked),
              style = MaterialTheme.typography.bodySmall,
              color = LocalHermesTones.current.muted,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
            )
            Text(
              UiCopy.networkChip(unmetered),
              style = MaterialTheme.typography.labelSmall,
              color = if (unmetered == true) LocalHermesTones.current.success
              else LocalHermesTones.current.warning,
              modifier = Modifier.padding(top = 2.dp),
            )
          }
          Row(verticalAlignment = Alignment.CenterVertically) {
            if (pending.isNotEmpty() && !checking) {
              Button(
                onClick = { onUpdateAllTap(pending) },
                enabled = !runningAny,
                modifier = Modifier.height(44.dp),
                shape = MaterialTheme.shapes.small,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
              ) {
                Text(
                  if (runningAny) "Updating ${pending.size}…" else "Update all (${pending.size})",
                  style = MaterialTheme.typography.labelMedium,
                )
              }
            } else if (!checking) {
              Surface(
                shape = RoundedCornerShape(50),
                color = LocalHermesTones.current.success.copy(alpha = 0.14f),
                border = androidx.compose.foundation.BorderStroke(
                  1.dp, LocalHermesTones.current.success.copy(alpha = 0.5f),
                ),
              ) {
                Text(
                  "Up to date",
                  style = MaterialTheme.typography.labelSmall,
                  color = LocalHermesTones.current.success,
                  modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                )
              }
            }
            IconButton(
              onClick = { freshInstalled.clear(); refreshKey++ },
              enabled = !checking,
              modifier = Modifier.size(52.dp),
            ) {
              Icon(
                Icons.Filled.Refresh,
                contentDescription = "Check now",
                tint = if (checking) LocalHermesTones.current.muted
                else MaterialTheme.colorScheme.onSurface,
              )
            }
            IconButton(
              onClick = { showSettings = true },
              modifier = Modifier.size(52.dp),
            ) {
              Icon(
                Icons.Filled.MoreVert,
                contentDescription = "Settings",
                tint = MaterialTheme.colorScheme.onSurface,
              )
            }
          }
        }
        if (!checking && status.startsWith("Checking")) {
          // status is only a progress counter; the header carries the single status line.
        }

        PullToRefreshBox(
          isRefreshing = checking,
          onRefresh = { freshInstalled.clear(); refreshKey++ },
          modifier = Modifier.fillMaxSize().padding(top = 8.dp),
        ) {
          LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(bottom = 24.dp),
          ) {
            items(rows, key = { it.app.id }) { row ->
              val state = rowState(row)
              val running = CatalogCopy.isRunning(state)
              val justInstalled = freshInstalled[row.app.id] == true || state is FlowState.Installed
              val line = CatalogCopy.status(
                pinned = row.pinned,
                installed = row.installed,
                latest = row.latest,
                failed = row.failed,
                available = row.available,
                state = state,
                checkError = row.checkError,
                justInstalled = justInstalled,
              )
              val action = CatalogCopy.action(
                running = running,
                pinned = row.pinned,
                installed = row.installed,
                latest = row.latest,
                failed = row.failed,
                available = row.available,
                justInstalled = justInstalled,
                selfUpdate = row.app.packageName == packageName,
              )
              val pct = CatalogCopy.progressPercent(state)
              val downloading = state is FlowState.Downloading
              val tones = LocalHermesTones.current
              val toneColor: Color = when (line.tone) {
                Tone.GOOD -> tones.success
                Tone.WARN -> tones.warning
                Tone.BAD -> tones.danger
                Tone.BUSY -> MaterialTheme.colorScheme.primary
                Tone.NEUTRAL -> tones.muted
              }
              val chipText = UiCopy.chipLabel(line, checking)

              Card(
                Modifier
                  .fillMaxWidth()
                  .padding(vertical = 5.dp)
                  .clickable { detailId = row.app.id },
                shape = MaterialTheme.shapes.medium,
                colors = CardDefaults.cardColors(
                  containerColor = MaterialTheme.colorScheme.surfaceVariant,
                ),
                border = hermesCardBorder,
              ) {
                Column(Modifier.padding(12.dp)) {
                  Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                  ) {
                    AppIconChip(packageName = row.app.packageName, name = row.app.displayName)
                    Column(Modifier.weight(1f)) {
                      Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                      ) {
                        Text(
                          row.app.displayName,
                          style = MaterialTheme.typography.titleSmall,
                          color = MaterialTheme.colorScheme.onSurface,
                          maxLines = 1,
                          overflow = TextOverflow.Ellipsis,
                          modifier = Modifier.weight(1f, fill = false),
                        )
                        Spacer(Modifier.width(6.dp))
                        StatusChip(chipText, toneColor, line.tone == Tone.BAD)
                      }
                      Spacer(Modifier.height(4.dp))
                      if (checking && row.latest == null && !row.failed) {
                        VersionSkeleton()
                      } else {
                        Text(
                          "${CatalogCopy.installedLabel(row.installed)} · " +
                            CatalogCopy.latestLabel(row.latest, row.failed),
                          style = MaterialTheme.typography.bodySmall,
                          color = tones.muted,
                          maxLines = 1,
                          overflow = TextOverflow.Ellipsis,
                        )
                      }
                    }
                    if (downloading) {
                      TextButton(
                        onClick = { onCancelTap(row) },
                        modifier = Modifier.height(44.dp),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                      ) {
                        Text(
                          UiCopy.downloadAction(pct),
                          style = MaterialTheme.typography.labelSmall,
                          maxLines = 1,
                        )
                      }
                    } else if (action != null) {
                      Button(
                        onClick = {
                          if (action == "Open" || action == "Open Hermes") openApp(row)
                          else onUpdateTap(row)
                        },
                        enabled = !running && !flow.isBusy,
                        modifier = Modifier.height(44.dp),
                        shape = MaterialTheme.shapes.small,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                      ) {
                        Text(action, style = MaterialTheme.typography.labelMedium)
                      }
                    }
                  }
                  if (downloading) {
                    LinearProgressIndicator(
                      progress = { (pct ?: 0) / 100f },
                      modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                    )
                  }
                }
              }
            }
          }
        }
      }
    }

    // Detail bottom sheet: tap a card for versions, size, date, release notes, pin prefix.
    detailId?.let { id ->
      val row = rows.firstOrNull { it.app.id == id }
      if (row != null) {
        val state = rowState(row)
        val release = releaseInfo[row.app.id]
        val line = CatalogCopy.status(
          pinned = row.pinned,
          installed = row.installed,
          latest = row.latest,
          failed = row.failed,
          available = row.available,
          state = state,
          checkError = row.checkError,
          justInstalled = freshInstalled[row.app.id] == true,
        )
        ModalBottomSheet(onDismissRequest = { detailId = null }) {
          Column(
            Modifier
              .fillMaxWidth()
              .verticalScroll(rememberScrollState())
              .padding(horizontal = 20.dp)
              .padding(bottom = 28.dp),
          ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
              AppIconChip(packageName = row.app.packageName, name = row.app.displayName)
              Spacer(Modifier.width(12.dp))
              Column(Modifier.weight(1f)) {
                Text(row.app.displayName, style = MaterialTheme.typography.titleMedium)
                Text(
                  line.text,
                  style = MaterialTheme.typography.bodySmall,
                  color = toneColorFor(line.tone),
                )
              }
            }
            Spacer(Modifier.height(16.dp))
            DetailLine("Installed", CatalogCopy.installedLabel(row.installed))
            DetailLine("Latest", row.latest ?: if (row.failed) "check failed" else "…")
            DetailLine("APK size", UiCopy.formatSize(release?.apk?.sizeBytes ?: 0L))
            DetailLine("Release date", UiCopy.releaseDate(release?.publishedAt))
            val pins = row.app.certPins
            DetailLine(
              "Pin prefix",
              pins.firstOrNull()?.let { UiCopy.pinPrefix(it) + "…" } ?: "unpinned",
            )
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
              if (row.installed != CatalogCopy.NOT_INSTALLED) {
                Button(
                  onClick = { openApp(row); detailId = null },
                  modifier = Modifier.height(48.dp),
                ) {
                  Icon(
                    Icons.Filled.ExitToApp,
                    contentDescription = "Open ${row.app.displayName}",
                    modifier = Modifier.size(18.dp),
                  )
                  Spacer(Modifier.width(6.dp))
                  Text("Open")
                }
              }
              if (row.app.shareable && row.installed != CatalogCopy.NOT_INSTALLED) {
                TextButton(
                  onClick = { onShareTap(row) },
                  modifier = Modifier.height(48.dp),
                ) {
                  Icon(Icons.Filled.Share, null, modifier = Modifier.size(18.dp))
                  Spacer(Modifier.width(6.dp))
                  Text("Share")
                }
              }
            }
            Spacer(Modifier.height(12.dp))
            Text(
              "Release notes",
              style = MaterialTheme.typography.titleSmall,
              color = MaterialTheme.colorScheme.onSurface,
            )
            Spacer(Modifier.height(4.dp))
            Text(
              release?.body?.takeIf { it.isNotBlank() } ?: "No release notes.",
              style = MaterialTheme.typography.bodySmall,
              color = LocalHermesTones.current.muted,
            )
          }
        }
      }
    }

    // Settings sheet: token, notifications, daily check, editable pins, About.
    if (showSettings) {
      ModalBottomSheet(onDismissRequest = { showSettings = false }) {
        var tokenDraft by remember { mutableStateOf("") }
        val store = remember { TokenStore(this@MainActivity) }
        val versionName = remember {
          runCatching {
            this@MainActivity.packageManager
              .getPackageInfo(this@MainActivity.packageName, 0).versionName
          }.getOrNull() ?: "?"
        }
        Column(
          Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp)
            .padding(bottom = 28.dp),
        ) {
          Text("Settings", style = MaterialTheme.typography.titleMedium)
          Spacer(Modifier.height(12.dp))

          Text("GitHub token", style = MaterialTheme.typography.titleSmall)
          Text(
            store.describe() + " — optional, raises the API rate limit; stored encrypted.",
            style = MaterialTheme.typography.bodySmall,
            color = LocalHermesTones.current.muted,
          )
          Spacer(Modifier.height(6.dp))
          OutlinedTextField(
            value = tokenDraft,
            onValueChange = { tokenDraft = it },
            label = { Text("Paste a token to replace") },
            singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            modifier = Modifier.fillMaxWidth(),
          )
          Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            TextButton(onClick = {
              store.setToken(null)
              tokenDraft = ""
              toastOrSnack("Token cleared")
            }) { Text("Clear") }
            TextButton(onClick = {
              store.setToken(tokenDraft)
              tokenDraft = ""
              toastOrSnack(if (store.token() == null) "Token cleared" else "Token saved")
            }) { Text("Save token") }
          }

          Spacer(Modifier.height(8.dp))
          Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
          ) {
            Column(Modifier.weight(1f)) {
              Text("Update notifications", style = MaterialTheme.typography.titleSmall)
              Text(
                "Ready-to-install, result and summary notifications.",
                style = MaterialTheme.typography.bodySmall,
                color = LocalHermesTones.current.muted,
              )
            }
            Switch(
              checked = notifyEnabled,
              onCheckedChange = {
                notifyEnabled = it
                NotifyPrefs.setEnabled(this@MainActivity, it)
              },
            )
          }

          Spacer(Modifier.height(12.dp))
          Text("Daily check", style = MaterialTheme.typography.titleSmall)
          Text(
            "WorkManager checks GitHub once every 24 hours. Last checked: ${lastChecked ?: "not yet"}.",
            style = MaterialTheme.typography.bodySmall,
            color = LocalHermesTones.current.muted,
          )

          Spacer(Modifier.height(16.dp))
          Text("Signing pins", style = MaterialTheme.typography.titleMedium)
          Text(
            "Every install is refused unless the APK carries one of these certificates. " +
              "Prefixes shown only. Add a 64-hex SHA-256 pin to allow another certificate " +
              "for one app, or pin an exact version — blank allows every version.",
            style = MaterialTheme.typography.bodySmall,
            color = LocalHermesTones.current.muted,
          )
          AppCatalog.apps.forEach { app ->
            PinEditor(
              app = app,
              onChanged = { refreshKey++ },
              onMessage = { msg -> toastOrSnack(msg) },
            )
          }

          Spacer(Modifier.height(16.dp))
          Text("About", style = MaterialTheme.typography.titleMedium)
          Text(
            "Hermes $versionName · MIT licence · no accounts, no analytics.",
            style = MaterialTheme.typography.bodySmall,
            color = LocalHermesTones.current.muted,
          )
        }
      }
    }
  }

  @Composable
  private fun toneColorFor(tone: Tone): Color {
    val tones = LocalHermesTones.current
    return when (tone) {
      Tone.GOOD -> tones.success
      Tone.WARN -> tones.warning
      Tone.BAD -> tones.danger
      Tone.BUSY -> MaterialTheme.colorScheme.primary
      Tone.NEUTRAL -> tones.muted
    }
  }

  @Composable
  private fun DetailLine(label: String, value: String) {
    Row(
      Modifier.fillMaxWidth().padding(vertical = 4.dp),
      horizontalArrangement = Arrangement.SpaceBetween,
    ) {
      Text(label, style = MaterialTheme.typography.bodySmall, color = LocalHermesTones.current.muted)
      Text(
        value,
        style = MaterialTheme.typography.bodySmall,
        fontWeight = FontWeight.Medium,
        color = MaterialTheme.colorScheme.onSurface,
      )
    }
  }

  @Composable
  private fun StatusChip(text: String, color: Color, wide: Boolean) {
    Surface(
      shape = RoundedCornerShape(50),
      color = color.copy(alpha = 0.14f),
      border = androidx.compose.foundation.BorderStroke(1.dp, color.copy(alpha = 0.45f)),
      modifier = Modifier.widthIn(max = if (wide) 180.dp else 150.dp),
    ) {
      Text(
        text,
        style = MaterialTheme.typography.labelSmall,
        color = color,
        maxLines = if (wide) 2 else 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
      )
    }
  }

  @Composable
  private fun VersionSkeleton() {
    val transition = rememberInfiniteTransition(label = "skeleton")
    val alpha by transition.animateFloat(
      initialValue = 0.25f,
      targetValue = 0.75f,
      animationSpec = infiniteRepeatable(tween(700), RepeatMode.Reverse),
      label = "skeletonAlpha",
    )
    Box(
      Modifier
        .width(140.dp)
        .height(12.dp)
        .clip(RoundedCornerShape(6.dp))
        .graphicsLayer { this.alpha = alpha }
        .background(LocalHermesTones.current.muted.copy(alpha = 0.35f)),
    )
  }

  @Composable
  private fun AppIconChip(packageName: String, name: String) {
    var bitmap by remember(packageName) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(packageName) {
      bitmap = withContext(Dispatchers.IO) {
        runCatching {
          packageManager.getApplicationIcon(packageName).toBitmap(96, 96).asImageBitmap()
        }.getOrNull()
      }
    }
    val tones = LocalHermesTones.current
    if (bitmap != null) {
      Image(
        bitmap!!,
        contentDescription = null,
        modifier = Modifier.size(44.dp).clip(RoundedCornerShape(10.dp)),
      )
    } else {
      Box(
        Modifier
          .size(44.dp)
          .clip(RoundedCornerShape(10.dp))
          .background(MaterialTheme.colorScheme.primaryContainer),
        contentAlignment = Alignment.Center,
      ) {
        Text(
          name.take(2).uppercase(),
          style = MaterialTheme.typography.titleSmall,
          color = MaterialTheme.colorScheme.onPrimaryContainer,
        )
      }
    }
  }

  /** One app's editable row inside Settings (P-125, moved out of the old Pins dialog). */
  @Composable
  private fun PinEditor(app: CatalogApp, onChanged: () -> Unit, onMessage: (String) -> Unit) {
    val ctx = this@MainActivity
    var pinDraft by remember(app.id) { mutableStateOf("") }
    var verDraft by remember(app.id) { mutableStateOf(PinStore.versionPin(ctx, app.id) ?: "") }
    val tones = LocalHermesTones.current
    val extras = PinStore.extraPins(ctx, app.id)
    val pins = app.certPins + extras
    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
      Text(
        app.displayName,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.onSurface,
      )
      if (pins.isEmpty()) {
        Text(
          "unpinned — installs refused",
          style = MaterialTheme.typography.bodySmall,
          color = tones.danger,
        )
      } else {
        pins.forEach { pin ->
          Text(
            pin.take(8) + "…",
            style = MaterialTheme.typography.bodySmall,
            color = tones.muted,
          )
        }
      }
      Row(verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(
          value = pinDraft,
          onValueChange = { pinDraft = it },
          label = { Text("Add pin (64 hex)") },
          singleLine = true,
          modifier = Modifier.weight(1f),
        )
        TextButton(onClick = {
          if (PinStore.addPin(ctx, app.id, pinDraft)) {
            pinDraft = ""
            onChanged()
          } else {
            onMessage("Pin must be a 64-character SHA-256 hex digest")
          }
        }) { Text("Add") }
      }
      Row(verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(
          value = verDraft,
          onValueChange = { verDraft = it },
          label = { Text("Exact version pin (blank = any)") },
          singleLine = true,
          modifier = Modifier.weight(1f),
        )
        TextButton(onClick = {
          PinStore.setVersionPin(ctx, app.id, verDraft)
          onChanged()
        }) { Text("Pin") }
      }
    }
  }

  /** null = no active network (NetworkPolicy then asks instead of auto-downloading). */
  private fun isUnmetered(context: Context): Boolean? {
    val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
      ?: return null
    val network = cm.activeNetwork ?: return null
    val caps = cm.getNetworkCapabilities(network) ?: return null
    return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
  }
}
