package com.example.data.remote

sealed class BackendResult<out T> {
    data class Success<T>(val data: T) : BackendResult<T>()

    data class Error(
        val code: String,
        val userMessage: String,
        val retryable: Boolean = false,
        val httpStatus: Int? = null
    ) : BackendResult<Nothing>()
}
