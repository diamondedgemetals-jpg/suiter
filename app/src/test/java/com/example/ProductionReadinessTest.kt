package com.example

import com.example.data.model.CompatibleAppsProvider
import com.example.data.model.InterestedIn
import com.example.data.model.PhotoEdits
import com.example.data.model.SubscriptionTier
import com.example.data.model.UserBiography
import com.example.data.model.UserGender
import com.example.data.repository.ProfileRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProductionReadinessTest {

    @Test
    fun `free tier caps photos at 3 and unlocks 6 photos on active subscription or boost`() {
        val repo = ProfileRepository()
        val sixUris = (1..6).map { "https://example.com/photo$it.jpg" }

        assertEquals(ProfileRepository.FREE_MAX_PHOTOS, repo.maxAllowedPhotos())
        repo.addPhotos(sixUris)
        assertEquals(3, repo.userPhotos.value.size)

        repo.setSubscriptionTier(SubscriptionTier.PROFILE_BOOST)
        assertEquals(ProfileRepository.PREMIUM_MAX_PHOTOS, repo.maxAllowedPhotos())
        repo.addPhotos(sixUris)
        assertEquals(6, repo.userPhotos.value.size)
    }

    @Test
    fun `free tier allows 1 edited photo and allows re-editing or resetting it`() {
        val repo = ProfileRepository()
        repo.addPhotos(
            listOf(
                "https://example.com/p1.jpg",
                "https://example.com/p2.jpg",
                "https://example.com/p3.jpg"
            )
        )
        val firstId = repo.userPhotos.value[0].id
        val secondId = repo.userPhotos.value[1].id

        assertTrue(repo.canEditPhoto(firstId))
        assertTrue(repo.updatePhotoEdits(firstId, PhotoEdits(skinSoftening = 0.5f)))
        assertEquals(1, repo.editedPhotoCount())

        // Re-adjusting the same already-edited photo remains allowed on free tier
        assertTrue(repo.canEditPhoto(firstId))
        assertTrue(repo.updatePhotoEdits(firstId, PhotoEdits(skinSoftening = 0.7f, skinWarmth = 0.3f)))

        // Editing a 2nd distinct photo or applying to all is blocked on free tier
        assertFalse(repo.canEditPhoto(secondId))
        assertFalse(repo.updatePhotoEdits(secondId, PhotoEdits(eyeClarity = 0.5f)))
        assertFalse(repo.applyEditsToAllPhotos(PhotoEdits(brightness = 0.1f)))

        // Resetting the 1st photo frees the 1 free edit slot
        assertTrue(repo.updatePhotoEdits(firstId, PhotoEdits()))
        assertTrue(repo.canEditPhoto(secondId))
        assertTrue(repo.updatePhotoEdits(secondId, PhotoEdits(eyeClarity = 0.5f)))

        // Upgrading unlocks editing all photos
        repo.setSubscriptionTier(SubscriptionTier.MONTHLY)
        assertTrue(repo.canEditPhoto(firstId))
        assertTrue(repo.updatePhotoEdits(firstId, PhotoEdits(skinSoftening = 0.4f)))
        assertTrue(repo.applyEditsToAllPhotos(PhotoEdits(skinWarmth = 0.4f)))
        assertEquals(3, repo.editedPhotoCount())
    }

    @Test
    fun `compatible apps directory includes broad Play Store dating sites with valid URLs`() {
        val directory = CompatibleAppsProvider.getAllCompatibleAppsDirectory(
            gender = UserGender.MAN,
            interestedIn = InterestedIn.WOMEN
        )
        assertTrue("Expected at least 20 dating apps, got ${directory.size}", directory.size >= 20)
        val packages = directory.map { it.playStorePackage }
        assertEquals(packages.distinct().size, packages.size)
        directory.forEach { app ->
            assertTrue(app.playStorePackage.isNotBlank())
            assertTrue(app.playStoreUrl.startsWith("https://play.google.com/store/apps/details?id="))
        }
    }

    @Test
    fun `profile setup completion enforces 18+ age check before marking completed`() {
        val repo = ProfileRepository()
        assertFalse(repo.hasCompletedBiography.value)

        val underAgeSaved = repo.saveUserBiography(
            UserBiography(birthYear = 2012, jobTitle = "Student", hobbies = "Music"),
            context = null
        )
        assertFalse(underAgeSaved)
        assertFalse(repo.hasCompletedBiography.value)

        val adultSaved = repo.saveUserBiography(
            UserBiography(birthYear = 1995, jobTitle = "Designer", hobbies = "Hiking", favoriteFood = "Tacos"),
            context = null
        )
        assertTrue(adultSaved)
        assertTrue(repo.hasCompletedBiography.value)
    }
}
