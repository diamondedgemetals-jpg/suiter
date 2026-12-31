package com.suiter.backend.validation

import com.suiter.backend.errors.PayloadTooLargeException
import com.suiter.backend.errors.UnsupportedMediaTypeException
import com.suiter.backend.errors.ValidationException
import com.suiter.backend.models.*
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.content.MultiPartData
import io.ktor.http.content.PartData
import io.ktor.http.content.forEachPart
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.contentType
import io.ktor.server.request.receiveChannel
import io.ktor.server.request.receiveMultipart
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.readAvailable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.charset.StandardCharsets

data class UploadedPhoto(
    val slotIndex: Int,
    val mimeType: String,
    val bytes: ByteArray
)

data class ParsedProfileAnalyzeRequest(
    val metadata: ProfileAnalyzeMetadataDto,
    val platform: DatingPlatformDto,
    val attachedPhotos: List<UploadedPhoto>
)

data class ParsedPhotoEditRequest(
    val metadata: PhotoEditMetadataDto,
    val photo: UploadedPhoto
)

object RequestValidator {
    const val MAX_JSON_BYTES: Long = 65_536L
    const val MAX_METADATA_PART_BYTES: Long = 65_536L
    const val MAX_PHOTO_BYTES: Long = 2_097_152L
    const val MAX_MULTIPART_TOTAL_BYTES: Long = 10_485_760L
    const val MAX_PHOTOS_COUNT: Int = 6

    private val allowedImageContentTypes = setOf(
        "image/jpeg",
        "image/jpg",
        "image/png",
        "image/webp"
    )

    val lenientJson = Json {
        ignoreUnknownKeys = true
        isLenient = false
        explicitNulls = false
    }

    suspend inline fun <reified T> receiveBoundedJson(call: ApplicationCall): T {
        val contentType = call.request.contentType()
        if (!contentType.match(ContentType.Application.Json)) {
            throw UnsupportedMediaTypeException("Content-Type must be application/json.")
        }

        val contentLength = call.request.headers[HttpHeaders.ContentLength]?.toLongOrNull()
        if (contentLength != null && contentLength > MAX_JSON_BYTES) {
            throw PayloadTooLargeException("JSON request body exceeds 64 KB limit.")
        }

        val rawBytes = readChannelWithLimit(
            channel = call.receiveChannel(),
            maxBytes = MAX_JSON_BYTES,
            limitMessage = "JSON request body exceeds 64 KB limit."
        )
        val rawText = rawBytes.toString(StandardCharsets.UTF_8)
        if (rawText.isBlank()) {
            throw ValidationException("Request body must not be empty.")
        }

        return try {
            lenientJson.decodeFromString<T>(rawText)
        } catch (e: SerializationException) {
            throw ValidationException("Invalid JSON request payload.")
        } catch (e: IllegalArgumentException) {
            throw ValidationException("Invalid JSON request payload.")
        }
    }

