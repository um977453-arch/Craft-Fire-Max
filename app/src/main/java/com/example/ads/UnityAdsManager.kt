package com.example.ads

import android.app.Activity
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.example.R
import com.unity3d.ads.IUnityAdsInitializationListener
import com.unity3d.ads.IUnityAdsLoadListener
import com.unity3d.ads.IUnityAdsShowListener
import com.unity3d.ads.UnityAds
import com.unity3d.ads.UnityAdsShowOptions

data class UnityRewardOutcome(
  val completed: Boolean,
  val silver: Int = 0,
  val gold: Int = 0,
  val placementId: String = "",
  val errorMessage: String? = null,
)

object UnityAdsManager {
  private const val TAG = "CraftFireUnityAds"
  private const val REWARD_SILVER = 250
  private const val REWARD_GOLD = 10

  private val mainHandler = Handler(Looper.getMainLooper())

  @Volatile private var initialized = false
  @Volatile private var initializing = false
  @Volatile private var loadedPlacement: String? = null
  @Volatile private var isShowing = false

  fun initialize(context: Context) {
    val appContext = context.applicationContext
    if (initialized || initializing) return
    val gameId = appContext.getString(R.string.unity_game_id)
    val primaryPlacement = appContext.getString(R.string.unity_rewarded_placement)
    val fallbackPlacement = appContext.getString(R.string.unity_rewarded_fallback_placement)
    initializing = true

    runCatching {
        UnityAds.initialize(
          appContext,
          gameId,
          false,
          object : IUnityAdsInitializationListener {
            override fun onInitializationComplete() {
              initializing = false
              initialized = true
              Log.i(TAG, "Unity Ads initialized for gameId=$gameId")
              preloadPlacement(primaryPlacement, fallbackPlacement)
            }

            override fun onInitializationFailed(
              error: UnityAds.UnityAdsInitializationError?,
              message: String?,
            ) {
              initializing = false
              initialized = false
              Log.w(TAG, "Unity Ads init failed: $error - $message")
            }
          },
        )
      }
      .onFailure { err ->
        initializing = false
        Log.e(TAG, "Unity Ads initialize exception", err)
      }
  }

  fun isRewardedReady(): Boolean = initialized && loadedPlacement != null

  private fun preloadPlacement(primaryPlacement: String, fallbackPlacement: String) {
    if (!initialized) return
    UnityAds.load(
      primaryPlacement,
      object : IUnityAdsLoadListener {
        override fun onUnityAdsAdLoaded(placementId: String?) {
          loadedPlacement = placementId ?: primaryPlacement
          Log.i(TAG, "Loaded rewarded placement: $loadedPlacement")
        }

        override fun onUnityAdsFailedToLoad(
          placementId: String?,
          error: UnityAds.UnityAdsLoadError?,
          message: String?,
        ) {
          Log.w(TAG, "Failed loading $placementId: $error - $message")
          if (placementId == primaryPlacement && fallbackPlacement != primaryPlacement) {
            UnityAds.load(
              fallbackPlacement,
              object : IUnityAdsLoadListener {
                override fun onUnityAdsAdLoaded(fbId: String?) {
                  loadedPlacement = fbId ?: fallbackPlacement
                  Log.i(TAG, "Loaded fallback rewarded placement: $loadedPlacement")
                }

                override fun onUnityAdsFailedToLoad(
                  fbId: String?,
                  fbErr: UnityAds.UnityAdsLoadError?,
                  fbMsg: String?,
                ) {
                  loadedPlacement = null
                  Log.w(TAG, "Fallback placement failed: $fbErr - $fbMsg")
                }
              },
            )
          } else {
            loadedPlacement = null
          }
        }
      },
    )
  }

