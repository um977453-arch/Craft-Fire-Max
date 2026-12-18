package com.example.ui

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AdminPanelSettings
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.CloudQueue
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.example.R
import com.example.firebase.CloudUiState
import com.example.firebase.CraftFireCloudRepository
import com.example.firebase.CraftFireCloudViewModel
import com.example.firebase.LiveServerConfig
import com.example.firebase.ServerConfigRepository
import com.example.firebase.isAuthorizedAdmin
import com.google.firebase.auth.FirebaseUser
import kotlinx.coroutines.launch

@Composable
fun CloudServerOverlay(
  currentUser: FirebaseUser?,
  serverConfig: LiveServerConfig,
  isSignInBusy: Boolean,
  onGoogleSignInClick: () -> Unit,
  onSignOutClick: () -> Unit,
  modifier: Modifier = Modifier,
) {
  if (currentUser == null) {
    Button(
      onClick = onGoogleSignInClick,
      enabled = !isSignInBusy,
      shape = RoundedCornerShape(24.dp),
      contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
      colors =
        ButtonDefaults.buttonColors(
          containerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.88f),
          contentColor = MaterialTheme.colorScheme.onSurface,
        ),
      modifier = modifier.heightIn(min = 48.dp).testTag("google_sign_in_button"),
    ) {
      if (isSignInBusy) {
        CircularProgressIndicator(
          strokeWidth = 2.dp,
          modifier = Modifier.size(16.dp),
        )
      } else {
        Icon(
          imageVector = Icons.Filled.CloudQueue,
          contentDescription = null,
          tint = MaterialTheme.colorScheme.primary,
          modifier = Modifier.size(18.dp),
        )
      }
      Spacer(modifier = Modifier.size(8.dp))
      Text(
        text = stringResource(R.string.cloud_sign_in_button),
        style = MaterialTheme.typography.labelMedium,
        fontWeight = FontWeight.Bold,
      )
    }
  } else {
    key(currentUser.uid) {
      AuthenticatedCloudServerControl(
        currentUser = currentUser,
        serverConfig = serverConfig,
        onSignOutClick = onSignOutClick,
        modifier = modifier,
      )
    }
  }
}