    suspend fun receiveBoundedProfileAnalyzeMultipart(call: ApplicationCall): ParsedProfileAnalyzeRequest {
        val contentType = call.request.contentType()
        if (!contentType.match(ContentType.MultiPart.FormData)) {
            throw UnsupportedMediaTypeException("Content-Type must be multipart/form-data.")
        }

        val contentLength = call.request.headers[HttpHeaders.ContentLength]?.toLongOrNull()
        if (contentLength != null && contentLength > MAX_MULTIPART_TOTAL_BYTES) {
            throw PayloadTooLargeException("Multipart request body exceeds 10 MB limit.")
        }

        var metadataJson: String? = null
        val rawPhotos = mutableListOf<Pair<String?, ByteArray>>()
        var totalBytesRead = 0L

        // Note: Ktor 3.1.2 Multipart.kt passes formFieldLimit to parsePartBodyImpl for all parts (including FileItem
        // when per-part Content-Length is present). Using MAX_PHOTO_BYTES (2 MB) allows valid 64 KB..2 MB photo
        // attachments while aborting any >2 MB FormItem or FileItem immediately before full buffering.
        val multipart: MultiPartData = call.receiveMultipart(formFieldLimit = MAX_PHOTO_BYTES)
        try {
            multipart.forEachPart { part ->
                try {
                    when (part) {
                        is PartData.FormItem -> {
                            val bytes = part.value.toByteArray(StandardCharsets.UTF_8)
                            totalBytesRead += bytes.size
                            if (totalBytesRead > MAX_MULTIPART_TOTAL_BYTES) {
                                throw PayloadTooLargeException("Total multipart upload exceeds 10 MB limit.")
                            }
                            when (part.name) {
                                "metadata" -> {
                                    if (bytes.size > MAX_METADATA_PART_BYTES) {
                                        throw PayloadTooLargeException("metadata part exceeds 64 KB limit.")
                                    }
                                    if (metadataJson != null) {
                                        throw ValidationException("Duplicate metadata part is not allowed.")
                                    }
                                    metadataJson = part.value
                                }
                                "photos" -> {
                                    if (bytes.size > MAX_METADATA_PART_BYTES) {
                                        throw PayloadTooLargeException("Form field exceeds 64 KB limit.")
                                    }
                                    throw ValidationException("photos parts must be uploaded as binary file parts.")
                                }
                                else -> {
                                    if (bytes.size > MAX_METADATA_PART_BYTES) {
                                        throw PayloadTooLargeException("Form field exceeds 64 KB limit.")
                                    }
                                    // Ignore small unknown form fields, still counted against totalBytesRead
                                }
                            }
                        }
                        is PartData.FileItem -> {
                            when (part.name) {
                                "metadata" -> {
                                    if (metadataJson != null) {
                                        throw ValidationException("Duplicate metadata part is not allowed.")
                                    }
                                    val bytes = readPartWithLimits(
                                        channel = part.provider(),
                                        partMaxBytes = MAX_METADATA_PART_BYTES,
                                        remainingTotalBytes = MAX_MULTIPART_TOTAL_BYTES - totalBytesRead,
                                        partLimitMsg = "metadata part exceeds 64 KB limit.",
                                        totalLimitMsg = "Total multipart upload exceeds 10 MB limit."
                                    )
                                    totalBytesRead += bytes.size
                                    metadataJson = bytes.toString(StandardCharsets.UTF_8)
                                }
                                "photos" -> {
                                    if (rawPhotos.size >= MAX_PHOTOS_COUNT) {
                                        throw ValidationException("At most $MAX_PHOTOS_COUNT photos may be uploaded.")
                                    }
                                    val declaredMime = part.contentType?.withoutParameters()?.toString()?.lowercase()
                                    if (declaredMime != null && declaredMime !in allowedImageContentTypes) {
                                        throw UnsupportedMediaTypeException(
                                            "Unsupported photo Content-Type '$declaredMime'. Allowed: image/jpeg, image/png, image/webp."
                                        )
                                    }
                                    val bytes = readPartWithLimits(
                                        channel = part.provider(),
                                        partMaxBytes = MAX_PHOTO_BYTES,
                                        remainingTotalBytes = MAX_MULTIPART_TOTAL_BYTES - totalBytesRead,
                                        partLimitMsg = "Each photo must be at most 2 MB.",
                                        totalLimitMsg = "Total multipart upload exceeds 10 MB limit."
                                    )
                                    totalBytesRead += bytes.size
                                    rawPhotos.add(declaredMime to bytes)
                                }
                                else -> {
                                    // Drain or reject oversized unknown binary parts against total budget
                                    val bytes = readPartWithLimits(
                                        channel = part.provider(),
                                        partMaxBytes = MAX_METADATA_PART_BYTES,
                                        remainingTotalBytes = MAX_MULTIPART_TOTAL_BYTES - totalBytesRead,
                                        partLimitMsg = "Unknown multipart part exceeds size limit.",
                                        totalLimitMsg = "Total multipart upload exceeds 10 MB limit."
                                    )
                                    totalBytesRead += bytes.size
                                }
                            }
                        }
                        else -> Unit
                    }
                } finally {
                    part.dispose()
                }
            }
        } catch (e: PayloadTooLargeException) {
            throw e
        } catch (e: UnsupportedMediaTypeException) {
            throw e
        } catch (e: ValidationException) {
            throw e
        } catch (e: IOException) {
            val msg = e.message.orEmpty().lowercase()
            if (msg.contains("limit") || msg.contains("size") || msg.contains("too long") || msg.contains("exceeded")) {
                throw PayloadTooLargeException("Multipart part exceeds allowed size limit.")
            }
            throw ValidationException("Malformed multipart/form-data payload.")
        } catch (e: Exception) {
            val msg = e.message.orEmpty().lowercase()
            if (msg.contains("limit") || msg.contains("too long") || msg.contains("exceeded")) {
                throw PayloadTooLargeException("Multipart part exceeds allowed size limit.")
            }
            throw ValidationException("Malformed multipart/form-data payload.")
        }

        val metadataRaw = metadataJson?.takeIf { it.isNotBlank() }
            ?: throw ValidationException("Missing required 'metadata' part.")

        val metadata = try {
            lenientJson.decodeFromString<ProfileAnalyzeMetadataDto>(metadataRaw)
        } catch (_: Exception) {
            throw ValidationException("Invalid JSON in 'metadata' part.")
        }

        val platform = validateMetadata(metadata)

        val slotsWithAttachment = metadata.photoSlots.filter { it.hasImageAttachment }
        if (rawPhotos.size != slotsWithAttachment.size) {
            throw ValidationException(
                "Expected ${slotsWithAttachment.size} 'photos' parts matching hasImageAttachment=true, but received ${rawPhotos.size}."
            )
        }

        val validatedPhotos = rawPhotos.mapIndexed { idx, (_, bytes) ->
            val detectedMime = detectImageMimeType(bytes)
                ?: throw UnsupportedMediaTypeException(
                    "Photo at attachment index $idx does not match valid JPEG, PNG, or WebP magic bytes."
                )
            UploadedPhoto(
                slotIndex = slotsWithAttachment[idx].index,
                mimeType = detectedMime,
                bytes = bytes
            )
        }

        return ParsedProfileAnalyzeRequest(
            metadata = metadata,
            platform = platform,
            attachedPhotos = validatedPhotos
        )
    }

