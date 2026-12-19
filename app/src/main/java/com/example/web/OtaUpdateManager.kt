package com.example.web

import android.content.Context
import com.example.security.SecurityGuard
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.zip.ZipInputStream

data class OtaReleaseInfo(
  val version: Long,
  val tag: String,
  val bundleUrl: String,
  val sha256: String,
  val sizeBytes: Long,
  val notes: String,
)

sealed class OtaUpdateState {
  data object Idle : OtaUpdateState()
  data object Checking : OtaUpdateState()
  data class Available(val release: OtaReleaseInfo) : OtaUpdateState()
  data class Downloading(val percent: Int, val targetVersion: Long, val tag: String = "") :
    OtaUpdateState()
  data class Extracting(val targetVersion: Long, val tag: String = "") : OtaUpdateState()
  data class Applied(val version: Long, val tag: String = "") : OtaUpdateState()
  data class Failed(val message: String) : OtaUpdateState()
}

object OtaUpdateManager {
  private const val PREFS_NAME = "cf_ota_meta"
  private const val KEY_INSTALLED_VERSION = "installed_ota_version"
  private const val KEY_INSTALLED_TAG = "installed_ota_tag"
  private const val KEY_INSTALLED_SHA = "installed_ota_sha"
  private const val ACTIVE_DIR_NAME = "ota_www_active"
  private const val STAGING_DIR_NAME = "ota_www_staging"
  private const val BACKUP_DIR_NAME = "ota_www_backup"
  private const val MAX_BUNDLE_BYTES = 180L * 1024L * 1024L // 180 MB safety cap
  private const val MAX_JSON_BYTES = 256L * 1024L // 256 KB manifest cap
  private const val MAX_EXTRACTED_FILES = 5000

  fun getInstalledVersion(context: Context): Long {
    val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    val ver = prefs.getLong(KEY_INSTALLED_VERSION, 0L)
    val activeIndex = File(File(context.applicationContext.filesDir, ACTIVE_DIR_NAME), "index.html")
    return if (ver > 0L && activeIndex.isFile) ver else 0L
  }

  fun getInstalledTag(context: Context): String {
    val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    val activeIndex = File(File(context.applicationContext.filesDir, ACTIVE_DIR_NAME), "index.html")
    return if (activeIndex.isFile) prefs.getString(KEY_INSTALLED_TAG, "").orEmpty() else ""
  }

  fun getInstalledSha(context: Context): String {
    val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    val activeIndex = File(File(context.applicationContext.filesDir, ACTIVE_DIR_NAME), "index.html")
    return if (activeIndex.isFile) prefs.getString(KEY_INSTALLED_SHA, "").orEmpty() else ""
  }

  fun resolveActiveFile(context: Context, cleanPath: String): File? {
    val activeDir = File(context.applicationContext.filesDir, ACTIVE_DIR_NAME)
    if (!activeDir.isDirectory) return null
    val targetName = if (cleanPath.isEmpty()) "index.html" else cleanPath
    val candidate = File(activeDir, targetName)
    return runCatching {
      val rootCanon = activeDir.canonicalPath + File.separator
      val fileCanon = candidate.canonicalPath
      if (!fileCanon.startsWith(rootCanon)) return null
      if (candidate.isFile) {
        candidate
      } else if (!cleanPath.contains('.')) {
        val fallback = File(activeDir, "index.html")
        if (fallback.isFile && fallback.canonicalPath.startsWith(rootCanon)) fallback else null
      } else {
        null
      }
    }.getOrNull()
  }

  private fun isTrustedHost(host: String, initialHost: String): Boolean {
    val h = host.lowercase()
    return h == initialHost ||
      h == "github.com" ||
      h == "api.github.com" ||
      h.endsWith(".githubusercontent.com")
  }

  private fun openSafeHttpsConnection(
    startUrl: String,
    acceptHeader: String,
    connectTimeoutMs: Int = 15_000,
    readTimeoutMs: Int = 25_000,
    identityEncoding: Boolean = false,
  ): HttpURLConnection? {
    var currentUrl = startUrl.trim()
    val initialHost = runCatching { URL(currentUrl).host.lowercase() }.getOrNull() ?: return null
    var redirects = 0
    while (redirects < 6) {
      val u = URL(currentUrl)
      if (!u.protocol.equals("https", ignoreCase = true) || !isTrustedHost(u.host, initialHost)) {
        return null
      }
      val c = (u.openConnection() as HttpURLConnection).apply {
        connectTimeout = connectTimeoutMs
        readTimeout = readTimeoutMs
        instanceFollowRedirects = false
        requestMethod = "GET"
        setRequestProperty("Accept", acceptHeader)
        setRequestProperty("User-Agent", "CraftFire-Android-OTA")
        setRequestProperty("Cache-Control", "no-cache")
        if (identityEncoding) {
          setRequestProperty("Accept-Encoding", "identity")
        }
      }
      c.connect()
      val code = c.responseCode
      if (code in 300..399) {
        val nextLoc = c.getHeaderField("Location").orEmpty().trim()
        c.disconnect()
        if (nextLoc.isEmpty()) return null
        val resolvedUrl = runCatching { URL(u, nextLoc).toString() }.getOrNull() ?: return null
        if (!resolvedUrl.startsWith("https://", ignoreCase = true)) {
          return null
        }
        currentUrl = resolvedUrl
        redirects++
        continue
      }
      return c
    }
    return null
  }

