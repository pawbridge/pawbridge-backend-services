package com.pawbridge.backend.community.internal.post.infrastructure

import com.fasterxml.jackson.core.JsonProcessingException
import com.fasterxml.jackson.core.type.TypeReference
import com.fasterxml.jackson.databind.ObjectMapper

private val IMAGE_URLS_TYPE = object : TypeReference<List<String?>>() {}

/** `posts.image_urls` 열의 값. 열이 비어 있으면 빈 목록, JSON의 `null`이면 null이다. */
internal fun ObjectMapper.readPostImageUrls(value: String?): List<String?>? {
    if (value.isNullOrEmpty()) {
        return emptyList()
    }
    try {
        return readValue(value, IMAGE_URLS_TYPE)
    } catch (failure: JsonProcessingException) {
        throw IllegalStateException("Failed to read post image URLs", failure)
    }
}
