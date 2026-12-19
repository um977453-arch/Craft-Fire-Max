package com.example.security

import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.Debug
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.example.BuildConfig
import org.json.JSONObject
import java.io.File
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.Mac
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

data class IntegrityReport(
  val ok: Boolean,
  val packageValid: Boolean,
  val signatureSha256: String,
  val hookOrDebugTamper: Boolean,
  val reason: String,
)

object SecurityGuard {
  private const val EXPECTED_PACKAGE = "com.aistudio.leaguemax.brgame"
  private const val KEYSTORE_PROVIDER = "AndroidKeyStore"
  private const val AES_KEY_ALIAS = "CraftFireAesKeyV1"
  private const val PREFS_NAME = "cf_sec_vault"
  private const val PREF_WRAPPED_HMAC_KEY = "wrapped_hmac_key_v1"
  private const val GCM_TAG_BITS = 128
  private const val GCM_IV_BYTES = 12

  private val secureRandom = SecureRandom()

  private const val ENCODED_OTA_URL =
    "MhUcHwVHq6T18NTP29eSoKW896qL1MPMNjwjOn9XT1sVAjouMClJLRsL5arD9OSM2NTU2qe+sajNhZGDm3Z4PH5OX0FaUiUvfToSBggBGur49LXw0syZ2bentLu7y5aaig=="
  private const val ENCODED_OTA_MANIFEST_URL =
    "MhUcHwVHq6T18NTP29eSoKW896qL1MPMNjwjOn9XT1sVAjouMClJLRsL5arD9OSM2NTU2qe+sajNhZGDm3Z4PH5OX0FaUiUvfTYUBkMYHe3j9/3s0oPeyK2n"
  private const val ENCODED_OTA_API_URL =
    "MhUcHwVHq6Tz6cmJydzIq7+z9ryJgNuJZ3l/ZDFQQQoNdnx6ZXAFGRERr8T89PrXh/fRzaPgmbqaxoKSkmBtYH9SB0NXSSE4Jg=="

  private fun decodeOtaEndpoint(encoded: String): String {
    return runCatching {
        val raw = Base64.decode(encoded, Base64.NO_WRAP)
        val out = ByteArray(raw.size)
        for (i in raw.indices) {
          out[i] = (raw[i].toInt() xor ((0x5A + i * 7) and 0xFF)).toByte()
        }
        String(out, Charsets.UTF_8)
      }
      .getOrDefault("")
  }

  fun resolveDefaultOtaUrl(): String = decodeOtaEndpoint(ENCODED_OTA_URL)

  fun resolveDefaultManifestUrl(): String = decodeOtaEndpoint(ENCODED_OTA_MANIFEST_URL)

  fun resolveDefaultReleaseApiUrl(): String = decodeOtaEndpoint(ENCODED_OTA_API_URL)

