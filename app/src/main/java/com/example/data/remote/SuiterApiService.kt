package com.example.data.remote

import okhttp3.MultipartBody
import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.Multipart
import retrofit2.http.POST
import retrofit2.http.Part

interface SuiterApiService {

    @GET("health")
    suspend fun health(): Response<HealthResponseDto>

    @Multipart
    @POST("v1/profile/analyze")
    suspend fun analyzeProfile(
        @Part metadata: MultipartBody.Part,
        @Part photos: List<MultipartBody.Part>
    ): Response<ProfileAnalyzeResponseDto>

    @POST("v1/bio/rewrites")
    suspend fun generateBioRewrites(
        @Body request: BioRewritesRequestDto
    ): Response<BioRewritesResponseDto>

    @POST("v1/hinge-prompts")
    suspend fun generateHingePrompts(
        @Body request: HingePromptsRequestDto
    ): Response<HingePromptsResponseDto>

    @POST("v1/copilot/replies")
    suspend fun generateCopilotReplies(
        @Body request: CopilotRepliesRequestDto
    ): Response<CopilotRepliesResponseDto>
}
