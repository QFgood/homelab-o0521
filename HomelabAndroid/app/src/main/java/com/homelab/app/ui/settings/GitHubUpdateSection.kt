package com.homelab.app.ui.settings

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.homelab.app.BuildConfig
import com.homelab.app.R
import com.homelab.app.data.update.GitHubUpdate
import com.homelab.app.data.update.GitHubUpdates
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

sealed interface AppUpdateState {
    data object Idle : AppUpdateState
    data object Checking : AppUpdateState
    data class Checked(val update: GitHubUpdate) : AppUpdateState
    data class Error(@StringRes val message: Int) : AppUpdateState
}

@HiltViewModel
class GitHubUpdateViewModel @Inject constructor(private val updates: GitHubUpdates) : ViewModel() {
    private val _state = MutableStateFlow<AppUpdateState>(AppUpdateState.Idle)
    val state = _state.asStateFlow()

    fun check() {
        if (_state.value == AppUpdateState.Checking) return
        _state.value = AppUpdateState.Checking
        viewModelScope.launch {
            _state.value = try {
                AppUpdateState.Checked(updates.check())
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                AppUpdateState.Error(R.string.github_update_error)
            }
        }
    }
}

@Composable
fun GitHubUpdateSection(viewModel: GitHubUpdateViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var browserFailed by rememberSaveable { mutableStateOf(false) }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainer
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.github_update_title), style = MaterialTheme.typography.titleMedium)
            Text(BuildConfig.GITHUB_UPDATE_REPOSITORY, style = MaterialTheme.typography.bodySmall)
            when (val current = state) {
                AppUpdateState.Idle -> Unit
                AppUpdateState.Checking -> Text(stringResource(R.string.github_update_checking))
                is AppUpdateState.Error -> Text(stringResource(current.message), color = MaterialTheme.colorScheme.error)
                is AppUpdateState.Checked -> when (val update = current.update) {
                    GitHubUpdate.UpToDate -> Text(stringResource(R.string.github_update_current))
                    GitHubUpdate.NoRelease -> Text(stringResource(R.string.github_update_no_release))
                    is GitHubUpdate.Available -> {
                        Text(stringResource(R.string.github_update_found, update.tag))
                        Button(onClick = {
                            browserFailed = try {
                                val intent = Intent(Intent.ACTION_VIEW, Uri.parse(update.downloadUrl.toString()))
                                    .addCategory(Intent.CATEGORY_BROWSABLE)
                                context.startActivity(intent)
                                false
                            } catch (_: ActivityNotFoundException) {
                                true
                            } catch (_: SecurityException) {
                                true
                            }
                        }) {
                            Text(stringResource(R.string.github_update_download))
                        }
                        if (browserFailed) {
                            Text(stringResource(R.string.github_update_browser_error), color = MaterialTheme.colorScheme.error)
                        }
                    }
                }
            }
            OutlinedButton(
                onClick = {
                    browserFailed = false
                    viewModel.check()
                },
                enabled = state != AppUpdateState.Checking
            ) {
                Text(stringResource(R.string.github_update_check))
            }
        }
    }
}