  private fun readSmallUtf8Body(conn: HttpURLConnection): String? {
    if (conn.responseCode != HttpURLConnection.HTTP_OK) return null
    return conn.inputStream.use { raw ->
      val out = StringBuilder()
      val buf = ByteArray(4096)
      var total = 0L
      while (true) {
        val n = raw.read(buf)
        if (n == -1) break
        total += n
        if (total > MAX_JSON_BYTES) return null
        out.append(String(buf, 0, n, Charsets.UTF_8))
      }
      out.toString()
    }
  }

  private fun parseVersionFromTag(tag: String): Long {
    val digits = Regex("""(\d+)""").find(tag)?.groupValues?.getOrNull(1)
    return digits?.toLongOrNull() ?: 0L
  }

  /**
   * Automatically checks the latest GitHub Release without requiring any Admin Panel action.
   * First reads ota-manifest.json (no API rate limit), then falls back to GitHub Releases API.
   */
  suspend fun fetchLatestAvailableRelease(context: Context): OtaReleaseInfo? =
    withContext(Dispatchers.IO) {
      val appCtx = context.applicationContext
      val installedVer = getInstalledVersion(appCtx)
      val installedTag = getInstalledTag(appCtx)
      val installedSha = getInstalledSha(appCtx)

      val latest = fetchFromManifest() ?: fetchFromGitHubApi() ?: return@withContext null

      val sameSha =
        latest.sha256.isNotEmpty() &&
          installedSha.isNotEmpty() &&
          latest.sha256.equals(installedSha, ignoreCase = true)
      val sameTag = latest.tag.isNotEmpty() && installedTag == latest.tag
      val alreadyInstalledByVer =
        latest.version > 0L && installedVer >= latest.version && (sameTag || sameSha)

      if (sameSha || sameTag || alreadyInstalledByVer) {
        return@withContext null
      }
      latest
    }

  private fun fetchFromManifest(): OtaReleaseInfo? {
    val manifestUrl = SecurityGuard.resolveDefaultManifestUrl()
    if (!manifestUrl.startsWith("https://", ignoreCase = true)) return null
    return runCatching {
        val conn =
          openSafeHttpsConnection(
            startUrl = manifestUrl,
            acceptHeader = "application/json,text/plain,*/*",
            connectTimeoutMs = 15_000,
            readTimeoutMs = 20_000,
          ) ?: return@runCatching null
        try {
          val text = readSmallUtf8Body(conn) ?: return@runCatching null
          val obj = JSONObject(text)
          val tag = obj.optString("tag", "").trim()
          val ver = obj.optLong("version", parseVersionFromTag(tag))
          val sha = obj.optString("sha256", "").trim().lowercase()
          val size = obj.optLong("size", 0L).coerceAtLeast(0L)
          val url =
            obj.optString("url", "").trim().ifBlank { SecurityGuard.resolveDefaultOtaUrl() }
          val notes = obj.optString("notes", "").trim()
          if (!url.startsWith("https://", ignoreCase = true) || (ver <= 0L && tag.isEmpty())) {
            null
          } else {
            OtaReleaseInfo(
              version = if (ver > 0L) ver else 1L,
              tag = tag.ifBlank { "ota-v$ver" },
              bundleUrl = url,
              sha256 = sha.takeIf { it.length == 64 } ?: "",
              sizeBytes = size,
              notes = notes,
            )
          }
        } finally {
          conn.disconnect()
        }
      }
      .getOrNull()
  }