  fun showRewardedAd(
    activity: Activity,
    onResult: (UnityRewardOutcome) -> Unit,
  ) {
    mainHandler.post {
      if (isShowing) {
        onResult(UnityRewardOutcome(completed = false, errorMessage = "Ad is already playing."))
        return@post
      }

      val primaryPlacement = activity.getString(R.string.unity_rewarded_placement)
      val fallbackPlacement = activity.getString(R.string.unity_rewarded_fallback_placement)

      if (!initialized) {
        initialize(activity.applicationContext)
      }

      val readyPlacement = loadedPlacement
      if (readyPlacement != null) {
        displayPlacement(activity, readyPlacement, primaryPlacement, fallbackPlacement, onResult)
        return@post
      }

      var finished = false
      val timeoutRunnable = Runnable {
        if (!finished) {
          finished = true
          onResult(
            UnityRewardOutcome(
              completed = false,
              errorMessage = "Rewarded video timed out loading. Please check internet connection.",
            ),
          )
        }
      }
      mainHandler.postDelayed(timeoutRunnable, 12_000L)

      UnityAds.load(
        primaryPlacement,
        object : IUnityAdsLoadListener {
          override fun onUnityAdsAdLoaded(placementId: String?) {
            if (finished) return
            finished = true
            mainHandler.removeCallbacks(timeoutRunnable)
            val target = placementId ?: primaryPlacement
            loadedPlacement = target
            displayPlacement(activity, target, primaryPlacement, fallbackPlacement, onResult)
          }

          override fun onUnityAdsFailedToLoad(
            placementId: String?,
            error: UnityAds.UnityAdsLoadError?,
            message: String?,
          ) {
            if (finished) return
            UnityAds.load(
              fallbackPlacement,
              object : IUnityAdsLoadListener {
                override fun onUnityAdsAdLoaded(fbId: String?) {
                  if (finished) return
                  finished = true
                  mainHandler.removeCallbacks(timeoutRunnable)
                  val target = fbId ?: fallbackPlacement
                  loadedPlacement = target
                  displayPlacement(activity, target, primaryPlacement, fallbackPlacement, onResult)
                }

                override fun onUnityAdsFailedToLoad(
                  fbId: String?,
                  fbErr: UnityAds.UnityAdsLoadError?,
                  fbMsg: String?,
                ) {
                  if (finished) return
                  finished = true
                  mainHandler.removeCallbacks(timeoutRunnable)
                  onResult(
                    UnityRewardOutcome(
                      completed = false,
                      errorMessage = fbMsg ?: message ?: "No rewarded video available right now.",
                    ),
                  )
                }
              },
            )
          }
        },
      )
    }
  }

  private fun displayPlacement(
    activity: Activity,
    placementId: String,
    primaryPlacement: String,
    fallbackPlacement: String,
    onResult: (UnityRewardOutcome) -> Unit,
  ) {
    isShowing = true
    loadedPlacement = null
    UnityAds.show(
      activity,
      placementId,
      UnityAdsShowOptions(),
      object : IUnityAdsShowListener {
        override fun onUnityAdsShowFailure(
          id: String?,
          error: UnityAds.UnityAdsShowError?,
          message: String?,
        ) {
          isShowing = false
          preloadPlacement(primaryPlacement, fallbackPlacement)
          onResult(
            UnityRewardOutcome(
              completed = false,
              placementId = id ?: placementId,
              errorMessage = message ?: "Unable to display rewarded video.",
            ),
          )
        }

        override fun onUnityAdsShowStart(id: String?) {
          Log.i(TAG, "Rewarded ad started: $id")
        }

        override fun onUnityAdsShowClick(id: String?) = Unit

        override fun onUnityAdsShowComplete(
          id: String?,
          state: UnityAds.UnityAdsShowCompletionState?,
        ) {
          isShowing = false
          preloadPlacement(primaryPlacement, fallbackPlacement)
          if (state == UnityAds.UnityAdsShowCompletionState.COMPLETED) {
            onResult(
              UnityRewardOutcome(
                completed = true,
                silver = REWARD_SILVER,
                gold = REWARD_GOLD,
                placementId = id ?: placementId,
              ),
            )
          } else {
            onResult(
              UnityRewardOutcome(
                completed = false,
                placementId = id ?: placementId,
                errorMessage = "Watch the full video to claim Silver & Gold rewards.",
              ),
            )
          }
        }
      },
    )
  }
}
