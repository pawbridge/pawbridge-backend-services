package com.pawbridge.backend.community.internal.post.application

/** 게시글 한 건에 올릴 수 있는 사진의 개수, 크기, 형식. */
object PostPhotos {
    private const val MAX_COUNT = 10
    private const val MAX_BYTES = 10L * 1024 * 1024

    /**
     * 저장소를 건드리기 전에 모든 사진을 한꺼번에 검사한다. 하나씩 올리며 검사하면 앞 사진이 저장소에 남는다. 빈 파일은
     * 올리지 않으므로 검사하지 않는다.
     *
     * 형식은 보낸 쪽이 적은 값을 믿지 않고 내용으로 알아낸다. 이름만 바꾼 사진은 브라우저가 형식을 잘못 적어 보내므로,
     * 적은 값과 다르다고 거절하지 않고 알아낸 형식으로 바꿔 돌려준다.
     */
    fun requireAcceptable(files: List<PostUpload>?): List<PostUpload> {
        val photos = files.orEmpty().filter { file -> file.size != 0L }
        if (photos.size > MAX_COUNT) {
            throw TooManyPostPhotosException()
        }
        if (photos.any { photo -> photo.size > MAX_BYTES }) {
            throw PostPhotoTooLargeException()
        }
        return files.orEmpty().map { file -> if (file.size == 0L) file else withActualFormat(file) }
    }

    private fun withActualFormat(photo: PostUpload): PostUpload {
        val header = photo.content.open().use { stream -> stream.readNBytes(PostPhotoFormat.HEADER_BYTES) }
        val format = PostPhotoFormat.detect(header) ?: throw UnsupportedPostMediaException()
        return photo.copy(contentType = format.contentType)
    }
}