@Composable
private fun AuthenticatedCloudServerControl(
  currentUser: FirebaseUser,
  serverConfig: LiveServerConfig,
  onSignOutClick: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val context = LocalContext.current
  val coroutineScope = rememberCoroutineScope()
  val repository = remember(context) { CraftFireCloudRepository(context) }
  val serverConfigRepository = remember(context) { ServerConfigRepository(context) }
  val cloudViewModel: CraftFireCloudViewModel =
    viewModel(
      key = currentUser.uid,
      factory =
        viewModelFactory {
          initializer {
            CraftFireCloudViewModel(
              repository = repository,
              currentUserId = currentUser.uid,
            )
          }
        },
    )

  var showDialog by remember { mutableStateOf(false) }
  var adminToggleBusy by remember { mutableStateOf(false) }
  val isAdmin = isAuthorizedAdmin(currentUser)

  Button(
    onClick = { showDialog = true },
    shape = RoundedCornerShape(24.dp),
    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
    colors =
      ButtonDefaults.buttonColors(
        containerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.88f),
        contentColor = MaterialTheme.colorScheme.onSurface,
      ),
    modifier = modifier.heightIn(min = 48.dp).testTag("cloud_server_button"),
  ) {
    Icon(
      imageVector = Icons.Filled.CloudDone,
      contentDescription = null,
      tint = MaterialTheme.colorScheme.primary,
      modifier = Modifier.size(18.dp),
    )
    Spacer(modifier = Modifier.size(8.dp))
    Text(
      text = stringResource(R.string.cloud_server_button),
      style = MaterialTheme.typography.labelMedium,
      fontWeight = FontWeight.Bold,
    )
  }

  if (showDialog) {
    val uiState by cloudViewModel.uiState.collectAsStateWithLifecycle()
    val isSyncing by cloudViewModel.isSyncing.collectAsStateWithLifecycle()
    val syncError by cloudViewModel.syncError.collectAsStateWithLifecycle()

    Dialog(onDismissRequest = { showDialog = false }) {
      Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 8.dp,
        modifier = Modifier.fillMaxWidth().widthIn(max = 480.dp),
      ) {
        Column(
          modifier = Modifier.padding(20.dp).verticalScroll(rememberScrollState()),
          verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
          Text(
            text = stringResource(R.string.cloud_server_dialog_title),
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold,
          )
          ServerInfoRow(
            label = stringResource(R.string.cloud_server_project_label),
            value = stringResource(R.string.cloud_server_project_id),
          )
          ServerInfoRow(
            label = stringResource(R.string.cloud_server_database_label),
            value = stringResource(R.string.firestore_database_id),
          )
          ServerInfoRow(
            label = stringResource(R.string.cloud_server_account_label),
            value = currentUser.email ?: currentUser.uid,
          )

          HorizontalDivider()

          when (val state = uiState) {
            is CloudUiState.Loading -> {
              Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
              ) {
                CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(18.dp))
                Text(
                  text = stringResource(R.string.cloud_server_loading),
                  style = MaterialTheme.typography.bodyMedium,
                )
              }
            }
            is CloudUiState.Ready -> {
              val account = state.account
              if (account != null) {
                ServerInfoRow(
                  label = stringResource(R.string.cloud_server_player_label),
                  value = "${account.callsign} (ID: ${account.gameUid}) • Lv.${account.level}",
                )
                ServerInfoRow(
                  label = "Gold / Diamonds",
                  value = "${account.gold} Gold  |  ${account.diamonds} Diamonds",
                )
              } else {
                Text(
                  text = stringResource(R.string.cloud_server_no_profile),
                  style = MaterialTheme.typography.bodySmall,
                  color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
              }
            }
            is CloudUiState.Error -> {
              Text(
                text = state.message,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
              )
            }
          }

          if (isAdmin) {
            HorizontalDivider()
            Row(
              modifier = Modifier.fillMaxWidth(),
              horizontalArrangement = Arrangement.SpaceBetween,
              verticalAlignment = Alignment.CenterVertically,
            ) {
              Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.weight(1f),
              ) {
                Icon(
                  imageVector = Icons.Filled.AdminPanelSettings,
                  contentDescription = null,
                  tint = MaterialTheme.colorScheme.primary,
                  modifier = Modifier.size(20.dp),
                )
                Column {
                  Text(
                    text = stringResource(R.string.admin_server_online_label),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                  )
                  Text(
                    text =
                      if (serverConfig.serverOnline) stringResource(R.string.admin_server_on)
                      else stringResource(R.string.admin_server_off),
                    style = MaterialTheme.typography.bodySmall,
                    color =
                      if (serverConfig.serverOnline) MaterialTheme.colorScheme.primary
                      else MaterialTheme.colorScheme.error,
                  )
                }
              }
              Switch(
                checked = serverConfig.serverOnline,
                enabled = !adminToggleBusy,
                onCheckedChange = { checked ->
                  val email = currentUser.email ?: return@Switch
                  coroutineScope.launch {
                    adminToggleBusy = true
                    serverConfigRepository.setServerOnline(online = checked, adminEmail = email)
                      .onFailure { err ->
                        Toast.makeText(
                            context,
                            err.localizedMessage ?: "Failed to update server status",
                            Toast.LENGTH_SHORT,
                          )
                          .show()
                      }
                    adminToggleBusy = false
                  }
                },
                modifier = Modifier.testTag("admin_server_online_switch"),
              )
            }
          }

          if (syncError != null) {
            Text(
              text = syncError ?: "",
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.error,
            )
          }

          Row(
            modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
            verticalAlignment = Alignment.CenterVertically,
          ) {
            OutlinedButton(
              onClick = {
                showDialog = false
                onSignOutClick()
              },
              modifier = Modifier.heightIn(min = 48.dp).testTag("sign_out_button"),
            ) {
              Text(text = stringResource(R.string.cloud_server_sign_out_button))
            }

            Button(
              onClick = {
                val syncedText = context.getString(R.string.cloud_server_sync_success)
                cloudViewModel.syncProfile(
                  preferredCallsign = currentUser.displayName ?: "Survivor",
                  onSuccess = {
                    Toast.makeText(context, syncedText, Toast.LENGTH_SHORT).show()
                  },
                )
              },
              enabled = !isSyncing,
              modifier = Modifier.heightIn(min = 48.dp).testTag("sync_profile_button"),
            ) {
              if (isSyncing) {
                CircularProgressIndicator(
                  strokeWidth = 2.dp,
                  color = MaterialTheme.colorScheme.onPrimary,
                  modifier = Modifier.size(16.dp),
                )
              } else {
                Icon(
                  imageVector = Icons.Filled.Sync,
                  contentDescription = null,
                  modifier = Modifier.size(16.dp),
                )
              }
              Spacer(modifier = Modifier.size(6.dp))
              Text(text = stringResource(R.string.cloud_server_sync_button))
            }

            TextButton(
              onClick = { showDialog = false },
              modifier = Modifier.heightIn(min = 48.dp).testTag("close_cloud_dialog_button"),
            ) {
              Text(text = stringResource(R.string.cloud_server_close_button))
            }
          }
        }
      }
    }
  }
}

@Composable
private fun ServerInfoRow(label: String, value: String) {
  Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
    Text(
      text = label,
      style = MaterialTheme.typography.labelSmall,
      color = MaterialTheme.colorScheme.primary,
      fontWeight = FontWeight.SemiBold,
    )
    Text(
      text = value,
      style = MaterialTheme.typography.bodySmall,
      color = MaterialTheme.colorScheme.onSurface,
      maxLines = 2,
      overflow = TextOverflow.Ellipsis,
    )
  }
}
