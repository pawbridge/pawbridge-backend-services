package com.pawbridge.backend.community.internal.post.application

import java.util.Locale

/** 게시글에 올릴 수 있는 파일 형식. */
object PostMediaTypes {
    private val IMAGE_TYPES = setOf("image/jpeg", "image/jpg", "image/png", "image/gif", "image/webp")
    private val VIDEO_TYPES = setOf("video/mp4", "video/quicktime", "video/x-msvideo", "video/x-matroska")

    /**
     * 저장소를 건드리기 전에 모든 파일을 한꺼번에 검사한다. 하나씩 올리며 검사하면 앞 파일이 저장소에 남고, 글을 고칠
     * 때는 기존 사진을 지운 뒤에야 거절하게 된다. 빈 파일은 올리지 않으므로 형식을 보지 않는다.
     */
    fun requireSupported(files: List<PostUpload>?) {
        val unsupported = files.orEmpty().any { file ->
            val type = normalize(file.contentType)
            file.size != 0L && type !in IMAGE_TYPES && type !in VIDEO_TYPES
        }
        if (unsupported) {
            throw UnsupportedPostMediaException()
        }
    }

    fun isVideo(contentType: String?): Boolean = normalize(contentType) in VIDEO_TYPES

    private fun normalize(contentType: String?): String = contentType.orEmpty().lowercase(Locale.ROOT)
}
