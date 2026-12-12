package app.genkan.romm

import android.os.Build
import android.util.Log
import app.genkan.BuildConfig
import com.squareup.moshi.Moshi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers

sealed class RomMState {
    data object Loading : RomMState()
    data object SignedOut : RomMState()
    data object Connecting : RomMState()
    data class AwaitingApproval(val userCode: String, val verificationUrl: String) : RomMState()
    data class SignedIn(val account: RomMAccount) : RomMState()
    data class Failed(val message: String) : RomMState()
}

/**
 * A pairing code as RomM compares it: its letters and digits in capitals. RomM shows the 8
 * characters with a dash in the middle; typed with it, with spaces or in small letters, it's the same.
 */
internal fun pairingCode(typed: String): String = typed.filter(Char::isLetterOrDigit).uppercase()

/** Owns the RomM sign-in: both login flows, the stored account, and the authenticated API. */
@Singleton
class RomMSession @Inject constructor(
    private val store: RomMAccountStore,
    private val httpClient: OkHttpClient,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _state = MutableStateFlow<RomMState>(RomMState.Loading)
    val state: StateFlow<RomMState> = _state.asStateFlow()
    private val _signedOut = kotlinx.coroutines.flow.MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    /** Each time the user signs out: what was kept for the account (its art) goes too. */
    val signedOut: kotlinx.coroutines.flow.SharedFlow<Unit> = _signedOut

    @Volatile private var account: RomMAccount? = null
    @Volatile private var api: RomMApi? = null
    private var loginJob: Job? = null

    init {
        scope.launch {
            val saved = store.current()
            activate(saved)
        }
    }

    /** Base URL and token for same-origin image requests; null while signed out. */
    fun credentials(): Pair<String, String>? = account?.let { it.baseUrl to it.token }

    fun api(): RomMApi? = api

    fun currentAccount(): RomMAccount? = account

    /**
     * This install's RomM device id, which play sessions are filed under. Sign-ins that came back
     * without one (a failed registration) register on first use.
     */
    suspend fun deviceId(): String? {
        val current = account ?: return null
        current.deviceId?.let { return it }
        val api = api ?: return null
        val id = registerDevice(api) ?: return null
        val updated = current.copy(deviceId = id)
        store.save(updated)
        account = updated
        return id
    }

    /**
     * Device-code login (RFC 8628): show [RomMState.AwaitingApproval]'s code, the user approves it
     * in the RomM web UI, and the poll loop picks up the token.
     */
    fun startDeviceLogin(serverInput: String) {
        loginJob?.cancel()
        loginJob = scope.launch {
            _state.value = RomMState.Connecting
            val baseUrl = RomMApiFactory.normalizeBaseUrl(serverInput)
            val anonymous = anonymous(baseUrl, serverInput) ?: return@launch
            val capabilities = probe(anonymous) ?: return@launch
            if (!capabilities.supportsDeviceAuth) {
                fail("RomM ${capabilities.serverVersion} has no device login; use a pairing code")
                return@launch
            }
            val init = try {
                anonymous.deviceAuthInit(
                    RomMDeviceAuthInitRequest(
                        clientDeviceIdentifier = store.clientDeviceIdentifier(),
                        name = "Genkan on ${Build.MODEL}",
                        clientVersion = BuildConfig.VERSION_NAME,
                        requestedScopes = SCOPES,
                    )
                )
            } catch (e: Exception) {
                fail(e.message ?: "Could not reach $baseUrl"); return@launch
            }
            val body = init.body()
            if (!init.isSuccessful || body == null) {
                fail(if (init.code() == 429) "Too many attempts, try again later" else "Login failed (${init.code()})")
                return@launch
            }
            _state.value = RomMState.AwaitingApproval(
                userCode = body.userCode,
                verificationUrl = RomMApiFactory.assetUrl(baseUrl, body.verificationPathComplete) ?: baseUrl,
            )
            var deviceId: String? = null
            val outcome = pollDeviceAuthUntilResolved(body.interval, body.expiresIn) {
                pollOnce(anonymous, body.deviceCode) { deviceId = it }
            }
            when (outcome) {
                is DeviceAuthOutcome.Approved -> finishLogin(baseUrl, outcome.token, deviceId, capabilities)
                DeviceAuthOutcome.Denied -> fail("Login was denied in RomM")
                DeviceAuthOutcome.Expired -> fail("The code expired; try again")
                is DeviceAuthOutcome.Failed -> fail(outcome.message)
            }
        }
    }

    /** Pairing-code login: the 8-character code from RomM's "Client API tokens" page. */
    fun loginWithPairingCode(serverInput: String, code: String) {
        loginJob?.cancel()
        loginJob = scope.launch {
            _state.value = RomMState.Connecting
            val baseUrl = RomMApiFactory.normalizeBaseUrl(serverInput)
            val anonymous = anonymous(baseUrl, serverInput) ?: return@launch
            val capabilities = probe(anonymous) ?: return@launch
            val response = try {
                anonymous.exchangePairingCode(RomMPairingExchangeRequest(pairingCode(code)))
            } catch (e: Exception) {
                fail(e.message ?: "Could not reach $baseUrl"); return@launch
            }
            val body = response.body()
            if (!response.isSuccessful || body == null) {
                fail("That code was not accepted (${response.code()})"); return@launch
            }
            val deviceId = registerDevice(RomMApiFactory.create(baseUrl, body.rawToken, httpClient))
            finishLogin(baseUrl, body.rawToken, deviceId, capabilities)
        }
    }

    fun cancelLogin() {
        loginJob?.cancel()
        _state.value = RomMState.SignedOut
    }

    /**
     * RomM answered 401 to a signed-in request: the token was revoked or expired on the server.
     * Forget it and send the user back to the login screen with the reason.
     */
    fun onUnauthorized() {
        if (account == null) return
        loginJob?.cancel()
        scope.launch {
            store.clear()
            account = null
            api = null
            fail("RomM no longer accepts this device's sign-in. Sign in again.")
        }
    }

    fun signOut() {
        loginJob?.cancel()
        scope.launch {
            store.clear()
            activate(null)
            _signedOut.emit(Unit)
        }
    }

    /** RomM's API before sign-in, or null (and the sign-in failed) when [typed] isn't an address. */
    private fun anonymous(baseUrl: String, typed: String): RomMApi? = try {
        RomMApiFactory.create(baseUrl, null, httpClient)
    } catch (e: IllegalArgumentException) {
        fail("\"${typed.trim()}\" isn't an address Genkan can use")
        null
    }

    private suspend fun probe(anonymous: RomMApi): RomMCapabilities? {
        val heartbeat = try {
            anonymous.heartbeat().body()
        } catch (e: Exception) {
            fail(e.message ?: "Could not reach the server"); return null
        }
        val capabilities = RomMCapabilities.from(heartbeat?.version)
        if (!capabilities.isSupportedVersion) {
            fail("Genkan needs RomM ${RomMCapabilities.MIN_SUPPORTED_VERSION} or newer (found ${heartbeat?.version ?: "none"})")
            return null
        }
        return capabilities
    }

    private suspend fun pollOnce(api: RomMApi, deviceCode: String, onDeviceId: (String) -> Unit): DeviceAuthPoll = try {
        val response = api.deviceAuthToken(RomMDeviceAuthTokenRequest(deviceCode))
        val body = response.body()
        if (response.isSuccessful && body != null) {
            onDeviceId(body.deviceId)
            DeviceAuthPoll.Approved(body.accessToken)
        } else {
            when (parseDetail(response.errorBody()?.string())) {
                "authorization_pending" -> DeviceAuthPoll.Pending
                "slow_down" -> DeviceAuthPoll.SlowDown
                "access_denied" -> DeviceAuthPoll.Denied
                "expired_token" -> DeviceAuthPoll.Expired
                else -> DeviceAuthPoll.Failed("Login failed (${response.code()})")
            }
        }
    } catch (e: Exception) {
        DeviceAuthPoll.Failed(e.message ?: "Connection failed")
    }

    private suspend fun registerDevice(api: RomMApi): String? = try {
        api.registerDevice(
            RomMDeviceRegistration(name = "Genkan on ${Build.MODEL}", clientVersion = BuildConfig.VERSION_NAME)
        ).body()?.deviceId
    } catch (e: Exception) {
        Log.w(TAG, "Device registration failed: ${e.message}")
        null
    }

    private suspend fun finishLogin(baseUrl: String, token: String, deviceId: String?, capabilities: RomMCapabilities) {
        val authed = RomMApiFactory.create(baseUrl, token, httpClient)
        val user = try {
            authed.getCurrentUser().body()
        } catch (e: Exception) {
            null
        }
        if (user == null) {
            fail("Signed in, but RomM did not return the user"); return
        }
        val account = RomMAccount(
            baseUrl = baseUrl,
            token = token,
            deviceId = deviceId,
            userId = user.id,
            username = user.username,
            serverVersion = capabilities.serverVersion,
        )
        store.save(account)
        activate(account)
        Log.i(TAG, "Signed in to $baseUrl as ${user.username}, device $deviceId")
    }

    private fun activate(saved: RomMAccount?) {
        account = saved
        api = saved?.let { RomMApiFactory.create(it.baseUrl, it.token, httpClient) }
        _state.value = saved?.let { RomMState.SignedIn(it) } ?: RomMState.SignedOut
    }

    private fun fail(message: String) {
        Log.w(TAG, message)
        _state.value = RomMState.Failed(message)
    }

    companion object {
        private const val TAG = "RomMSession"

        /**
         * What Genkan needs: browse and download, covers, its device record, play sessions, and
         * the BIOS files the built-in player boots with.
         */
        val SCOPES = listOf(
            "me.read", "roms.read", "platforms.read", "assets.read", "assets.write",
            "devices.read", "devices.write", "roms.user.read", "roms.user.write", "firmware.read",
        )

        private val detailAdapter = Moshi.Builder().build().adapter(RomMDetailResponse::class.java)

        /** RFC 8628 error codes arrive as {"detail": "authorization_pending"}. */
        fun parseDetail(body: String?): String? = try {
            body?.let { detailAdapter.fromJson(it)?.detail }
        } catch (_: Exception) {
            null
        }
    }
}