    suspend fun receiveBoundedPhotoEditMultipart(call: ApplicationCall): ParsedPhotoEditRequest {
        val contentType = call.request.contentType()
        if (!contentType.match(ContentType.MultiPart.FormData)) {
            throw UnsupportedMediaTypeException("Content-Type must be multipart/form-data.")
        }

        val contentLength = call.request.headers[HttpHeaders.ContentLength]?.toLongOrNull()
        val maxSingleEditTotal = MAX_PHOTO_BYTES + MAX_METADATA_PART_BYTES + 65_536L
        if (contentLength != null && contentLength > maxSingleEditTotal) {
            throw PayloadTooLargeException("Photo edit upload exceeds 2 MB photo limit.")
        }

        var metadataJson: String? = null
        var photoBytes: ByteArray? = null
        var totalBytesRead = 0L

        val multipart: MultiPartData = call.receiveMultipart(formFieldLimit = MAX_PHOTO_BYTES)
        try {
            multipart.forEachPart { part ->
                try {
                    when (part) {
                        is PartData.FormItem -> {
                            val bytes = part.value.toByteArray(StandardCharsets.UTF_8)
                            totalBytesRead += bytes.size
                            if (totalBytesRead > maxSingleEditTotal) {
                                throw PayloadTooLargeException("Photo edit upload exceeds size limit.")
                            }
                            if (part.name == "metadata") {
                                if (bytes.size > MAX_METADATA_PART_BYTES) {
                                    throw PayloadTooLargeException("metadata part exceeds 64 KB limit.")
                                }
                                if (metadataJson != null) {
                                    throw ValidationException("Duplicate metadata part is not allowed.")
                                }
                                metadataJson = part.value
                            }
                        }
                        is PartData.FileItem -> {
                            when (part.name) {
                                "metadata" -> {
                                    if (metadataJson != null) {
                                        throw ValidationException("Duplicate metadata part is not allowed.")
                                    }
                                    val bytes = readPartWithLimits(
                                        channel = part.provider(),
                                        partMaxBytes = MAX_METADATA_PART_BYTES,
                                        remainingTotalBytes = maxSingleEditTotal - totalBytesRead,
                                        partLimitMsg = "metadata part exceeds 64 KB limit.",
                                        totalLimitMsg = "Photo edit upload exceeds size limit."
                                    )
                                    totalBytesRead += bytes.size
                                    metadataJson = bytes.toString(StandardCharsets.UTF_8)
                                }
                                "photo" -> {
                                    if (photoBytes != null) {
                                        throw ValidationException("Only one 'photo' file part may be uploaded.")
                                    }
                                    val declaredMime = part.contentType?.withoutParameters()?.toString()?.lowercase()
                                    if (declaredMime != null && declaredMime !in allowedImageContentTypes) {
                                        throw UnsupportedMediaTypeException(
                                            "Unsupported photo Content-Type '$declaredMime'. Allowed: image/jpeg, image/png, image/webp."
                                        )
                                    }
                                    val bytes = readPartWithLimits(
                                        channel = part.provider(),
                                        partMaxBytes = MAX_PHOTO_BYTES,
                                        remainingTotalBytes = maxSingleEditTotal - totalBytesRead,
                                        partLimitMsg = "Photo must be at most 2 MB.",
                                        totalLimitMsg = "Photo edit upload exceeds size limit."
                                    )
                                    totalBytesRead += bytes.size
                                    photoBytes = bytes
                                }
                                else -> {
                                    val bytes = readPartWithLimits(
                                        channel = part.provider(),
                                        partMaxBytes = MAX_METADATA_PART_BYTES,
                                        remainingTotalBytes = maxSingleEditTotal - totalBytesRead,
                                        partLimitMsg = "Unknown multipart part exceeds size limit.",
                                        totalLimitMsg = "Photo edit upload exceeds size limit."
                                    )
                                    totalBytesRead += bytes.size
                                }
                            }
                        }
                        else -> Unit
                    }
                } finally {
                    part.dispose()
                }
            }
        } catch (e: PayloadTooLargeException) {
            throw e
        } catch (e: UnsupportedMediaTypeException) {
            throw e
        } catch (e: ValidationException) {
            throw e
        } catch (e: IOException) {
            val msg = e.message.orEmpty().lowercase()
            if (msg.contains("limit") || msg.contains("size") || msg.contains("too long") || msg.contains("exceeded")) {
                throw PayloadTooLargeException("Multipart part exceeds allowed size limit.")
            }
            throw ValidationException("Malformed multipart/form-data payload.")
        } catch (e: Exception) {
            val msg = e.message.orEmpty().lowercase()
            if (msg.contains("limit") || msg.contains("too long") || msg.contains("exceeded")) {
                throw PayloadTooLargeException("Multipart part exceeds allowed size limit.")
            }
            throw ValidationException("Malformed multipart/form-data payload.")
        }

        val rawPhoto = photoBytes ?: throw ValidationException("Missing required 'photo' file part.")
        val detectedMime = detectImageMimeType(rawPhoto)
            ?: throw UnsupportedMediaTypeException("Photo does not match valid JPEG, PNG, or WebP magic bytes.")

        val metadata = if (metadataJson.isNullOrBlank()) {
            PhotoEditMetadataDto()
        } else {
            try {
                lenientJson.decodeFromString<PhotoEditMetadataDto>(metadataJson!!)
            } catch (_: Exception) {
                throw ValidationException("Invalid JSON in 'metadata' part.")
            }
        }

        if (metadata.preset.length > 40) {
            throw ValidationException("preset must be at most 40 characters.")
        }
        if (metadata.customPrompt.length > 400) {
            throw ValidationException("customPrompt must be at most 400 characters.")
        }
        if ((metadata.previousInteractionId?.length ?: 0) > 160) {
            throw ValidationException("previousInteractionId must be at most 160 characters.")
        }

        return ParsedPhotoEditRequest(
            metadata = metadata,
            photo = UploadedPhoto(slotIndex = 0, mimeType = detectedMime, bytes = rawPhoto)
        )
    }

