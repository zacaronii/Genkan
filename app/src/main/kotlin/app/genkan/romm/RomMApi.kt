// Adapted from Argosy Launcher (GPL-3.0) @ 3480817: app/src/main/kotlin/com/nendo/argosy/data/remote/romm/RomMApi.kt
// Trimmed to the endpoints Genkan uses; saves, music, collections and streaming are left out.
package app.genkan.romm

import okhttp3.ResponseBody
import retrofit2.Call
import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.Header
import retrofit2.http.Headers
import retrofit2.http.POST
import retrofit2.http.Part
import retrofit2.http.Multipart
import retrofit2.http.Path
import retrofit2.http.Query
import retrofit2.http.QueryMap
import retrofit2.http.Streaming

interface RomMApi {

    @GET("api/heartbeat")
    suspend fun heartbeat(): Response<RomMHeartbeatResponse>

    @POST("api/client-tokens/exchange")
    suspend fun exchangePairingCode(
        @Body body: RomMPairingExchangeRequest
    ): Response<RomMPairingExchangeResponse>

    @POST("api/auth/device/init")
    suspend fun deviceAuthInit(
        @Body body: RomMDeviceAuthInitRequest
    ): Response<RomMDeviceAuthInitResponse>

    @POST("api/auth/device/token")
    suspend fun deviceAuthToken(
        @Body body: RomMDeviceAuthTokenRequest
    ): Response<RomMDeviceAuthTokenResponse>

    @GET("api/users/me")
    suspend fun getCurrentUser(): Response<RomMUser>

    @GET("api/platforms")
    suspend fun getPlatforms(): Response<List<RomMPlatform>>

    @GET("api/roms")
    suspend fun getRoms(
        @QueryMap params: Map<String, String>
    ): Response<RomMRomPage>

    @GET("api/roms/{id}")
    suspend fun getRom(
        @Path("id") romId: Long
    ): Response<RomMRom>

    @GET("api/firmware")
    suspend fun getFirmware(@Query("platform_id") platformId: Long): Response<List<RomMFirmware>>

    @Streaming
    @GET("api/firmware/{id}/content/{fileName}")
    suspend fun downloadFirmware(@Path("id") firmwareId: Long, @Path("fileName") fileName: String): Response<ResponseBody>

    @Streaming
    @Headers("Accept-Encoding: identity")
    @GET("api/roms/{id}/content/{fileName}")
    fun downloadRomCall(
        @Path("id") romId: Long,
        @Path("fileName", encoded = true) fileName: String,
        @Header("Range") range: String? = null,
        @Query("file_ids") fileIds: String? = null,
        @Header("If-Range") ifRange: String? = null
    ): Call<ResponseBody>

    @POST("api/devices")
    suspend fun registerDevice(
        @Body body: RomMDeviceRegistration
    ): Response<RomMDeviceRegistrationResponse>

    @POST("api/play-sessions")
    suspend fun ingestPlaySessions(
        @Body body: RomMPlaySessionIngestPayload
    ): Response<RomMPlaySessionIngestResponse>

    /**
     * Sessions the server holds, scoped to the calling device unless [deviceId] names another
     * of the account's devices. Pages by [offset]; the server default limit is 50.
     */
    @GET("api/play-sessions")
    suspend fun getPlaySessions(
        @Query("rom_id") romId: Long? = null,
        @Query("device_id") deviceId: String? = null,
        @Query("start_after") startAfter: String? = null,
        @Query("end_before") endBefore: String? = null,
        @Query("limit") limit: Int = 50,
        @Query("offset") offset: Int = 0
    ): Response<List<RomMPlaySession>>

    // Device sync (saves). Negotiate once per play session, never in a loop.

    @GET("api/saves")
    suspend fun getSaves(@Query("rom_id") romId: Long, @Query("slot") slot: String? = null): Response<List<RomMSave>>

    @POST("api/sync/negotiate")
    suspend fun negotiateSync(@Body body: RomMNegotiatePayload): Response<RomMNegotiateResponse>

    @POST("api/sync/sessions/{session_id}/complete")
    suspend fun completeSync(@Path("session_id") sessionId: Long, @Body body: RomMSyncCompletePayload): Response<ResponseBody>

    @Multipart
    @POST("api/saves")
    suspend fun uploadSave(
        @Query("rom_id") romId: Long,
        @Query("emulator") emulator: String?,
        @Query("slot") slot: String?,
        @Query("device_id") deviceId: String?,
        @Query("content_hash") contentHash: String?,
        @Query("session_id") sessionId: Long?,
        @Part saveFile: okhttp3.MultipartBody.Part,
        /** True replaces the slot's newest save even if this device didn't see it (a conflict settled for the device's copy). */
        @Query("overwrite") overwrite: Boolean? = null,
    ): Response<RomMSave>

    @Streaming
    @GET("api/saves/{id}/content")
    suspend fun downloadSave(
        @Path("id") saveId: Long,
        @Query("device_id") deviceId: String?,
        @Query("session_id") sessionId: Long?,
        /**
         * True (RomM's default) has RomM record the device as in step before it sends the first byte.
         * Genkan says so itself once the save is in place ([confirmSaveDownloaded]).
         */
        @Query("optimistic") optimistic: Boolean = false,
    ): Response<ResponseBody>

    @POST("api/saves/{id}/downloaded")
    suspend fun confirmSaveDownloaded(@Path("id") saveId: Long, @Body body: RomMDownloadedPayload): Response<ResponseBody>

    /** A rom's save states (RomM keeps them per rom and emulator folder, with no slots). */
    @GET("api/states")
    suspend fun getStates(@Query("rom_id") romId: Long): Response<List<RomMSaveState>>

    @Multipart
    @POST("api/states")
    suspend fun uploadState(
        @Query("rom_id") romId: Long,
        @Query("emulator") emulator: String,
        @Part stateFile: okhttp3.MultipartBody.Part,
    ): Response<RomMSaveState>

    /** Replaces a state's file. */
    @Multipart
    @retrofit2.http.PUT("api/states/{id}")
    suspend fun updateState(@Path("id") stateId: Long, @Part stateFile: okhttp3.MultipartBody.Part): Response<RomMSaveState>

    @Streaming
    @GET("api/states/{id}/content")
    suspend fun downloadState(@Path("id") stateId: Long): Response<ResponseBody>
}
