package com.example.data.remote

import android.content.Context
import com.example.data.model.BioRewrite
import com.example.data.model.CopilotReply
import com.example.data.model.DatingPlatform
import com.example.data.model.HingePromptResult
import com.example.data.model.ProfileAuditResult
import com.example.data.model.UserBiography
import com.example.data.model.UserPhoto
import com.squareup.moshi.JsonDataException
import com.squareup.moshi.JsonEncodingException
import com.squareup.moshi.Moshi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.logging.HttpLoggingInterceptor
import retrofit2.Response
import retrofit2.Retrofit
import retrofit2.converter.moshi.MoshiConverterFactory
import java.io.EOFException
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit

class SuiterRemoteDataSource(
    private val baseUrlProvider: () -> String = { SuiterBackendConfig.buildConfigBaseUrl() },
    private val isDebug: Boolean = SuiterBackendConfig.isDebugBuild(),
    private val moshi: Moshi = Moshi.Builder().build(),
    private val okHttpClient: OkHttpClient = createDefaultOkHttpClient(isDebug),
    private val photoAttachmentHelper: PhotoAttachmentHelper = PhotoAttachmentHelper(),
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) {
    private val serviceLock = Any()

    @Volatile
    private var cachedNormalizedUrl: String? = null

    @Volatile
    private var cachedService: SuiterApiService? = null

    private val errorEnvelopeAdapter = moshi.adapter(ErrorEnvelopeDto::class.java)
    private val analyzeMetadataAdapter = moshi.adapter(AnalyzeMetadataDto::class.java)

    fun attachContext(context: Context) {
        photoAttachmentHelper.attachContext(context)
    }

    private fun resolveService(): BackendResult<SuiterApiService> {
        val rawUrl = baseUrlProvider()
        val normalizedUrl = SuiterBackendConfig.validateBaseUrl(rawUrl, isDebug)
            ?: return BackendResult.Error(
                code = "BACKEND_NOT_CONFIGURED",
                userMessage = "Suiter AI backend URL is not configured or invalid for this build.",
                retryable = false
            )

        val currentService = cachedService
        if (currentService != null && cachedNormalizedUrl == normalizedUrl) {
            return BackendResult.Success(currentService)
        }

        val created = synchronized(serviceLock) {
            val existing = cachedService
            if (existing != null && cachedNormalizedUrl == normalizedUrl) {
                existing
            } else {
                val retrofit = Retrofit.Builder()
                    .baseUrl(normalizedUrl)
                    .client(okHttpClient)
                    .addConverterFactory(MoshiConverterFactory.create(moshi))
                    .build()
                retrofit.create(SuiterApiService::class.java).also {
                    cachedNormalizedUrl = normalizedUrl
                    cachedService = it
                }
            }
        }
        return BackendResult.Success(created)
    }

    suspend fun checkHealth(): BackendResult<HealthResponseDto> {
        return executeApiCall(
            call = { service -> service.health() },
            mapper = { it }
        )
    }

    suspend fun analyzeProfile(
        photos: List<UserPhoto>,
        currentBio: String,
        platform: DatingPlatform,
        biography: UserBiography? = null
    ): BackendResult<ProfileAuditResult> {
        val cappedPhotos = photos.take(PhotoAttachmentHelper.MAX_PHOTOS)
        if (cappedPhotos.isEmpty()) {
            return BackendResult.Error(
                code = "VALIDATION_ERROR",
                userMessage = "Please add at least 1 photo before running a profile audit.",
                retryable = false
            )
        }

        val attachments = photoAttachmentHelper.prepareAttachments(cappedPhotos)

        val slots = cappedPhotos.mapIndexed { index, photo ->
            val attachment = attachments.getOrNull(index)
            PhotoSlotMetadataDto(
                index = index,
                detectedAspect = photo.detectedAspect.trim().ifEmpty { "Portrait" }.take(32),
                isEdited = photo.edits.isEdited,
                editBadges = photo.edits.summaryBadges().take(10).map { it.take(60) },
                hasImageAttachment = attachment?.hasImageAttachment == true
            )
        }

        val metadataDto = AnalyzeMetadataDto(
            platform = platform.name,
            currentBio = currentBio.trim().take(1500),
            biography = biography?.toContextDtoOrNull(),
            photoSlots = slots
        )

        val metadataJson = analyzeMetadataAdapter.toJson(metadataDto)
        val metadataPart = MultipartBody.Part.createFormData(
            "metadata",
            null,
            metadataJson.toRequestBody(JSON_MEDIA_TYPE)
        )

        val photoParts = attachments.mapNotNull { attachment ->
            val bytes = attachment.jpegBytes
            if (attachment.hasImageAttachment && bytes != null) {
                MultipartBody.Part.createFormData(
                    "photos",
                    "photo_${attachment.slotIndex}.jpg",
                    bytes.toRequestBody(JPEG_MEDIA_TYPE)
                )
            } else {
                null
            }
        }

        return executeApiCall(
            call = { service -> service.analyzeProfile(metadataPart, photoParts) },
            mapper = { it.toDomain() }
        )
    }

    suspend fun generateBioRewrites(
        originalBio: String,
        platform: DatingPlatform,
        biography: UserBiography? = null
    ): BackendResult<List<BioRewrite>> {
        val request = BioRewritesRequestDto(
            originalBio = originalBio.trim().take(1500),
            platform = platform.name,
            biography = biography?.toContextDtoOrNull()
        )
        return executeApiCall(
            call = { service -> service.generateBioRewrites(request) },
            mapper = { dto -> dto.rewrites.map { it.toDomain() } }
        )
    }

    suspend fun generateHingePrompts(
        bioText: String,
        biography: UserBiography? = null
    ): BackendResult<List<HingePromptResult>> {
        val request = HingePromptsRequestDto(
            bioText = bioText.trim().take(1500),
            biography = biography?.toContextDtoOrNull()
        )
        return executeApiCall(
            call = { service -> service.generateHingePrompts(request) },
            mapper = { dto -> dto.prompts.map { it.toDomain() } }
        )
    }

    suspend fun generateCopilotReplies(
        matchContext: String,
        isReplyMode: Boolean,
        tone: String? = null
    ): BackendResult<List<CopilotReply>> {
        val trimmedContext = matchContext.trim()
        if (trimmedContext.isEmpty()) {
            return BackendResult.Error(
                code = "VALIDATION_ERROR",
                userMessage = "Please enter a match prompt or message before generating replies.",
                retryable = false
            )
        }
        val request = CopilotRepliesRequestDto(
            matchContext = trimmedContext.take(1500),
            isReplyMode = isReplyMode,
            tone = tone?.trim()?.takeIf { it.isNotEmpty() }?.take(60)
        )
        return executeApiCall(
            call = { service -> service.generateCopilotReplies(request) },
            mapper = { dto -> dto.replies.map { it.toDomain() } }
        )
    }

    private suspend fun <DTO, DOMAIN> executeApiCall(
        call: suspend (SuiterApiService) -> Response<DTO>,
        mapper: (DTO) -> DOMAIN
    ): BackendResult<DOMAIN> {
        val service = when (val resolved = resolveService()) {
            is BackendResult.Success -> resolved.data
            is BackendResult.Error -> return resolved
        }

        return withContext(ioDispatcher) {
            try {
                val response = call(service)
                if (response.isSuccessful) {
                    val body = response.body()
                    if (body != null) {
                        BackendResult.Success(mapper(body))
                    } else {
                        BackendResult.Error(
                            code = "EMPTY_RESPONSE",
                            userMessage = "The server returned an empty response. Please try again.",
                            retryable = true,
                            httpStatus = response.code()
                        )
                    }
                } else {
                    parseHttpError(response)
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: SocketTimeoutException) {
                BackendResult.Error(
                    code = "TIMEOUT",
                    userMessage = "The request timed out. If the server is waking up, please wait a moment and retry.",
                    retryable = true
                )
            } catch (_: UnknownHostException) {
                BackendResult.Error(
                    code = "NETWORK_UNAVAILABLE",
                    userMessage = "Unable to reach the Suiter server. Check your internet connection and try again.",
                    retryable = true
                )
            } catch (_: ConnectException) {
                BackendResult.Error(
                    code = "NETWORK_UNAVAILABLE",
                    userMessage = "Could not connect to the Suiter server. Please check your connection and try again.",
                    retryable = true
                )
            } catch (_: JsonDataException) {
                BackendResult.Error(
                    code = "INVALID_RESPONSE",
                    userMessage = "Received an unexpected response format from the server. Please try again.",
                    retryable = true
                )
            } catch (_: JsonEncodingException) {
                BackendResult.Error(
                    code = "INVALID_RESPONSE",
                    userMessage = "Received malformed JSON from the server. Please try again.",
                    retryable = true
                )
            } catch (_: EOFException) {
                BackendResult.Error(
                    code = "INVALID_RESPONSE",
                    userMessage = "The server closed the response early. Please try again.",
                    retryable = true
                )
            } catch (_: IOException) {
                BackendResult.Error(
                    code = "NETWORK_ERROR",
                    userMessage = "Network communication failed. Please check your connection and try again.",
                    retryable = true
                )
            }
        }
    }

    private fun parseHttpError(response: Response<*>): BackendResult.Error {
        val status = response.code()
        val rawBody = try {
            response.errorBody()?.string()
        } catch (_: Throwable) {
            null
        }

        val parsedEnvelope = if (!rawBody.isNullOrBlank()) {
            try {
                errorEnvelopeAdapter.fromJson(rawBody)
            } catch (_: Throwable) {
                null
            }
        } else {
            null
        }

        if (parsedEnvelope != null) {
            return BackendResult.Error(
                code = parsedEnvelope.error.code.ifBlank { defaultErrorCode(status) },
                userMessage = parsedEnvelope.error.message.ifBlank { defaultErrorMessage(status) },
                retryable = parsedEnvelope.error.retryable,
                httpStatus = status
            )
        }

        return BackendResult.Error(
            code = defaultErrorCode(status),
            userMessage = defaultErrorMessage(status),
            retryable = status == 429 || status >= 500,
            httpStatus = status
        )
    }

    private fun defaultErrorCode(status: Int): String = when (status) {
        400 -> "VALIDATION_ERROR"
        401 -> "UNAUTHORIZED"
        413 -> "PAYLOAD_TOO_LARGE"
        415 -> "UNSUPPORTED_MEDIA_TYPE"
        429 -> "RATE_LIMITED"
        502 -> "PROVIDER_BAD_RESPONSE"
        503 -> "PROVIDER_UNAVAILABLE"
        else -> if (status >= 500) "INTERNAL_ERROR" else "HTTP_$status"
    }

    private fun defaultErrorMessage(status: Int): String = when (status) {
        400 -> "Your request could not be validated. Please check your inputs and try again."
        401 -> "Authentication failed for the Suiter AI service."
        413 -> "The uploaded photos or text exceeded the maximum size limit."
        415 -> "One or more selected files use an unsupported image format."
        429 -> "Too many requests right now. Please wait a moment and retry."
        502, 503 -> "Suiter AI is temporarily unavailable. Please try again shortly."
        else -> "Server request failed (HTTP $status). Please try again."
    }

    companion object {
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private val JPEG_MEDIA_TYPE = "image/jpeg".toMediaType()

        fun createDefaultOkHttpClient(isDebug: Boolean): OkHttpClient {
            val logging = HttpLoggingInterceptor().apply {
                level = if (isDebug) {
                    HttpLoggingInterceptor.Level.BASIC
                } else {
                    HttpLoggingInterceptor.Level.NONE
                }
            }
            return OkHttpClient.Builder()
                .connectTimeout(15, TimeUnit.SECONDS)
                .writeTimeout(30, TimeUnit.SECONDS)
                .readTimeout(75, TimeUnit.SECONDS)
                .callTimeout(90, TimeUnit.SECONDS)
                .addInterceptor(logging)
                .build()
        }
    }
}