    suspend fun readChannelWithLimit(
        channel: ByteReadChannel,
        maxBytes: Long,
        limitMessage: String
    ): ByteArray {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(4096)
        var totalRead = 0L

        while (!channel.isClosedForRead) {
            val read = channel.readAvailable(buffer, 0, buffer.size)
            if (read == -1) break
            if (read == 0) continue
            totalRead += read
            if (totalRead > maxBytes) {
                throw PayloadTooLargeException(limitMessage)
            }
            output.write(buffer, 0, read)
        }
        return output.toByteArray()
    }

    private suspend fun readPartWithLimits(
        channel: ByteReadChannel,
        partMaxBytes: Long,
        remainingTotalBytes: Long,
        partLimitMsg: String,
        totalLimitMsg: String
    ): ByteArray {
        if (remainingTotalBytes < 0L) {
            throw PayloadTooLargeException(totalLimitMsg)
        }
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        var partRead = 0L

        while (!channel.isClosedForRead) {
            val read = channel.readAvailable(buffer, 0, buffer.size)
            if (read == -1) break
            if (read == 0) continue
            partRead += read
            if (partRead > partMaxBytes) {
                throw PayloadTooLargeException(partLimitMsg)
            }
            if (partRead > remainingTotalBytes) {
                throw PayloadTooLargeException(totalLimitMsg)
            }
            output.write(buffer, 0, read)
        }
        return output.toByteArray()
    }

