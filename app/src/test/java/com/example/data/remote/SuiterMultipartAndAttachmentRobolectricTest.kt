package com.example.data.remote

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.example.data.model.DatingPlatform
import com.example.data.model.UserPhoto
import com.example.data.repository.ProfileRepository
import com.example.data.service.GeminiOptimizerService
import com.squareup.moshi.Moshi
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.FileOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SuiterMultipartAndAttachmentRobolectricTest {

    private lateinit var context: Context
    private lateinit var server: MockWebServer
    private lateinit var tempFile: File

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        server = MockWebServer()
        server.start()
        tempFile = File(context.cacheDir, "test_portrait_${System.nanoTime()}.png")
        val bitmap = Bitmap.createBitmap(1600, 1200, Bitmap.Config.ARGB_8888)
        FileOutputStream(tempFile).use { out ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
        }
        bitmap.recycle()
    }

    @After
    fun tearDown() {
        tempFile.delete()
        server.shutdown()
    }

    @Test
    fun `PhotoAttachmentHelper downsamples local file uri to jpeg under caps and skips remote https`() = runTest {
        val helper = PhotoAttachmentHelper(context)
        val localUri = Uri.fromFile(tempFile).toString()

        val attachments = helper.prepareAttachments(
            listOf(
                UserPhoto(id = "local", uriString = localUri),
                UserPhoto(id = "remote", uriString = "https://example.com/photo.jpg")
            )
        )

        assertEquals(2, attachments.size)
        val localAttachment = attachments[0]
        assertTrue(localAttachment.hasImageAttachment)
        assertNotNull(localAttachment.jpegBytes)
        val bytes = localAttachment.jpegBytes!!
        assertTrue(bytes.size in 4..PhotoAttachmentHelper.MAX_PER_IMAGE_BYTES)
        // JPEG magic bytes FF D8 FF
        assertEquals(0xFF.toByte(), bytes[0])
        assertEquals(0xD8.toByte(), bytes[1])
        assertEquals(0xFF.toByte(), bytes[2])

        val remoteAttachment = attachments[1]
        assertFalse(remoteAttachment.hasImageAttachment)
        assertEquals(null, remoteAttachment.jpegBytes)
    }

    @Test
    fun `ProfileRepository initContext propagates context for multipart image upload without URI leaks`() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "overallScore": 82,
                      "photoQualityScore": 84,
                      "diversityScore": 75,
                      "bioHookScore": 80,
                      "firstImpressionScore": 83,
                      "leadPhotoIndex": 0,
                      "recommendedOrder": [0],
                      "summaryTitle": "Strong Lead Photo",
                      "topStrength": "Natural lighting",
                      "topFix": "Add more photos",
                      "freeInsight": "Great smile",
                      "premiumLockedCount": 4,
                      "visualAnalysisPerformed": true,
                      "limitations": [],
                      "detailedPhotoAudits": [
                        {
                          "photoIndex": 0,
                          "label": "Photo #1",
                          "isLeadPick": true,
                          "ratingScore": 84,
                          "honestCritique": "Clean portrait",
                          "strengths": ["Good lighting"],
                          "flags": [],
                          "actionTip": "Keep as lead"
                        }
                      ]
                    }
                    """.trimIndent()
                )
        )

        val dataSource = SuiterRemoteDataSource(
            baseUrlProvider = { server.url("/").toString() },
            isDebug = true,
            moshi = Moshi.Builder().build(),
            okHttpClient = OkHttpClient.Builder().build()
        )
        val service = GeminiOptimizerService(remoteDataSource = dataSource)
        val repo = ProfileRepository(geminiService = service)

        // Deferred context propagation matching MainActivity -> ViewModel -> Repository
        repo.initContext(context)
        repo.setPlatform(DatingPlatform.HINGE)
        repo.setUserBio("Bouldering and specialty coffee")
        repo.addPhotos(listOf(Uri.fromFile(tempFile).toString()))

        repo.runProfileAudit()

        assertEquals(null, repo.auditError.value)
        assertNotNull(repo.auditResult.value)
        assertTrue(repo.auditResult.value!!.visualAnalysisPerformed)

        val request = server.takeRequest()
        assertEquals("/v1/profile/analyze", request.path)
        assertTrue(request.getHeader("Content-Type")?.startsWith("multipart/form-data") == true)
        val rawBody = request.body.readByteString().utf8()
        assertTrue(rawBody.contains("name=\"metadata\""))
        assertTrue(rawBody.contains("name=\"photos\""))
        assertTrue(rawBody.contains("\"hasImageAttachment\":true"))
        assertFalse("Local file:// URI must never leak", rawBody.contains("file://"))
        assertFalse("Local filename path must never leak", rawBody.contains(tempFile.name))
    }

    @Test
    fun `analyzeProfile with mixed remote https and local file aligns photoSlots 1-to-1 with photo_1 part`() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "overallScore": 77,
                      "photoQualityScore": 78,
                      "diversityScore": 74,
                      "bioHookScore": 79,
                      "firstImpressionScore": 76,
                      "leadPhotoIndex": 1,
                      "recommendedOrder": [1, 0],
                      "summaryTitle": "Mixed Gallery Audit",
                      "topStrength": "Strong local portrait",
                      "topFix": "Upload local copy of slot 1",
                      "freeInsight": "Lead with your local portrait",
                      "premiumLockedCount": 4,
                      "visualAnalysisPerformed": true,
                      "limitations": ["Slot 1 remote URL skipped pixel inspection."],
                      "detailedPhotoAudits": [
                        {
                          "photoIndex": 0,
                          "label": "Photo #1",
                          "isLeadPick": false,
                          "ratingScore": 70,
                          "honestCritique": "Metadata only",
                          "strengths": ["Portrait aspect"],
                          "flags": [],
                          "actionTip": "Attach local image"
                        },
                        {
                          "photoIndex": 1,
                          "label": "Photo #2",
                          "isLeadPick": true,
                          "ratingScore": 84,
                          "honestCritique": "Strong daylight",
                          "strengths": ["Clear smile"],
                          "flags": [],
                          "actionTip": "Move to slot 1"
                        }
                      ]
                    }
                    """.trimIndent()
                )
        )

        val moshi = Moshi.Builder().build()
        val dataSource = SuiterRemoteDataSource(
            baseUrlProvider = { server.url("/").toString() },
            isDebug = true,
            moshi = moshi,
            okHttpClient = OkHttpClient.Builder().build()
        )
        dataSource.attachContext(context)

        val photos = listOf(
            UserPhoto(id = "remote-0", uriString = "https://images.unsplash.com/photo-123"),
            UserPhoto(id = "local-1", uriString = Uri.fromFile(tempFile).toString())
        )

        val result = dataSource.analyzeProfile(
            photos = photos,
            currentBio = "Trail runner and espresso nerd",
            platform = DatingPlatform.HINGE,
            biography = null
        )

        assertTrue(result is BackendResult.Success)
        val request = server.takeRequest()
        val rawBody = request.body.readByteString().utf8()

        assertTrue(rawBody.contains("filename=\"photo_1.jpg\""))
        assertFalse(rawBody.contains("filename=\"photo_0.jpg\""))
        assertFalse(rawBody.contains("unsplash.com"))
        assertFalse(rawBody.contains("file://"))

        val jsonStart = rawBody.indexOf("{\"platform\"")
        assertTrue(jsonStart >= 0)
        val jsonEnd = rawBody.indexOf("\r\n--", startIndex = jsonStart)
        assertTrue(jsonEnd > jsonStart)
        val metadataJson = rawBody.substring(jsonStart, jsonEnd)
        val parsedMetadata = moshi.adapter(AnalyzeMetadataDto::class.java).fromJson(metadataJson)
        assertNotNull(parsedMetadata)
        assertEquals(2, parsedMetadata!!.photoSlots.size)
        assertEquals(0, parsedMetadata.photoSlots[0].index)
        assertFalse(parsedMetadata.photoSlots[0].hasImageAttachment)
        assertEquals(1, parsedMetadata.photoSlots[1].index)
        assertTrue(parsedMetadata.photoSlots[1].hasImageAttachment)
    }

    @Test
    fun `PhotoAttachmentHelper degrades gracefully to hasImageAttachment false for empty or corrupt local files`() = runTest {
        val emptyFile = File(context.cacheDir, "empty_${System.nanoTime()}.jpg")
        val corruptFile = File(context.cacheDir, "corrupt_${System.nanoTime()}.jpg")
        try {
            emptyFile.writeBytes(ByteArray(0))
            corruptFile.writeBytes("not-a-valid-image-payload".toByteArray())

            val helper = PhotoAttachmentHelper(context)
            val attachments = helper.prepareAttachments(
                listOf(
                    UserPhoto(id = "empty", uriString = Uri.fromFile(emptyFile).toString()),
                    UserPhoto(id = "corrupt", uriString = Uri.fromFile(corruptFile).toString())
                )
            )

            assertEquals(2, attachments.size)
            assertFalse(attachments[0].hasImageAttachment)
            assertEquals(null, attachments[0].jpegBytes)
            assertFalse(attachments[1].hasImageAttachment)
            assertEquals(null, attachments[1].jpegBytes)
        } finally {
            emptyFile.delete()
            corruptFile.delete()
        }
    }
}