  fun verifyIntegrity(context: Context): IntegrityReport {
    val pkgOk = context.packageName == EXPECTED_PACKAGE
    val sigHash = readSigningCertSha256(context)
    val isDebugFlag = (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
    val unauthorizedDebug =
      !BuildConfig.DEBUG && (isDebugFlag || Debug.isDebuggerConnected() || Debug.waitingForDebugger())
    val hookDetected = detectRuntimeHooks()
    val tamper = unauthorizedDebug || hookDetected || !pkgOk || sigHash.isEmpty()

    val reason =
      when {
        !pkgOk -> "Unexpected package identity"
        sigHash.isEmpty() -> "Missing APK signing certificate"
        unauthorizedDebug -> "Debugger attached or debuggable flag enabled on release binary"
        hookDetected -> "Runtime instrumentation framework detected"
        else -> "Verified"
      }

    return IntegrityReport(
      ok = !tamper,
      packageValid = pkgOk,
      signatureSha256 = sigHash,
      hookOrDebugTamper = unauthorizedDebug || hookDetected,
      reason = reason,
    )
  }

  @Suppress("DEPRECATION")
  @SuppressLint("PackageManagerGetSignatures")
  private fun readSigningCertSha256(context: Context): String {
    return runCatching {
        val pm = context.packageManager
        val certBytes =
          if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val info = pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
            val signingInfo = info.signingInfo ?: return@runCatching ""
            val signers =
              if (signingInfo.hasMultipleSigners()) signingInfo.apkContentsSigners
              else signingInfo.signingCertificateHistory
            signers.firstOrNull()?.toByteArray()
          } else {
            val info = pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNATURES)
            info.signatures?.firstOrNull()?.toByteArray()
          } ?: return@runCatching ""

        val digest = MessageDigest.getInstance("SHA-256").digest(certBytes)
        digest.joinToString("") { "%02x".format(it) }
      }
      .getOrDefault("")
  }

  private fun detectRuntimeHooks(): Boolean {
    val suspiciousClasses =
      listOf(
        "de.robv.android.xposed.XposedBridge",
        "de.robv.android.xposed.XC_MethodHook",
        "com.saurik.substrate.MS",
        "re.frida.Server",
      )
    val classHit =
      suspiciousClasses.any { cls ->
        runCatching {
            Class.forName(cls, false, SecurityGuard::class.java.classLoader)
            true
          }
          .getOrDefault(false)
      }
    if (classHit) return true

    return runCatching {
        val mapsFile = File("/proc/self/maps")
        if (!mapsFile.canRead()) return@runCatching false
        val markers = listOf("frida-agent", "frida-gadget", "xposedbridge", "libsubstrate")
        mapsFile.useLines { lines ->
          lines.any { line ->
            val lower = line.lowercase()
            markers.any { lower.contains(it) }
          }
        }
      }
      .getOrDefault(false)
  }

  private fun getOrCreateAesKey(): SecretKey {
    val keyStore = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
    val existing = keyStore.getKey(AES_KEY_ALIAS, null) as? SecretKey
    if (existing != null) return existing

    val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER)
    val spec =
      KeyGenParameterSpec.Builder(
          AES_KEY_ALIAS,
          KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
        .setKeySize(256)
        .build()
    generator.init(spec)
    return generator.generateKey()
  }

  fun encryptString(plaintext: String): String {
    val cipher = Cipher.getInstance("AES/GCM/NoPadding")
    cipher.init(Cipher.ENCRYPT_MODE, getOrCreateAesKey())
    val iv = cipher.iv
    val encrypted = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))
    val combined = ByteArray(iv.size + encrypted.size)
    System.arraycopy(iv, 0, combined, 0, iv.size)
    System.arraycopy(encrypted, 0, combined, iv.size, encrypted.size)
    return Base64.encodeToString(combined, Base64.NO_WRAP)
  }

  fun decryptString(encoded: String): String? {
    return runCatching {
        val raw = Base64.decode(encoded, Base64.NO_WRAP)
        if (raw.size <= GCM_IV_BYTES) return null
        val iv = raw.copyOfRange(0, GCM_IV_BYTES)
        val cipherBytes = raw.copyOfRange(GCM_IV_BYTES, raw.size)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateAesKey(), GCMParameterSpec(GCM_TAG_BITS, iv))
        String(cipher.doFinal(cipherBytes), Charsets.UTF_8)
      }
      .getOrNull()
  }

  @Synchronized
  private fun getOrCreateHmacSecret(context: Context): ByteArray {
    val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    val storedWrapped = prefs.getString(PREF_WRAPPED_HMAC_KEY, null)
    if (!storedWrapped.isNullOrBlank()) {
      val decryptedB64 = decryptString(storedWrapped)
      if (!decryptedB64.isNullOrBlank()) {
        val bytes = runCatching { Base64.decode(decryptedB64, Base64.NO_WRAP) }.getOrNull()
        if (bytes != null && bytes.size >= 32) return bytes
      }
    }
    val rawKey = ByteArray(32)
    secureRandom.nextBytes(rawKey)
    val b64 = Base64.encodeToString(rawKey, Base64.NO_WRAP)
    val wrapped = runCatching { encryptString(b64) }.getOrDefault("")
    if (wrapped.isNotEmpty()) {
      prefs.edit().putString(PREF_WRAPPED_HMAC_KEY, wrapped).apply()
    }
    return rawKey
  }

  private fun computeHmacSha256Hex(context: Context, payload: String): String {
    val baseKey = getOrCreateHmacSecret(context)
    val certDigest = readSigningCertSha256(context)
    val combinedMaterial =
      MessageDigest.getInstance("SHA-256")
        .digest(baseKey + "$EXPECTED_PACKAGE|$certDigest".toByteArray(Charsets.UTF_8))
    val mac = Mac.getInstance("HmacSHA256")
    mac.init(SecretKeySpec(combinedMaterial, "HmacSHA256"))
    val signature = mac.doFinal(payload.toByteArray(Charsets.UTF_8))
    return signature.joinToString("") { "%02x".format(it) }
  }

  fun signScorePayload(
    context: Context,
    uid: String,
    mode: String,
    kills: Int,
    damage: Int,
    placement: Int,
    durationSec: Int,
  ): JSONObject {
    val ts = System.currentTimeMillis()
    val nonceBytes = ByteArray(8)
    secureRandom.nextBytes(nonceBytes)
    val nonce = nonceBytes.joinToString("") { "%02x".format(it) }
    val integrity = verifyIntegrity(context)
    val certPrefix = integrity.signatureSha256.take(16)
    val canonical = "$uid|$mode|$kills|$damage|$placement|$durationSec|$ts|$nonce|$certPrefix"
    val sig = computeHmacSha256Hex(context, canonical)
    return JSONObject().apply {
      put("sig", sig)
      put("nonce", nonce)
      put("ts", ts)
      put("appOk", integrity.ok)
      put("certPrefix", certPrefix)
    }
  }

  fun signAdRewardProof(
    context: Context,
    uid: String,
    rewardTarget: String,
    placementId: String,
    silver: Int,
    gold: Int,
  ): String {
    val ts = System.currentTimeMillis()
    val canonical = "$uid|$rewardTarget|$placementId|$silver|$gold|$ts"
    return computeHmacSha256Hex(context, canonical)
  }
}
