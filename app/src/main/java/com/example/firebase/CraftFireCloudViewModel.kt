package com.example.firebase

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

sealed interface CloudUiState {
  data object Loading : CloudUiState
  data class Ready(val account: PlayerCloudSummary?) : CloudUiState
  data class Error(val message: String) : CloudUiState
}

class CraftFireCloudViewModel(
  private val repository: CraftFireCloudRepository,
  private val currentUserId: String,
) : ViewModel() {

  val uiState: StateFlow<CloudUiState> =
    repository
      .observePlayerAccount(currentUserId)
      .map<PlayerCloudSummary?, CloudUiState> { summary -> CloudUiState.Ready(summary) }
      .catch { cause ->
        if (cause is CancellationException) {
          throw cause
        }
        emit(CloudUiState.Error(cause.localizedMessage ?: "Unable to connect to Craft Fire cloud"))
      }
      .stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = CloudUiState.Loading,
      )

  private val _isSyncing = MutableStateFlow(false)
  val isSyncing: StateFlow<Boolean> = _isSyncing.asStateFlow()

  private val _syncError = MutableStateFlow<String?>(null)
  val syncError: StateFlow<String?> = _syncError.asStateFlow()

  fun syncProfile(preferredCallsign: String, onSuccess: () -> Unit = {}) {
    if (_isSyncing.value) return
    viewModelScope.launch {
      _isSyncing.value = true
      _syncError.value = null
      repository
        .ensurePlayerProfile(currentUserId, preferredCallsign)
        .onSuccess { onSuccess() }
        .onFailure { err ->
          _syncError.value = err.localizedMessage ?: "Failed to sync cloud profile"
        }
      _isSyncing.value = false
    }
  }
}
