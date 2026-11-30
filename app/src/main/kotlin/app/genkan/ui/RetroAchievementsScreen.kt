package app.genkan.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import app.genkan.cheevos.RaAccount
import app.genkan.cheevos.RaAccounts
import app.genkan.cheevos.RaSignIn
import app.genkan.cheevos.RetroAchievements
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

/** The RetroAchievements form: the name and password typed, and what the last sign-in said. */
data class RaForm(val user: String = "", val password: String = "", val message: String? = null, val busy: Boolean = false)

@HiltViewModel
class RetroAchievementsViewModel @Inject constructor(
    accounts: RaAccounts,
    private val signIn: RaSignIn,
) : ViewModel() {
    val account: StateFlow<RaAccount?> = accounts.account

    private val _form = MutableStateFlow(RaForm())
    val form: StateFlow<RaForm> = _form.asStateFlow()

    fun edit(change: (RaForm) -> RaForm) {
        _form.value = change(_form.value)
    }

    /** Signs in once: the password is sent and dropped, the token kept. */
    fun signIn() {
        val form = _form.value
        if (form.busy || form.user.isBlank() || form.password.isEmpty()) return
        _form.value = form.copy(busy = true, message = "Signing in…")
        viewModelScope.launch {
            val answer = signIn.signIn(form.user, form.password, RetroAchievements.userAgent(app.genkan.BuildConfig.VERSION_NAME, android.os.Build.VERSION.RELEASE))
            _form.value = RaForm(
                user = form.user,
                message = when (answer) {
                    is RetroAchievements.SignIn.Done -> "Signed in as ${answer.account.user}."
                    is RetroAchievements.SignIn.Refused -> "Not signed in: ${answer.reason}"
                },
            )
        }
    }

    fun signOut() {
        signIn.signOut()
        _form.value = RaForm(message = "Signed out: the token is forgotten.")
    }
}

/** Settings › Connections › RetroAchievements: sign in (the token kept, never the password), or out. */
@Composable
fun RetroAchievementsScreen(viewModel: RetroAchievementsViewModel) {
    val account by viewModel.account.collectAsStateWithLifecycle()
    val form by viewModel.form.collectAsStateWithLifecycle()
    val colors = MaterialTheme.colorScheme
    val firstField = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { firstField.requestFocus() } }
    Column(
        Modifier
            .fillMaxSize()
            .background(colors.background)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 48.dp, vertical = 32.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text("RetroAchievements", style = MaterialTheme.typography.displaySmall, color = colors.primary)
        Text(
            RetroAchievementsText.ABOUT,
            style = MaterialTheme.typography.bodyMedium,
            color = colors.onSurfaceVariant,
        )
        HintRow(Hints.form())
        Column(Modifier.widthIn(max = 820.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            val signedIn = account
            if (signedIn != null) {
                Text("Signed in as ${signedIn.user}.", style = MaterialTheme.typography.bodyLarge, color = colors.onBackground)
                ActionRow("Sign out", focused = null, onClick = viewModel::signOut, modifier = Modifier.focusRequester(firstField))
            } else {
                GenkanTextField(form.user, { v -> viewModel.edit { it.copy(user = v) } }, "RetroAchievements name", modifier = Modifier.focusRequester(firstField))
                GenkanTextField(form.password, { v -> viewModel.edit { it.copy(password = v) } }, "Password (sent once, never kept)", keyboardType = KeyboardType.Password)
                ActionRow(if (form.busy) "Signing in…" else "Sign in", focused = null, onClick = viewModel::signIn)
            }
        }
        form.message?.let { Text(it, style = MaterialTheme.typography.bodyLarge, color = colors.onBackground) }
    }
}

object RetroAchievementsText {
    const val ABOUT =
        "Achievements for games in the built-in player: unlocks are shown as they happen, and each game's list is in " +
            "its pause menu. Genkan keeps your name and the sign-in's token, never your password. Softcore only for now; " +
            "until RetroAchievements recognises Genkan, hardcore unlocks would be recorded as softcore anyway. " +
            "Test plays (device rounds) never sign in."
}