  private fun fetchFromGitHubApi(): OtaReleaseInfo? {
    val apiUrl = SecurityGuard.resolveDefaultReleaseApiUrl()
    if (!apiUrl.startsWith("https://", ignoreCase = true)) return null
    return runCatching {
        val conn =
          openSafeHttpsConnection(
            startUrl = apiUrl,
            acceptHeader = "application/vnd.github+json",
            connectTimeoutMs = 8_000,
            readTimeoutMs = 10_000,
          ) ?: return@runCatching null
        try {
          val text = readSmallUtf8Body(conn) ?: return@runCatching null
          val obj = JSONObject(text)
          val tag = obj.optString("tag_name", "").trim()
          val ver = parseVersionFromTag(tag).let { if (it > 0L) it else 1L }
          val assets = obj.optJSONArray("assets") ?: return@runCatching null
          var bundleUrl = ""
          var size = 0L
          var sha = ""
          for (i in 0 until assets.length()) {
            val a = assets.optJSONObject(i) ?: continue
            val name = a.optString("name", "")
            if (name.equals("craftfire-ota-bundle.zip", ignoreCase = true)) {
              bundleUrl = a.optString("browser_download_url", "").trim()
              size = a.optLong("size", 0L).coerceAtLeast(0L)
              val digest = a.optString("digest", "").trim().lowercase()
              if (digest.startsWith("sha256:") && digest.length == 71) {
                sha = digest.removePrefix("sha256:")
              }
              break
            }
          }
          if (sha.isEmpty()) {
            val body = obj.optString("body", "")
            sha =
              Regex("""SHA-256:\s*([a-fA-F0-9]{64})""")
                .find(body)
                ?.groupValues
                ?.getOrNull(1)
                ?.lowercase()
                .orEmpty()
          }
          if (!bundleUrl.startsWith("https://", ignoreCase = true) || tag.isEmpty()) {
            null
          } else {
            OtaReleaseInfo(
              version = ver,
              tag = tag,
              bundleUrl = bundleUrl,
              sha256 = sha,
              sizeBytes = size,
              notes = "New Craft Fire update $tag is ready to install.",
            )
          }
        } finally {
          conn.disconnect()
        }
      }
      .getOrNull()
  }