    fun detectImageMimeType(bytes: ByteArray): String? {
        if (bytes.size >= 3 &&
            bytes[0] == 0xFF.toByte() &&
            bytes[1] == 0xD8.toByte() &&
            bytes[2] == 0xFF.toByte()
        ) {
            return "image/jpeg"
        }

        if (bytes.size >= 8 &&
            bytes[0] == 0x89.toByte() &&
            bytes[1] == 0x50.toByte() &&
            bytes[2] == 0x4E.toByte() &&
            bytes[3] == 0x47.toByte() &&
            bytes[4] == 0x0D.toByte() &&
            bytes[5] == 0x0A.toByte() &&
            bytes[6] == 0x1A.toByte() &&
            bytes[7] == 0x0A.toByte()
        ) {
            return "image/png"
        }

        if (bytes.size >= 12 &&
            bytes[0] == 'R'.code.toByte() &&
            bytes[1] == 'I'.code.toByte() &&
            bytes[2] == 'F'.code.toByte() &&
            bytes[3] == 'F'.code.toByte() &&
            bytes[8] == 'W'.code.toByte() &&
            bytes[9] == 'E'.code.toByte() &&
            bytes[10] == 'B'.code.toByte() &&
            bytes[11] == 'P'.code.toByte()
        ) {
            return "image/webp"
        }

        return null
    }

