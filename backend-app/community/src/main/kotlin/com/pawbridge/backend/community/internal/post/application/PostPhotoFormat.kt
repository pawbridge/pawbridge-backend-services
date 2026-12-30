package com.pawbridge.backend.community.internal.post.application

/** 게시글에 올릴 수 있는 사진 형식. */
enum class PostPhotoFormat(val contentType: String, val extension: String) {
    JPEG("image/jpeg", ".jpg"),
    PNG("image/png", ".png"),
    GIF("image/gif", ".gif"),
    WEBP("image/webp", ".webp"),
    ;

    companion object {
        /** 형식을 구분하는 데 필요한 파일 앞부분의 길이. */
        const val HEADER_BYTES = 12

        private const val WEBP_KIND_OFFSET = 8

        /** 파일 앞부분의 고정 표시로 형식을 알아낸다. 사진 전체가 온전한지는 보지 않는다. */
        fun detect(header: ByteArray): PostPhotoFormat? =
            when {
                header.startsWith("\u00FF\u00D8\u00FF") -> JPEG
                header.startsWith("\u0089PNG\r\n\u001A\n") -> PNG
                header.startsWith("GIF87a") || header.startsWith("GIF89a") -> GIF
                // RIFF는 AVI와 WAV도 쓰는 틀이라 안에 적힌 종류까지 본다.
                header.startsWith("RIFF") && header.startsWith("WEBP", WEBP_KIND_OFFSET) -> WEBP
                else -> null
            }

        fun ofContentType(contentType: String?): PostPhotoFormat? =
            entries.firstOrNull { format -> format.contentType == contentType }

        private fun ByteArray.startsWith(signature: String, offset: Int = 0): Boolean {
            val expected = signature.toByteArray(Charsets.ISO_8859_1)
            return size >= offset + expected.size && expected.indices.all { index -> this[offset + index] == expected[index] }
        }
    }
}