  suspend fun checkAndApplyUpdate(
    context: Context,
    targetVersion: Long,
    bundleUrl: String,
    expectedSha256: String,
    releaseTag: String = "",
    forceUpdate: Boolean = false,
    onProgress: (OtaUpdateState) -> Unit,
  ): OtaUpdateState = withContext(Dispatchers.IO) {
    val appCtx = context.applicationContext
    val cleanUrl = bundleUrl.trim()
    val cleanSha = expectedSha256.trim().lowercase()
    val cleanTag = releaseTag.trim()

    if (targetVersion <= 0L || !cleanUrl.startsWith("https://", ignoreCase = true)) {
      return@withContext OtaUpdateState.Idle
    }
    if (!forceUpdate) {
      val installedVer = getInstalledVersion(appCtx)
      val installedTag = getInstalledTag(appCtx)
      if (installedVer >= targetVersion && (cleanTag.isEmpty() || installedTag == cleanTag)) {
        return@withContext OtaUpdateState.Idle
      }
    }

    val zipFile = File(appCtx.cacheDir, "cf_ota_bundle_$targetVersion.zip")
    val stagingDir = File(appCtx.filesDir, STAGING_DIR_NAME)
    val activeDir = File(appCtx.filesDir, ACTIVE_DIR_NAME)
    val backupDir = File(appCtx.filesDir, BACKUP_DIR_NAME)

    try {
      withContext(Dispatchers.Main) {
        onProgress(OtaUpdateState.Downloading(0, targetVersion, cleanTag))
      }

      val activeConn =
        openSafeHttpsConnection(
          startUrl = cleanUrl,
          acceptHeader = "application/zip,application/octet-stream,*/*",
          connectTimeoutMs = 15_000,
          readTimeoutMs = 45_000,
          identityEncoding = true,
        ) ?: return@withContext OtaUpdateState.Failed("Blocked or unreachable update server.")

      if (activeConn.responseCode != HttpURLConnection.HTTP_OK) {
        val errCode = activeConn.responseCode
        activeConn.disconnect()
        return@withContext OtaUpdateState.Failed("Update server returned HTTP $errCode.")
      }

      val totalBytes = activeConn.contentLengthLong
      if (totalBytes > MAX_BUNDLE_BYTES) {
        activeConn.disconnect()
        return@withContext OtaUpdateState.Failed("Update package exceeds safe size limit.")
      }

      val md = MessageDigest.getInstance("SHA-256")
      var downloaded = 0L
      var lastReportedPct = -1

      zipFile.parentFile?.mkdirs()
      activeConn.inputStream.use { rawIn ->
        BufferedInputStream(rawIn).use { input ->
          FileOutputStream(zipFile).use { out ->
            val buf = ByteArray(16 * 1024)
            while (true) {
              val read = input.read(buf)
              if (read == -1) break
              downloaded += read
              if (downloaded > MAX_BUNDLE_BYTES) {
                throw SecurityException("Update bundle exceeded max allowed size.")
              }
              md.update(buf, 0, read)
              out.write(buf, 0, read)
              if (totalBytes > 0L) {
                val pct = ((downloaded * 100L) / totalBytes).toInt().coerceIn(0, 100)
                if (pct >= lastReportedPct + 3 || pct == 100) {
                  lastReportedPct = pct
                  withContext(Dispatchers.Main) {
                    onProgress(OtaUpdateState.Downloading(pct, targetVersion, cleanTag))
                  }
                }
              }
            }
          }
        }
      }
      activeConn.disconnect()

      // Optional SHA-256 integrity verification
      val actualSha = md.digest().joinToString("") { "%02x".format(it) }
      if (cleanSha.isNotEmpty() && !actualSha.equals(cleanSha, ignoreCase = true)) {
        zipFile.delete()
        return@withContext OtaUpdateState.Failed("Update checksum mismatch — aborted for safety.")
      }

      // Extract securely into staging directory (Zip-Slip protected)
      withContext(Dispatchers.Main) {
        onProgress(OtaUpdateState.Extracting(targetVersion, cleanTag))
      }
      if (stagingDir.exists()) stagingDir.deleteRecursively()
      stagingDir.mkdirs()
      val stagingCanon = stagingDir.canonicalPath + File.separator

      var fileCount = 0
      var totalExtracted = 0L
      ZipInputStream(BufferedInputStream(FileInputStream(zipFile))).use { zis ->
        while (true) {
          val entry = zis.nextEntry ?: break
          val name = entry.name.replace('\\', '/').trimStart('/')
          if (name.isEmpty() || name.contains("..")) {
            zis.closeEntry()
            continue
          }
          val normalizedName = when {
            name.startsWith("dist/") -> name.removePrefix("dist/")
            name.startsWith("www/") -> name.removePrefix("www/")
            else -> name
          }
          if (normalizedName.isEmpty()) {
            zis.closeEntry()
            continue
          }
          val outFile = File(stagingDir, normalizedName)
          if (!outFile.canonicalPath.startsWith(stagingCanon)) {
            throw SecurityException("Blocked unsafe zip entry path.")
          }
          if (entry.isDirectory) {
            outFile.mkdirs()
          } else {
            fileCount++
            if (fileCount > MAX_EXTRACTED_FILES) {
              throw SecurityException("Too many files inside update package.")
            }
            outFile.parentFile?.mkdirs()
            FileOutputStream(outFile).use { fos ->
              val buf = ByteArray(16 * 1024)
              while (true) {
                val n = zis.read(buf)
                if (n == -1) break
                totalExtracted += n
                if (totalExtracted > MAX_BUNDLE_BYTES * 2) {
                  throw SecurityException("Extracted update exceeded max size.")
                }
                fos.write(buf, 0, n)
              }
            }
          }
          zis.closeEntry()
        }
      }

      zipFile.delete()

      val stagedIndex = File(stagingDir, "index.html")
      if (!stagedIndex.isFile || stagedIndex.length() < 64L) {
        stagingDir.deleteRecursively()
        return@withContext OtaUpdateState.Failed("Update bundle is missing a valid index.html.")
      }

      // Atomic swap into active directory with rollback backup
      if (backupDir.exists()) backupDir.deleteRecursively()
      val hadActive = activeDir.exists() && activeDir.renameTo(backupDir)
      val swapped =
        if (stagingDir.renameTo(activeDir)) {
          true
        } else {
          // Fallback if renameTo fails on some Android filesystems while streams are closing
          runCatching {
            if (activeDir.exists()) activeDir.deleteRecursively()
            stagingDir.copyRecursively(activeDir, overwrite = true)
            stagingDir.deleteRecursively()
            true
          }.getOrDefault(false)
        }
      if (!swapped) {
        if (hadActive && backupDir.exists()) backupDir.renameTo(activeDir)
        stagingDir.deleteRecursively()
        return@withContext OtaUpdateState.Failed("Could not activate update bundle.")
      }
      if (backupDir.exists()) backupDir.deleteRecursively()

      appCtx
        .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        .edit()
        .putLong(KEY_INSTALLED_VERSION, targetVersion)
        .putString(KEY_INSTALLED_TAG, cleanTag.ifBlank { "ota-v$targetVersion" })
        .putString(KEY_INSTALLED_SHA, actualSha)
        .apply()

      withContext(Dispatchers.Main) {
        onProgress(OtaUpdateState.Applied(targetVersion, cleanTag))
      }
      OtaUpdateState.Applied(targetVersion, cleanTag)
    } catch (e: Exception) {
      runCatching { zipFile.delete() }
      runCatching { if (stagingDir.exists()) stagingDir.deleteRecursively() }
      val msg = e.message?.take(120) ?: "Automatic update failed."
      withContext(Dispatchers.Main) {
        onProgress(OtaUpdateState.Failed(msg))
      }
      OtaUpdateState.Failed(msg)
    }
  }
}