    fun validateMetadata(metadata: ProfileAnalyzeMetadataDto): DatingPlatformDto {
        val platform = DatingPlatformDto.parseOrNull(metadata.platform)
            ?: throw ValidationException("Invalid platform '${metadata.platform}'.")

        if (metadata.currentBio.length > 1500) {
            throw ValidationException("currentBio must be at most 1500 characters.")
        }

        validateBiography(metadata.biography)

        if (metadata.photoSlots.isEmpty() || metadata.photoSlots.size > MAX_PHOTOS_COUNT) {
            throw ValidationException("photoSlots must contain between 1 and $MAX_PHOTOS_COUNT items.")
        }

        metadata.photoSlots.forEachIndexed { expectedIndex, slot ->
            if (slot.index != expectedIndex) {
                throw ValidationException("photoSlots indices must be sequential 0..${metadata.photoSlots.size - 1}.")
            }
            if (slot.detectedAspect.length > 32) {
                throw ValidationException("photoSlots[$expectedIndex].detectedAspect must be at most 32 characters.")
            }
            if (slot.editBadges.size > 10) {
                throw ValidationException("photoSlots[$expectedIndex].editBadges must have at most 10 items.")
            }
            if (slot.editBadges.any { it.length > 60 }) {
                throw ValidationException("Each editBadge must be at most 60 characters.")
            }
        }

        return platform
    }

    fun validateBioRewritesRequest(request: BioRewritesRequestDto): DatingPlatformDto {
        val platform = DatingPlatformDto.parseOrNull(request.platform)
            ?: throw ValidationException("Invalid platform '${request.platform}'.")

        if (request.originalBio.length > 1500) {
            throw ValidationException("originalBio must be at most 1500 characters.")
        }

        validateBiography(request.biography)

        if (request.originalBio.isBlank() && !request.biography.hasMeaningfulContext()) {
            throw ValidationException("Either originalBio or at least one biography context field must be provided.")
        }

        return platform
    }

    fun validateHingePromptsRequest(request: HingePromptsRequestDto) {
        if (request.bioText.length > 1500) {
            throw ValidationException("bioText must be at most 1500 characters.")
        }

        validateBiography(request.biography)

        if (request.bioText.isBlank() && !request.biography.hasMeaningfulContext()) {
            throw ValidationException("Either bioText or at least one biography context field must be provided.")
        }
    }

    fun validateCopilotRepliesRequest(request: CopilotRepliesRequestDto) {
        val trimmed = request.matchContext.trim()
        if (trimmed.isEmpty() || request.matchContext.length > 1500) {
            throw ValidationException("matchContext must be between 1 and 1500 characters.")
        }
        val tone = request.tone
        if (tone != null && tone.length > 60) {
            throw ValidationException("tone must be at most 60 characters.")
        }
    }

    fun validateBiography(biography: BiographyContextDto?) {
        if (biography == null) return
        if (biography.age != null && biography.age !in 18..100) {
            throw ValidationException("biography.age must be between 18 and 100.")
        }
        if ((biography.genderIdentity?.length ?: 0) > 60) {
            throw ValidationException("biography.genderIdentity must be at most 60 characters.")
        }
        if ((biography.raceOrHeritage?.length ?: 0) > 80) {
            throw ValidationException("biography.raceOrHeritage must be at most 80 characters.")
        }
        if ((biography.jobTitle?.length ?: 0) > 100) {
            throw ValidationException("biography.jobTitle must be at most 100 characters.")
        }
        if ((biography.hobbies?.length ?: 0) > 250) {
            throw ValidationException("biography.hobbies must be at most 250 characters.")
        }
        if ((biography.socialFun?.length ?: 0) > 250) {
            throw ValidationException("biography.socialFun must be at most 250 characters.")
        }
        if ((biography.favoriteFood?.length ?: 0) > 120) {
            throw ValidationException("biography.favoriteFood must be at most 120 characters.")
        }
        if ((biography.datingGoals?.length ?: 0) > 200) {
            throw ValidationException("biography.datingGoals must be at most 200 characters.")
        }
        if ((biography.datingVibe?.length ?: 0) > 80) {
            throw ValidationException("biography.datingVibe must be at most 80 characters.")
        }
    }

    private fun BiographyContextDto?.hasMeaningfulContext(): Boolean {
        if (this == null) return false
        return !jobTitle.isNullOrBlank() ||
            !hobbies.isNullOrBlank() ||
            !socialFun.isNullOrBlank() ||
            !favoriteFood.isNullOrBlank() ||
            !datingGoals.isNullOrBlank()
    }
}
