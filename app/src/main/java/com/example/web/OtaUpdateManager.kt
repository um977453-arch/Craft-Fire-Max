package com.example.web

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.zip.ZipInputStream

sealed class OtaUpdateState {
  data object Idle : OtaUpdateState()
  data class Downloading(val percent: Int, val targetVersion: Long) : OtaUpdateState()
  data class Extracting(val targetVersion: Long) : OtaUpdateState()
  data class Applied(val version: Long) : OtaUpdateState()
  data class Failed(val message: String) : OtaUpdateState()
}

object OtaUpdateManager {
  private const val PREFS_NAME = "cf_ota_meta"
  private const val KEY_INSTALLED_VERSION = "installed_ota_version"
  private const val ACTIVE_DIR_NAME = "ota_www_active"
  private const val STAGING_DIR_NAME = "ota_www_staging"
  private const val BACKUP_DIR_NAME = "ota_www_backup"
  private const val MAX_BUNDLE_BYTES = 180L * 1024L * 1024L // 180 MB safety cap
  private const val MAX_EXTRACTED_FILES = 5000

  fun getInstalledVersion(context: Context): Long {
    val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    val ver = prefs.getLong(KEY_INSTALLED_VERSION, 0L)
    val activeIndex = File(File(context.applicationContext.filesDir, ACTIVE_DIR_NAME), "index.html")
    return if (ver > 0L && activeIndex.isFile) ver else 0L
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

  suspend fun checkAndApplyUpdate(
    context: Context,
    targetVersion: Long,
    bundleUrl: String,
    expectedSha256: String,
    onProgress: (OtaUpdateState) -> Unit,
  ): OtaUpdateState = withContext(Dispatchers.IO) {
    val appCtx = context.applicationContext
    val cleanUrl = bundleUrl.trim()
    val cleanSha = expectedSha256.trim().lowercase()

    if (targetVersion <= 0L || !cleanUrl.startsWith("https://", ignoreCase = true)) {
      return@withContext OtaUpdateState.Idle
    }
    if (getInstalledVersion(appCtx) >= targetVersion) {
      return@withContext OtaUpdateState.Idle
    }

    val zipFile = File(appCtx.cacheDir, "cf_ota_bundle_$targetVersion.zip")
    val stagingDir = File(appCtx.filesDir, STAGING_DIR_NAME)
    val activeDir = File(appCtx.filesDir, ACTIVE_DIR_NAME)
    val backupDir = File(appCtx.filesDir, BACKUP_DIR_NAME)

    try {
      withContext(Dispatchers.Main) {
        onProgress(OtaUpdateState.Downloading(0, targetVersion))
      }

      // 1. Download HTTPS zip safely with redirects limited, host-validated, and size capped
      var currentUrl = cleanUrl
      val initialHost = URL(cleanUrl).host.lowercase()
      var conn: HttpURLConnection? = null
      var redirects = 0
      while (redirects < 5) {
        val u = URL(currentUrl)
        val host = u.host.lowercase()
        val hostAllowed =
          host == initialHost ||
            host == "github.com" ||
            host.endsWith(".githubusercontent.com")
        if (!u.protocol.equals("https", ignoreCase = true) || !hostAllowed) {
          return@withContext OtaUpdateState.Failed("Blocked untrusted update URL host.")
        }
        val c = (u.openConnection() as HttpURLConnection).apply {
          connectTimeout = 15_000
          readTimeout = 30_000
          instanceFollowRedirects = false
          requestMethod = "GET"
          setRequestProperty("Accept", "application/zip,application/octet-stream,*/*")
        }
        c.connect()
        val code = c.responseCode
        if (code in 300..399) {
          val nextLoc = c.getHeaderField("Location").orEmpty()
          c.disconnect()
          if (!nextLoc.startsWith("https://", ignoreCase = true)) {
            return@withContext OtaUpdateState.Failed("Invalid redirect during update download.")
          }
          currentUrl = nextLoc
          redirects++
          continue
        }
        conn = c
        break
      }

      val activeConn = conn ?: return@withContext OtaUpdateState.Failed("Too many redirects.")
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
                    onProgress(OtaUpdateState.Downloading(pct, targetVersion))
                  }
                }
              }
            }
          }
        }
      }
      activeConn.disconnect()

      // 2. Optional SHA-256 integrity verification
      val actualSha = md.digest().joinToString("") { "%02x".format(it) }
      if (cleanSha.isNotEmpty() && !actualSha.equals(cleanSha, ignoreCase = true)) {
        zipFile.delete()
        return@withContext OtaUpdateState.Failed("Update checksum mismatch — aborted for safety.")
      }

      // 3. Extract securely into staging directory (Zip-Slip protected)
      withContext(Dispatchers.Main) {
        onProgress(OtaUpdateState.Extracting(targetVersion))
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
          // Strip optional leading "dist/" or "www/" wrapper folder from zips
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

      // 4. Atomic swap into active directory with rollback backup
      if (backupDir.exists()) backupDir.deleteRecursively()
      val hadActive = activeDir.exists() && activeDir.renameTo(backupDir)
      if (!stagingDir.renameTo(activeDir)) {
        if (hadActive) backupDir.renameTo(activeDir)
        stagingDir.deleteRecursively()
        return@withContext OtaUpdateState.Failed("Could not activate update bundle.")
      }
      if (backupDir.exists()) backupDir.deleteRecursively()

      appCtx
        .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        .edit()
        .putLong(KEY_INSTALLED_VERSION, targetVersion)
        .apply()

      withContext(Dispatchers.Main) {
        onProgress(OtaUpdateState.Applied(targetVersion))
      }
      OtaUpdateState.Applied(targetVersion)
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
