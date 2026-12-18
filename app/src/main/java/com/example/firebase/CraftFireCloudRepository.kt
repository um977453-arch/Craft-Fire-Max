package com.example.firebase

import android.content.Context
import androidx.annotation.Keep
import com.example.R
import com.google.firebase.Timestamp
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.IgnoreExtraProperties
import com.google.firebase.firestore.MetadataChanges
import com.google.firebase.firestore.ServerTimestamp
import com.google.firebase.firestore.snapshots
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlin.math.abs

@Keep
@IgnoreExtraProperties
data class PlayerCareerStats(
  val matchesPlayed: Long = 0L,
  val totalKills: Long = 0L,
  val totalBooyahs: Long = 0L,
)

@Keep
@IgnoreExtraProperties
data class PlayerCharConfig(
  val callsign: String = "Survivor",
  val baseCharacterId: String = "sigma",
  val modelId: String = "sigma",
  val glooSkin: String = "default",
  val parachuteSkin: String = "default",
  val profileAvatarId: String = "default",
  val profileBannerId: String = "default",
  val primaryColor: String = "#f59e0b",
  val secondaryColor: String = "#0f172a",
  val accentColor: String = "#38bdf8",
)

@Keep
@IgnoreExtraProperties
data class PlayerCloudSummary(
  val uid: String = "",
  val gameUid: String = "",
  val callsign: String = "",
  val bio: String = "",
  val gold: Long = 0L,
  val diamonds: Long = 0L,
  val ppTokens: Long = 0L,
  val level: Long = 1L,
  val rankPoints: Long = 1000L,
  val booyahXp: Long = 0L,
  val brMatchesPlayed: Long = 0L,
  val elitePassUnlocked: Boolean = false,
  val ytSubClaimed: Boolean = false,
  val spBadge: Boolean = false,
  val likes: Long = 0L,
  val claimedPassTiers: List<Long> = emptyList(),
  val ownedItems: List<String> = emptyList(),
  val claimedDays: List<Long> = emptyList(),
  val claimedMail: List<String> = emptyList(),
  val careerStats: PlayerCareerStats = PlayerCareerStats(),
  val charConfig: PlayerCharConfig = PlayerCharConfig(),
  @ServerTimestamp val createdAt: Timestamp? = null,
  @ServerTimestamp val updatedAt: Timestamp? = null,
)

class CraftFireCloudRepository(private val db: FirebaseFirestore) {

  constructor(context: Context) : this(
    FirebaseFirestore.getInstance(
      context.applicationContext.getString(R.string.firestore_database_id),
    ),
  )

  fun observePlayerAccount(userId: String): Flow<PlayerCloudSummary?> {
    val path = "players/$userId"
    return db
      .collection("players")
      .document(userId)
      .snapshots(MetadataChanges.INCLUDE)
      .map { snapshot ->
        if (!snapshot.exists()) {
          null
        } else {
          snapshot.toObject(PlayerCloudSummary::class.java)
        }
      }
      .catch { cause ->
        if (cause is CancellationException) {
          throw cause
        }
        val msg = FirestoreErrorHandler.logFirestoreError(cause, OperationType.GET, path)
        throw IllegalStateException(msg, cause)
      }
  }

  suspend fun ensurePlayerProfile(userId: String, preferredCallsign: String): Result<Unit> {
    val path = "players/$userId"
    return try {
      val docRef = db.collection("players").document(userId)
      val existing = docRef.get().awaitResult()
      if (!existing.exists()) {
        val safeCallsign =
          preferredCallsign
            .trim()
            .ifBlank { "Survivor" }
            .take(24)
        val payload = buildInitialPlayerPayload(userId, safeCallsign)
        docRef.set(payload).awaitResult()
      } else {
        docRef.update("updatedAt", FieldValue.serverTimestamp()).awaitResult()
      }
      Result.success(Unit)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      FirestoreErrorHandler.logFirestoreError(e, OperationType.WRITE, path)
      Result.failure(e)
    }
  }

  private fun buildInitialPlayerPayload(userId: String, callsign: String): Map<String, Any> {
    val hash = abs(userId.hashCode().toLong())
    val gameUid = (100_000_000L + (hash % 899_999_999L)).toString()
    return mapOf(
      "uid" to userId,
      "gameUid" to gameUid,
      "callsign" to callsign,
      "bio" to "Craft Fire Survivor",
      "gold" to 1500L,
      "diamonds" to 100L,
      "ppTokens" to 0L,
      "level" to 1L,
      "rankPoints" to 1000L,
      "booyahXp" to 0L,
      "brMatchesPlayed" to 0L,
      "elitePassUnlocked" to false,
      "ytSubClaimed" to false,
      "spBadge" to false,
      "likes" to 0L,
      "claimedPassTiers" to emptyList<Long>(),
      "ownedItems" to listOf("sigma"),
      "claimedDays" to emptyList<Long>(),
      "claimedMail" to emptyList<String>(),
      "careerStats" to mapOf(
        "matchesPlayed" to 0L,
        "totalKills" to 0L,
        "totalBooyahs" to 0L,
      ),
      "charConfig" to mapOf(
        "callsign" to callsign,
        "baseCharacterId" to "sigma",
        "modelId" to "sigma",
        "glooSkin" to "default",
        "parachuteSkin" to "default",
        "profileAvatarId" to "default",
        "profileBannerId" to "default",
        "primaryColor" to "#f59e0b",
        "secondaryColor" to "#0f172a",
        "accentColor" to "#38bdf8",
      ),
      "createdAt" to FieldValue.serverTimestamp(),
      "updatedAt" to FieldValue.serverTimestamp(),
    )
  }
}
