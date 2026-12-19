package com.example.web

import android.content.Context
import android.net.Uri
import android.webkit.WebResourceResponse
import java.io.ByteArrayInputStream
import java.io.IOException
import java.util.Locale

object LocalAssetInterceptor {
  const val APP_HOST = "appassets.androidplatform.net"
  const val START_URL = "https://$APP_HOST/index.html"

  private val corsHeaders =
    mapOf(
      "Access-Control-Allow-Origin" to "*",
      "Access-Control-Allow-Methods" to "GET, POST, OPTIONS",
      "Access-Control-Allow-Headers" to "*",
      "Cross-Origin-Resource-Policy" to "cross-origin",
      "Cache-Control" to "no-store, no-cache, must-revalidate, max-age=0",
      "Pragma" to "no-cache",
      "Expires" to "0",
    )

  fun shouldHandle(uri: Uri?): Boolean =
    uri != null && uri.scheme.equals("https", ignoreCase = true) && uri.host.equals(APP_HOST, ignoreCase = true)

  fun intercept(context: Context, uri: Uri): WebResourceResponse {
    val rawPath = uri.path.orEmpty().trimStart('/')
    val cleanPath = sanitizePath(rawPath) ?: return notFoundResponse()

    // Prefer live automatic OTA updated files when installed
    val otaFile = OtaUpdateManager.resolveActiveFile(context, cleanPath)
    if (otaFile != null) {
      return try {
        val mime = resolveMimeType(otaFile.name)
        val encoding = if (isTextMime(mime)) "utf-8" else null
        WebResourceResponse(mime, encoding, 200, "OK", corsHeaders, otaFile.inputStream())
      } catch (_: IOException) {
        fallbackToBundledAsset(context, cleanPath)
      }
    }

    return fallbackToBundledAsset(context, cleanPath)
  }

  private fun fallbackToBundledAsset(context: Context, cleanPath: String): WebResourceResponse {
    val targetAsset = if (cleanPath.isEmpty()) "www/index.html" else "www/$cleanPath"
    return try {
      val stream = context.assets.open(targetAsset)
      val mime = resolveMimeType(targetAsset)
      val encoding = if (isTextMime(mime)) "utf-8" else null
      WebResourceResponse(mime, encoding, 200, "OK", corsHeaders, stream)
    } catch (_: IOException) {
      if (!cleanPath.contains('.')) {
        try {
          val fallback = context.assets.open("www/index.html")
          WebResourceResponse("text/html", "utf-8", 200, "OK", corsHeaders, fallback)
        } catch (_: IOException) {
          notFoundResponse()
        }
      } else {
        notFoundResponse()
      }
    }
  }

  private fun sanitizePath(raw: String): String? {
    if (raw.contains('\\')) return null
    val segments = raw.split('/').filter { it.isNotEmpty() }
    if (segments.any { it == ".." || it == "." }) return null
    return segments.joinToString("/")
  }

  private fun notFoundResponse(): WebResourceResponse =
    WebResourceResponse(
      "application/json",
      "utf-8",
      404,
      "Not Found",
      corsHeaders,
      ByteArrayInputStream("""{"ok":false,"error":"Asset not found"}""".toByteArray()),
    )

  private fun resolveMimeType(path: String): String {
    val ext = path.substringAfterLast('.', "").lowercase(Locale.US)
    return when (ext) {
      "html", "htm" -> "text/html"
      "js", "mjs" -> "application/javascript"
      "css" -> "text/css"
      "wasm" -> "application/wasm"
      "glb" -> "model/gltf-binary"
      "gltf" -> "model/gltf+json"
      "json" -> "application/json"
      "png" -> "image/png"
      "jpg", "jpeg" -> "image/jpeg"
      "webp" -> "image/webp"
      "gif" -> "image/gif"
      "svg" -> "image/svg+xml"
      "ico" -> "image/x-icon"
      "mp3" -> "audio/mpeg"
      "wav" -> "audio/wav"
      "ogg" -> "audio/ogg"
      "m4a" -> "audio/mp4"
      "woff2" -> "font/woff2"
      "woff" -> "font/woff"
      "ttf" -> "font/ttf"
      "otf" -> "font/otf"
      else -> "application/octet-stream"
    }
  }

  private fun isTextMime(mime: String): Boolean =
    mime.startsWith("text/") ||
      mime == "application/javascript" ||
      mime == "application/json" ||
      mime == "image/svg+xml" ||
      mime == "model/gltf+json"
}
