package com.example.ui

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color as AndroidColor
import android.net.Uri
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.PermissionRequest
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.BuildConfig
import com.example.R
import com.example.ads.UnityAdsManager
import com.example.firebase.GoogleAuthHelper
import com.example.firebase.LiveServerConfig
import com.example.firebase.ServerConfigRepository
import com.example.firebase.authStateFlow
import com.example.firebase.findActivity
import com.example.firebase.isAuthorizedAdmin
import com.example.security.SecurityGuard
import com.example.web.LocalAssetInterceptor
import com.example.web.OtaReleaseInfo
import com.example.web.OtaUpdateManager
import com.example.web.OtaUpdateState
import com.google.firebase.Firebase
import com.google.firebase.auth.auth
import kotlinx.coroutines.launch
import org.json.JSONObject

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun GameHostScreen(modifier: Modifier = Modifier) {
  val context = LocalContext.current
  val lifecycleOwner = LocalLifecycleOwner.current
  val coroutineScope = rememberCoroutineScope()

  val currentUser by
    remember { Firebase.auth.authStateFlow() }
      .collectAsStateWithLifecycle(initialValue = Firebase.auth.currentUser)

  val serverConfigRepository = remember(context) { ServerConfigRepository(context) }
  val serverConfig by
    remember(serverConfigRepository) { serverConfigRepository.observeServerConfig() }
      .collectAsStateWithLifecycle(initialValue = LiveServerConfig(serverOnline = true))

  val integrityReport = remember(context) { SecurityGuard.verifyIntegrity(context) }

  var pageLoaded by remember { mutableStateOf(false) }
  var hasLoadError by remember { mutableStateOf(false) }
  var lastBackPressMs by remember { mutableLongStateOf(0L) }
  var isSignInBusy by remember { mutableStateOf(false) }
  var latestGoogleIdToken by remember { mutableStateOf<String?>(null) }
  var otaState by remember { mutableStateOf<OtaUpdateState>(OtaUpdateState.Idle) }
  var pendingOtaRelease by remember { mutableStateOf<OtaReleaseInfo?>(null) }
  var otaDismissedTag by remember { mutableStateOf("") }
  var isOtaInstalling by remember { mutableStateOf(false) }
  var lastOtaCheckMs by remember { mutableLongStateOf(0L) }

  var webViewRef by remember { mutableStateOf<WebView?>(null) }
  var pendingFileCallback by remember { mutableStateOf<ValueCallback<Array<Uri>>?>(null) }
  var pendingAudioPermissionRequest by remember { mutableStateOf<PermissionRequest?>(null) }

  val isAdmin = isAuthorizedAdmin(currentUser)
  val isServerOfflineBlocked = !serverConfig.serverOnline && !isAdmin
  val isUpdateBlocked =
    (serverConfig.updateRequired || serverConfig.minVersionCode > BuildConfig.VERSION_CODE) &&
      !isAdmin

  fun triggerGoogleSignInFromUiOrJs() {
    if (isSignInBusy) return
    coroutineScope.launch {
      isSignInBusy = true
      val outcome = GoogleAuthHelper.onGoogleSignInClicked(context)
      isSignInBusy = false
      if (outcome.idToken != null) {
        latestGoogleIdToken = outcome.idToken
      } else if (outcome.cancelled) {
        Toast.makeText(
            context,
            context.getString(R.string.cloud_sign_in_cancelled),
            Toast.LENGTH_SHORT,
          )
          .show()
        val msgQuoted = JSONObject.quote(context.getString(R.string.cloud_sign_in_cancelled))
        webViewRef?.evaluateJavascript(
          "window.__craftFireNativeSignInError && window.__craftFireNativeSignInError($msgQuoted);",
          null,
        )
      } else if (outcome.errorMessage != null) {
        Toast.makeText(context, outcome.errorMessage, Toast.LENGTH_LONG).show()
        val msgQuoted = JSONObject.quote(outcome.errorMessage)
        webViewRef?.evaluateJavascript(
          "window.__craftFireNativeSignInError && window.__craftFireNativeSignInError($msgQuoted);",
          null,
        )
      }
    }
  }

  LaunchedEffect(Unit) {
    UnityAdsManager.initialize(context.applicationContext)
    if (Firebase.auth.currentUser == null) {
      val outcome = GoogleAuthHelper.attemptAutoSignIn(context)
      if (outcome?.idToken != null) {
        latestGoogleIdToken = outcome.idToken
      }
    }
  }

  LaunchedEffect(pageLoaded, latestGoogleIdToken) {
    val token = latestGoogleIdToken ?: return@LaunchedEffect
    if (pageLoaded) {
      val quoted = JSONObject.quote(token)
      webViewRef?.evaluateJavascript(
        "window.__craftFireSignInGoogleToken && window.__craftFireSignInGoogleToken($quoted);",
        null,
      )
    }
  }

  fun startOtaInstall(release: OtaReleaseInfo) {
    if (isOtaInstalling) return
    isOtaInstalling = true
    pendingOtaRelease = null
    coroutineScope.launch {
      val result =
        OtaUpdateManager.checkAndApplyUpdate(
          context = context,
          targetVersion = release.version,
          bundleUrl = release.bundleUrl,
          expectedSha256 = release.sha256,
          releaseTag = release.tag,
          forceUpdate = true,
        ) { progressState ->
          otaState = progressState
        }

      isOtaInstalling = false
      if (result is OtaUpdateState.Applied) {
        val toastText =
          if (result.tag.isNotBlank()) {
            context.getString(R.string.ota_updated_tag_toast, result.tag)
          } else {
            context.getString(R.string.ota_updated_toast, result.version)
          }
        Toast.makeText(context, toastText, Toast.LENGTH_LONG).show()
        pageLoaded = false
        hasLoadError = false
        webViewRef?.clearCache(true)
        webViewRef?.loadUrl(LocalAssetInterceptor.START_URL)
        otaState = OtaUpdateState.Idle
      } else if (result is OtaUpdateState.Failed) {
        Toast.makeText(context, result.message, Toast.LENGTH_LONG).show()
        pendingOtaRelease = release
        otaState = OtaUpdateState.Available(release)
      }
    }
  }

  fun checkGithubUpdateIfNeeded(force: Boolean = false) {
    if (isOtaInstalling || pendingOtaRelease != null) return
    val now = System.currentTimeMillis()
    if (!force && now - lastOtaCheckMs < 15_000L) return
    lastOtaCheckMs = now
    coroutineScope.launch {
      val latest = OtaUpdateManager.fetchLatestAvailableRelease(context)
      if (latest != null && latest.tag != otaDismissedTag && !isOtaInstalling) {
        pendingOtaRelease = latest
        otaState = OtaUpdateState.Available(latest)
      }
    }
  }

  // Zero-admin automatic update check directly against GitHub Releases on every app start
  LaunchedEffect(Unit) {
    checkGithubUpdateIfNeeded(force = true)
  }

  // Optional Admin Panel override: still surfaces the same one-tap UPDATE button if bumped higher
  LaunchedEffect(serverConfig.otaVersion, serverConfig.otaBundleUrl, serverConfig.otaSha256) {
    val targetVer = serverConfig.otaVersion
    val url =
      serverConfig.otaBundleUrl.trim().ifBlank { SecurityGuard.resolveDefaultOtaUrl() }
    if (targetVer <= 0L || !url.startsWith("https://", ignoreCase = true)) return@LaunchedEffect
    val installedVer = OtaUpdateManager.getInstalledVersion(context)
    val manualTag = "ota-v$targetVer"
    if (targetVer <= installedVer || manualTag == otaDismissedTag || isOtaInstalling) {
      return@LaunchedEffect
    }
    if (pendingOtaRelease == null || targetVer > (pendingOtaRelease?.version ?: 0L)) {
      val info =
        OtaReleaseInfo(
          version = targetVer,
          tag = manualTag,
          bundleUrl = url,
          sha256 = serverConfig.otaSha256.trim().lowercase(),
          sizeBytes = 0L,
          notes = context.getString(R.string.ota_available_subtitle),
        )
      pendingOtaRelease = info
      otaState = OtaUpdateState.Available(info)
    }
  }

  val singleFileLauncher =
    rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
      val result = if (uri != null) arrayOf(uri) else null
      pendingFileCallback?.onReceiveValue(result)
      pendingFileCallback = null
    }

  val multiFileLauncher =
    rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
      val result = if (uris.isNotEmpty()) uris.toTypedArray() else null
      pendingFileCallback?.onReceiveValue(result)
      pendingFileCallback = null
    }

  val micPermissionLauncher =
    rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
      val request = pendingAudioPermissionRequest
      pendingAudioPermissionRequest = null
      if (request != null) {
        if (granted) {
          request.grant(arrayOf(PermissionRequest.RESOURCE_AUDIO_CAPTURE))
        } else {
          request.deny()
        }
      }
    }

  DisposableEffect(lifecycleOwner, webViewRef) {
    val observer = LifecycleEventObserver { _, event ->
      val wv = webViewRef ?: return@LifecycleEventObserver
      when (event) {
        Lifecycle.Event.ON_RESUME -> {
          wv.onResume()
          checkGithubUpdateIfNeeded(force = false)
        }
        Lifecycle.Event.ON_PAUSE -> wv.onPause()
        else -> Unit
      }
    }
    lifecycleOwner.lifecycle.addObserver(observer)
    onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
  }

  DisposableEffect(Unit) {
    onDispose {
      pendingFileCallback?.onReceiveValue(null)
      pendingFileCallback = null
      pendingAudioPermissionRequest?.deny()
      pendingAudioPermissionRequest = null
      webViewRef?.apply {
        stopLoading()
        destroy()
      }
      webViewRef = null
    }
  }

  BackHandler {
    val wv = webViewRef
    if (wv != null && wv.canGoBack()) {
      wv.goBack()
      return@BackHandler
    }
    val now = System.currentTimeMillis()
    if (now - lastBackPressMs < 2000L) {
      (context as? Activity)?.finish()
    } else {
      lastBackPressMs = now
      wv?.evaluateJavascript(
        "window.dispatchEvent(new KeyboardEvent('keydown',{key:'Escape',code:'Escape',bubbles:true}));",
        null,
      )
      Toast.makeText(
          context,
          context.getString(R.string.press_back_again_to_exit),
          Toast.LENGTH_SHORT,
        )
        .show()
    }
  }

  Box(modifier = modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
    AndroidView(
      modifier = Modifier.fillMaxSize().testTag("game_webview"),
      factory = { ctx ->
        WebView.setWebContentsDebuggingEnabled(BuildConfig.DEBUG)
        WebView(ctx).apply {
          layoutParams =
            ViewGroup.LayoutParams(
              ViewGroup.LayoutParams.MATCH_PARENT,
              ViewGroup.LayoutParams.MATCH_PARENT,
            )
          setBackgroundColor(AndroidColor.parseColor("#070E28"))
          setLayerType(View.LAYER_TYPE_HARDWARE, null)
          isFocusable = true
          isFocusableInTouchMode = true
          overScrollMode = View.OVER_SCROLL_NEVER

          val webView = this
          CookieManager.getInstance().apply {
            setAcceptCookie(true)
            setAcceptThirdPartyCookies(webView, true)
          }

          settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            mediaPlaybackRequiresUserGesture = false
            allowFileAccess = false
            allowContentAccess = true
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            useWideViewPort = true
            loadWithOverviewMode = true
            setSupportZoom(false)
            builtInZoomControls = false
            displayZoomControls = false
            javaScriptCanOpenWindowsAutomatically = false
            cacheMode = WebSettings.LOAD_NO_CACHE
          }

          addJavascriptInterface(
            object {
              @JavascriptInterface
              fun requestGoogleSignIn() {
                webView.post { triggerGoogleSignInFromUiOrJs() }
              }

              @JavascriptInterface
              fun signOutGoogle() {
                webView.post {
                  coroutineScope.launch {
                    latestGoogleIdToken = null
                    GoogleAuthHelper.signOut(ctx)
                  }
                }
              }
            },
            "CraftFireNativeAuth",
          )

          addJavascriptInterface(
            object {
              @JavascriptInterface
              fun isRewardedReady(): Boolean = UnityAdsManager.isRewardedReady()

              @JavascriptInterface
              fun showRewardedAd(rewardTarget: String) {
                webView.post {
                  val activity = ctx.findActivity()
                  if (activity == null) {
                    val payload =
                      JSONObject().apply {
                        put("ok", false)
                        put("rewardTarget", rewardTarget)
                        put("error", "Unable to display ad outside active screen.")
                      }
                    webView.evaluateJavascript(
                      "window.__onUnityRewardedAdResult && window.__onUnityRewardedAdResult(${payload});",
                      null,
                    )
                    return@post
                  }

                  UnityAdsManager.showRewardedAd(activity) { outcome ->
                    val uid = Firebase.auth.currentUser?.uid ?: "guest"
                    val sig =
                      if (outcome.completed) {
                        SecurityGuard.signAdRewardProof(
                          context = ctx,
                          uid = uid,
                          rewardTarget = rewardTarget,
                          placementId = outcome.placementId,
                          silver = outcome.silver,
                          gold = outcome.gold,
                        )
                      } else {
                        ""
                      }
                    val payload =
                      JSONObject().apply {
                        put("ok", outcome.completed)
                        put("silver", outcome.silver)
                        put("gold", outcome.gold)
                        put("rewardTarget", rewardTarget)
                        put("placementId", outcome.placementId)
                        put("sig", sig)
                        put("error", outcome.errorMessage ?: "")
                      }
                    webView.evaluateJavascript(
                      "window.__onUnityRewardedAdResult && window.__onUnityRewardedAdResult(${payload});",
                      null,
                    )
                  }
                }
              }
            },
            "CraftFireNativeAds",
          )

          addJavascriptInterface(
            object {
              @JavascriptInterface
              fun signScore(
                uid: String,
                mode: String,
                kills: Int,
                damage: Int,
                placement: Int,
                durationSec: Int,
              ): String {
                return SecurityGuard.signScorePayload(
                    context = ctx,
                    uid = uid,
                    mode = mode,
                    kills = kills,
                    damage = damage,
                    placement = placement,
                    durationSec = durationSec,
                  )
                  .toString()
              }

              @JavascriptInterface
              fun getIntegrityStatus(): String {
                val report = SecurityGuard.verifyIntegrity(ctx)
                return JSONObject()
                  .apply {
                    put("ok", report.ok)
                    put("packageValid", report.packageValid)
                    put("signaturePrefix", report.signatureSha256.take(16))
                    put("reason", report.reason)
                    put("otaVersion", OtaUpdateManager.getInstalledVersion(ctx))
                  }
                  .toString()
              }
            },
            "CraftFireSecurity",
          )

          webViewClient =
            object : WebViewClient() {
              override fun shouldInterceptRequest(
                view: WebView?,
                request: WebResourceRequest?,
              ) =
                request?.url?.let { url ->
                  if (LocalAssetInterceptor.shouldHandle(url)) {
                    LocalAssetInterceptor.intercept(ctx, url)
                  } else {
                    null
                  }
                }

              override fun shouldOverrideUrlLoading(
                view: WebView?,
                request: WebResourceRequest?,
              ): Boolean {
                val url = request?.url ?: return false
                if (LocalAssetInterceptor.shouldHandle(url)) {
                  return false
                }
                val scheme = url.scheme?.lowercase()
                if (scheme == "http" || scheme == "https" || scheme == "mailto") {
                  runCatching {
                    ctx.startActivity(
                      Intent(Intent.ACTION_VIEW, url).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                  }
                }
                return true
              }

              override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                if (!hasLoadError) {
                  pageLoaded = true
                }
              }

              override fun onReceivedError(
                view: WebView?,
                request: WebResourceRequest?,
                error: WebResourceError?,
              ) {
                super.onReceivedError(view, request, error)
                if (request?.isForMainFrame == true) {
                  hasLoadError = true
                  pageLoaded = true
                }
              }
            }

          webChromeClient =
            object : WebChromeClient() {
              override fun onShowFileChooser(
                webView: WebView?,
                filePathCallback: ValueCallback<Array<Uri>>?,
                fileChooserParams: FileChooserParams?,
              ): Boolean {
                pendingFileCallback?.onReceiveValue(null)
                pendingFileCallback = filePathCallback
                val allowMultiple =
                  fileChooserParams?.mode == FileChooserParams.MODE_OPEN_MULTIPLE
                runCatching {
                    if (allowMultiple) {
                      multiFileLauncher.launch(arrayOf("*/*"))
                    } else {
                      singleFileLauncher.launch(arrayOf("*/*"))
                    }
                  }
                  .onFailure {
                    pendingFileCallback?.onReceiveValue(null)
                    pendingFileCallback = null
                  }
                return true
              }

              override fun onPermissionRequest(request: PermissionRequest?) {
                val req = request ?: return
                val wantsAudio =
                  req.resources.contains(PermissionRequest.RESOURCE_AUDIO_CAPTURE)
                if (!wantsAudio) {
                  req.deny()
                  return
                }
                val granted =
                  ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) ==
                    PackageManager.PERMISSION_GRANTED
                if (granted) {
                  req.grant(arrayOf(PermissionRequest.RESOURCE_AUDIO_CAPTURE))
                } else {
                  pendingAudioPermissionRequest?.deny()
                  pendingAudioPermissionRequest = req
                  micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                }
              }
            }

          webViewRef = this
          loadUrl(LocalAssetInterceptor.START_URL)
        }
      },
    )

    val isOtaBusy = otaState is OtaUpdateState.Downloading || otaState is OtaUpdateState.Extracting
    val activePendingRelease = pendingOtaRelease
    val showOtaPrompt = activePendingRelease != null && !isOtaBusy
    AnimatedVisibility(
      visible =
        (!pageLoaded && !hasLoadError) ||
          isOtaBusy ||
          showOtaPrompt ||
          isServerOfflineBlocked ||
          isUpdateBlocked,
      exit = fadeOut(),
      modifier = Modifier.fillMaxSize().testTag("loading_overlay"),
    ) {
      Box(modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        Image(
          painter = painterResource(id = R.drawable.img_loading_classic_2018_1797588125600),
          contentDescription = stringResource(R.string.loading_screen_content_desc),
          contentScale = ContentScale.Crop,
          modifier = Modifier.fillMaxSize(),
        )
        Box(
          modifier =
            Modifier.fillMaxSize()
              .background(
                Brush.verticalGradient(
                  listOf(
                    MaterialTheme.colorScheme.background.copy(alpha = 0.45f),
                    MaterialTheme.colorScheme.background.copy(alpha = 0.08f),
                    MaterialTheme.colorScheme.background.copy(alpha = 0.90f),
                  )
                )
              )
        )

        if (isServerOfflineBlocked || isUpdateBlocked) {
          Surface(
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.94f),
            tonalElevation = 8.dp,
            modifier =
              Modifier.align(Alignment.Center)
                .fillMaxWidth()
                .widthIn(max = 460.dp)
                .padding(24.dp)
                .testTag("server_gate_card"),
          ) {
            Column(
              horizontalAlignment = Alignment.CenterHorizontally,
              verticalArrangement = Arrangement.spacedBy(12.dp),
              modifier = Modifier.padding(24.dp),
            ) {
              Icon(
                imageVector =
                  if (isServerOfflineBlocked) Icons.Filled.CloudOff
                  else Icons.Filled.SystemUpdate,
                contentDescription = null,
                tint =
                  if (isServerOfflineBlocked) MaterialTheme.colorScheme.error
                  else MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(44.dp),
              )
              Text(
                text =
                  if (isServerOfflineBlocked) stringResource(R.string.server_maintenance_title)
                  else stringResource(R.string.apk_update_title),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Black,
                textAlign = TextAlign.Center,
              )
              Text(
                text =
                  if (isServerOfflineBlocked) {
                    serverConfig.maintenanceMessage.ifBlank {
                      stringResource(R.string.server_maintenance_default)
                    }
                  } else {
                    serverConfig.updateNotes.ifBlank {
                      stringResource(R.string.apk_update_default)
                    }
                  },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
              )

              if (isUpdateBlocked && !isServerOfflineBlocked) {
                val url = serverConfig.updateUrl.trim()
                val validUrl =
                  url.startsWith("https://", ignoreCase = true) ||
                    url.startsWith("http://", ignoreCase = true)
                Button(
                  onClick = {
                    if (validUrl) {
                      runCatching {
                        context.startActivity(
                          Intent(Intent.ACTION_VIEW, Uri.parse(url))
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        )
                      }
                    } else {
                      Toast.makeText(
                          context,
                          "Update link not configured yet. Please check again soon.",
                          Toast.LENGTH_SHORT,
                        )
                        .show()
                    }
                  },
                  enabled = validUrl,
                  colors =
                    ButtonDefaults.buttonColors(
                      containerColor = MaterialTheme.colorScheme.primary,
                      contentColor = MaterialTheme.colorScheme.onPrimary,
                    ),
                  modifier = Modifier.height(48.dp).testTag("apk_update_button"),
                ) {
                  Icon(
                    imageVector = Icons.Filled.SystemUpdate,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                  )
                  Spacer(modifier = Modifier.size(8.dp))
                  Text(
                    text =
                      "${stringResource(R.string.apk_update_button)} (${serverConfig.latestVersionName})",
                    fontWeight = FontWeight.Bold,
                  )
                }
              }
              if (currentUser == null) {
                TextButton(
                  onClick = { triggerGoogleSignInFromUiOrJs() },
                  enabled = !isSignInBusy,
                  modifier = Modifier.height(48.dp).testTag("gate_admin_sign_in_button"),
                ) {
                  Text(
                    text = stringResource(R.string.cloud_sign_in_button),
                    style = MaterialTheme.typography.labelLarge,
                  )
                }
              }
            }
          }
        } else if (showOtaPrompt && activePendingRelease != null) {
          val sizeLabel =
            if (activePendingRelease.sizeBytes > 0L) {
              val mb = activePendingRelease.sizeBytes / (1024f * 1024f)
              " · %.1f MB".format(mb)
            } else {
              ""
            }
          Surface(
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.94f),
            tonalElevation = 8.dp,
            modifier =
              Modifier.align(Alignment.Center)
                .fillMaxWidth()
                .widthIn(max = 460.dp)
                .padding(24.dp)
                .testTag("ota_update_prompt_card"),
          ) {
            Column(
              horizontalAlignment = Alignment.CenterHorizontally,
              verticalArrangement = Arrangement.spacedBy(12.dp),
              modifier = Modifier.padding(24.dp),
            ) {
              Icon(
                imageVector = Icons.Filled.SystemUpdate,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(44.dp),
              )
              Text(
                text = stringResource(R.string.ota_available_title),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Black,
                textAlign = TextAlign.Center,
              )
              Text(
                text = "${activePendingRelease.tag}$sizeLabel",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
              )
              Text(
                text =
                  activePendingRelease.notes.ifBlank {
                    stringResource(R.string.ota_available_subtitle)
                  },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
              )
              Button(
                onClick = { startOtaInstall(activePendingRelease) },
                enabled = !isOtaInstalling,
                colors =
                  ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                  ),
                modifier =
                  Modifier.fillMaxWidth().height(48.dp).testTag("ota_update_now_button"),
              ) {
                Icon(
                  imageVector = Icons.Filled.SystemUpdate,
                  contentDescription = null,
                  modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.size(8.dp))
                Text(
                  text = stringResource(R.string.ota_update_now_button),
                  fontWeight = FontWeight.Black,
                )
              }
              TextButton(
                onClick = {
                  otaDismissedTag = activePendingRelease.tag
                  pendingOtaRelease = null
                  otaState = OtaUpdateState.Idle
                },
                modifier = Modifier.height(48.dp).testTag("ota_update_later_button"),
              ) {
                Text(
                  text = stringResource(R.string.ota_update_later_button),
                  style = MaterialTheme.typography.labelLarge,
                )
              }
            }
          }
        } else {
          Column(
            modifier =
              Modifier.align(Alignment.BottomCenter)
                .fillMaxWidth()
                .widthIn(max = 720.dp)
                .padding(horizontal = 24.dp, vertical = 18.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
          ) {
            if (!integrityReport.ok) {
              Text(
                text = stringResource(R.string.security_tamper_warning),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.error,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
              )
            }
            val activeOta = otaState
            val subtitleText =
              when (activeOta) {
                is OtaUpdateState.Downloading ->
                  "${stringResource(R.string.ota_updating_title)} ${activeOta.percent}%"
                is OtaUpdateState.Extracting -> stringResource(R.string.ota_extracting_title)
                else -> stringResource(R.string.loading_subtitle)
              }
            Text(
              text = subtitleText,
              style = MaterialTheme.typography.labelLarge,
              fontWeight = FontWeight.Bold,
              color = MaterialTheme.colorScheme.onBackground,
            )
            if (activeOta is OtaUpdateState.Downloading && activeOta.percent > 0) {
              androidx.compose.material3.LinearProgressIndicator(
                progress = { activeOta.percent / 100f },
                color = MaterialTheme.colorScheme.primary,
                trackColor = MaterialTheme.colorScheme.background.copy(alpha = 0.85f),
                modifier =
                  Modifier.fillMaxWidth()
                    .height(10.dp)
                    .border(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.8f)),
              )
            } else {
              androidx.compose.material3.LinearProgressIndicator(
                color = MaterialTheme.colorScheme.primary,
                trackColor = MaterialTheme.colorScheme.background.copy(alpha = 0.85f),
                modifier =
                  Modifier.fillMaxWidth()
                    .height(10.dp)
                    .border(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.8f)),
              )
            }
            Text(
              text = stringResource(R.string.loading_tip),
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.primary.copy(alpha = 0.92f),
              textAlign = TextAlign.Center,
              modifier = Modifier.fillMaxWidth(),
            )
          }
        }
      }
    }

    if (hasLoadError) {
      Box(
        modifier =
          Modifier.fillMaxSize()
            .background(MaterialTheme.colorScheme.background.copy(alpha = 0.96f))
            .padding(24.dp),
        contentAlignment = Alignment.Center,
      ) {
        Surface(
          shape = RoundedCornerShape(16.dp),
          color = MaterialTheme.colorScheme.surface,
          tonalElevation = 6.dp,
          modifier = Modifier.fillMaxWidth().widthIn(max = 420.dp),
        ) {
          Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.padding(24.dp),
          ) {
            Icon(
              imageVector = Icons.Filled.Warning,
              contentDescription = null,
              tint = MaterialTheme.colorScheme.error,
              modifier = Modifier.size(40.dp),
            )
            Text(
              text = stringResource(R.string.error_title),
              style = MaterialTheme.typography.titleLarge,
              fontWeight = FontWeight.Bold,
              textAlign = TextAlign.Center,
            )
            Text(
              text = stringResource(R.string.error_subtitle),
              style = MaterialTheme.typography.bodyMedium,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
              textAlign = TextAlign.Center,
            )
            Button(
              onClick = {
                hasLoadError = false
                pageLoaded = false
                webViewRef?.loadUrl(LocalAssetInterceptor.START_URL)
              },
              colors =
                ButtonDefaults.buttonColors(
                  containerColor = MaterialTheme.colorScheme.primary,
                  contentColor = MaterialTheme.colorScheme.onPrimary,
                ),
              modifier = Modifier.height(48.dp).testTag("retry_button"),
            ) {
              Icon(
                imageVector = Icons.Filled.Refresh,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
              )
              Spacer(modifier = Modifier.size(8.dp))
              Text(
                text = stringResource(R.string.retry_button),
                fontWeight = FontWeight.Bold,
              )
            }
          }
        }
      }
    }
  }
}
