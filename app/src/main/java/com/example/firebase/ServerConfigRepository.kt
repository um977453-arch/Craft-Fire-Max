package com.example.firebase

import android.content.Context
import androidx.annotation.Keep
import com.example.R
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.IgnoreExtraProperties
import com.google.firebase.firestore.MetadataChanges
import com.google.firebase.firestore.SetOptions
import com.google.firebase.firestore.snapshots
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map

const val CRAFT_FIRE_ADMIN_EMAIL = "pm8549013@gmail.com"

fun isAuthorizedAdmin(user: FirebaseUser?): Boolean {
  val email = user?.email?.trim()?.lowercase() ?: return false
  return user.isEmailVerified && email == CRAFT_FIRE_ADMIN_EMAIL
}

@Keep
@IgnoreExtraProperties
data class LiveBannerItem(
  val id: String = "",
  val title: String = "",
  val subtitle: String = "",
  val tag: String = "LIVE",
  val ctaText: String = "OPEN",
  val active: Boolean = true,
)

@Keep
@IgnoreExtraProperties
data class LiveEventItem(
  val id: String = "",
  val title: String = "",
  val subtitle: String = "",
  val rewardType: String = "gold",
  val rewardAmount: Long = 100L,
  val ctaText: String = "CLAIM",
  val active: Boolean = true,
)

@Keep
@IgnoreExtraProperties
data class LiveRoyalePrize(
  val id: String = "",
  val name: String = "",
  val rarity: String = "EPIC",
  val rewardType: String = "gold",
  val rewardAmount: Long = 150L,
  val itemId: String = "",
)

@Keep
@IgnoreExtraProperties
data class LiveServerConfig(
  val serverOnline: Boolean = true,
  val maintenanceMessage: String = "",
  val updateRequired: Boolean = false,
  val minVersionCode: Long = 1L,
  val latestVersionName: String = "1.0",
  val updateUrl: String = "",
  val updateNotes: String = "",
  val luckRoyaleEnabled: Boolean = false,
  val royaleSpinCostGold: Long = 200L,
  val royaleSpinCostDiamonds: Long = 20L,
  val otaVersion: Long = 0L,
  val otaBundleUrl: String = "",
  val otaSha256: String = "",
  val liveBanners: List<LiveBannerItem> = emptyList(),
  val liveEvents: List<LiveEventItem> = emptyList(),
  val liveRoyalePrizes: List<LiveRoyalePrize> = emptyList(),
)

class ServerConfigRepository(private val db: FirebaseFirestore) {

  constructor(context: Context) : this(
    FirebaseFirestore.getInstance(
      context.applicationContext.getString(R.string.firestore_database_id),
    ),
  )

  fun observeServerConfig(): Flow<LiveServerConfig> {
    val path = "serverConfig/live"
    return db
      .collection("serverConfig")
      .document("live")
      .snapshots(MetadataChanges.INCLUDE)
      .map { snapshot ->
        if (!snapshot.exists()) {
          LiveServerConfig(serverOnline = true)
        } else {
          snapshot.toObject(LiveServerConfig::class.java) ?: LiveServerConfig(serverOnline = true)
        }
      }
      .catch { cause ->
        if (cause is CancellationException) throw cause
        FirestoreErrorHandler.logFirestoreError(cause, OperationType.GET, path)
        emit(LiveServerConfig(serverOnline = true))
      }
  }

  suspend fun setServerOnline(online: Boolean, maintenanceMessage: String = "", adminEmail: String): Result<Unit> {
    val path = "serverConfig/live"
    return try {
      val updates = hashMapOf<String, Any>(
        "serverOnline" to online,
        "updatedByEmail" to adminEmail,
        "updatedAt" to FieldValue.serverTimestamp(),
      )
      if (maintenanceMessage.isNotBlank()) {
        updates["maintenanceMessage"] = maintenanceMessage.take(300)
      }
      db.collection("serverConfig").document("live").set(updates, SetOptions.merge()).awaitResult()
      Result.success(Unit)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      FirestoreErrorHandler.logFirestoreError(e, OperationType.WRITE, path)
      Result.failure(e)
    }
  }
}
