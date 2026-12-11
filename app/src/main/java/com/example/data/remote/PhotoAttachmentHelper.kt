package com.example.data.remote

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import com.example.data.model.UserPhoto
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import kotlin.math.max
import kotlin.math.roundToInt

data class PreparedPhotoAttachment(
    val slotIndex: Int,
    val jpegBytes: ByteArray?,
    val mimeType: String = "image/jpeg",
    val hasImageAttachment: Boolean
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is PreparedPhotoAttachment) return false
        return slotIndex == other.slotIndex &&
            mimeType == other.mimeType &&
            hasImageAttachment == other.hasImageAttachment &&
            (jpegBytes contentEquals other.jpegBytes)
    }

    override fun hashCode(): Int {
        var result = slotIndex
        result = 31 * result + (jpegBytes?.contentHashCode() ?: 0)
        result = 31 * result + mimeType.hashCode()
        result = 31 * result + hasImageAttachment.hashCode()
        return result
    }
}

class PhotoAttachmentHelper(
    initialContext: Context? = null,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) {
    @Volatile
    private var appContext: Context? = initialContext?.applicationContext

    fun attachContext(context: Context) {
        appContext = context.applicationContext
    }

    suspend fun prepareAttachments(photos: List<UserPhoto>): List<PreparedPhotoAttachment> =
        withContext(ioDispatcher) {
            val ctx = appContext
            val cappedPhotos = photos.take(MAX_PHOTOS)
            var totalBytes = 0

            cappedPhotos.mapIndexed { index, photo ->
                if (ctx == null || !isLocalAttachableUri(photo.uriString)) {
                    PreparedPhotoAttachment(
                        slotIndex = index,
                        jpegBytes = null,
                        hasImageAttachment = false
                    )
                } else {
                    val encoded = tryEncodeLocalImage(ctx, photo.uriString)
                    if (encoded != null &&
                        encoded.isNotEmpty() &&
                        encoded.size <= MAX_PER_IMAGE_BYTES &&
                        totalBytes + encoded.size <= MAX_TOTAL_BYTES
                    ) {
                        totalBytes += encoded.size
                        PreparedPhotoAttachment(
                            slotIndex = index,
                            jpegBytes = encoded,
                            mimeType = MIME_JPEG,
                            hasImageAttachment = true
                        )
                    } else {
                        PreparedPhotoAttachment(
                            slotIndex = index,
                            jpegBytes = null,
                            hasImageAttachment = false
                        )
                    }
                }
            }
        }

    internal fun isLocalAttachableUri(uriString: String): Boolean {
        val trimmed = uriString.trim()
        if (trimmed.isEmpty()) return false
        val scheme = Uri.parse(trimmed).scheme?.lowercase() ?: return false
        return scheme == "content" || scheme == "file"
    }

    private fun openStream(context: Context, uri: Uri): InputStream? {
        return when (uri.scheme?.lowercase()) {
            "content" -> context.contentResolver.openInputStream(uri)
            "file" -> {
                context.contentResolver.openInputStream(uri)
                    ?: uri.path?.let { path ->
                        val file = File(path)
                        if (file.isFile && file.canRead()) FileInputStream(file) else null
                    }
            }
            else -> null
        }
    }

    private fun tryEncodeLocalImage(context: Context, uriString: String): ByteArray? {
        return try {
            val uri = Uri.parse(uriString)
            val boundsOptions = BitmapFactory.Options().apply {
                inJustDecodeBounds = true
            }
            openStream(context, uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, boundsOptions)
            } ?: return null

            val rawWidth = boundsOptions.outWidth
            val rawHeight = boundsOptions.outHeight
            if (rawWidth <= 0 || rawHeight <= 0) return null

            val sampleSize = calculateInSampleSize(rawWidth, rawHeight, MAX_LONGEST_SIDE_PX)
            val decodeOptions = BitmapFactory.Options().apply {
                inSampleSize = sampleSize
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }

            val decoded = openStream(context, uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, decodeOptions)
            } ?: return null

            var workingBitmap = decoded
            try {
                val longestSide = max(workingBitmap.width, workingBitmap.height)
                if (longestSide > MAX_LONGEST_SIDE_PX) {
                    val scale = MAX_LONGEST_SIDE_PX.toFloat() / longestSide.toFloat()
                    val targetWidth = (workingBitmap.width * scale).roundToInt().coerceAtLeast(1)
                    val targetHeight = (workingBitmap.height * scale).roundToInt().coerceAtLeast(1)
                    val scaled = Bitmap.createScaledBitmap(workingBitmap, targetWidth, targetHeight, true)
                    if (scaled !== workingBitmap) {
                        workingBitmap.recycle()
                        workingBitmap = scaled
                    }
                }

                // Re-encoding from Bitmap as JPEG strips EXIF/GPS metadata.
                for (quality in QUALITY_STEPS) {
                    val out = ByteArrayOutputStream()
                    val ok = workingBitmap.compress(Bitmap.CompressFormat.JPEG, quality, out)
                    if (!ok) return null
                    val bytes = out.toByteArray()
                    if (bytes.size <= MAX_PER_IMAGE_BYTES) {
                        return bytes
                    }
                }
                null
            } finally {
                if (!workingBitmap.isRecycled) {
                    workingBitmap.recycle()
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            null
        }
    }

    companion object {
        const val MAX_PHOTOS = 6
        const val MAX_LONGEST_SIDE_PX = 1024
        const val DEFAULT_JPEG_QUALITY = 82
        const val MAX_PER_IMAGE_BYTES = 2 * 1024 * 1024 // 2 MB
        const val MAX_TOTAL_BYTES = 9 * 1024 * 1024 // 9 MB
        const val MIME_JPEG = "image/jpeg"

        private val QUALITY_STEPS = intArrayOf(DEFAULT_JPEG_QUALITY, 70, 58, 45)

        internal fun calculateInSampleSize(width: Int, height: Int, maxLongestSide: Int): Int {
            var inSampleSize = 1
            val longest = max(width, height)
            if (longest > maxLongestSide) {
                var halfLongest = longest / 2
                while (halfLongest / inSampleSize >= maxLongestSide) {
                    inSampleSize *= 2
                }
            }
            return inSampleSize
        }
    }
}
