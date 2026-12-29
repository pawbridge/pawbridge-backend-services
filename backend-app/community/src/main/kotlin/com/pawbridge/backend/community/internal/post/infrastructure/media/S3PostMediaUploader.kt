package com.pawbridge.backend.community.internal.post.infrastructure.media

import com.pawbridge.backend.community.internal.post.application.PostMediaRemover
import com.pawbridge.backend.community.internal.post.application.PostMediaUploader
import com.pawbridge.backend.community.internal.post.application.PostPhotoFormat
import com.pawbridge.backend.community.internal.post.application.PostUpload
import java.io.IOException
import java.io.InputStream
import java.io.UncheckedIOException
import java.util.UUID
import java.util.regex.Pattern
import software.amazon.awssdk.core.sync.RequestBody
import software.amazon.awssdk.http.ContentStreamProvider
import software.amazon.awssdk.services.s3.S3Client
import software.amazon.awssdk.services.s3.model.PutObjectRequest

/** S3-compatible adapter for general-post photos. Earlier photos are removed when a later upload fails. */
class S3PostMediaUploader(
    private val s3: S3Client,
    private val bucket: String,
    publicBaseUrl: String,
    objectPrefix: String,
    private val remover: PostMediaRemover,
) : PostMediaUploader {

    private val publicBaseUrl: String = removeTrailingSlashes(publicBaseUrl)
    private val objectPrefix: String = normalizeObjectPrefix(objectPrefix)

    override fun upload(uploads: List<PostUpload>?): List<String> {
        val urls = ArrayList<String>()
        if (uploads == null || uploads.isEmpty()) {
            return urls
        }
        for (upload in uploads) {
            if (upload.size == 0L) {
                continue
            }
            try {
                urls.add(uploadSingleFile(upload))
            } catch (failure: IOException) {
                throw uploadFailure(urls, failure)
            } catch (failure: RuntimeException) {
                throw uploadFailure(urls, failure)
            }
        }
        return urls
    }

    private fun uploadFailure(urls: List<String>, failure: Exception): RuntimeException {
        remover.remove(urls)
        return RuntimeException("파일 업로드 중 오류가 발생했습니다", failure)
    }

    private fun uploadSingleFile(upload: PostUpload): String {
        // 글을 쓰고 고치는 쪽이 저장소를 건드리기 전에 형식을 확인해 바꿔 둔다(PostPhotos.requireAcceptable).
        val format = checkNotNull(PostPhotoFormat.ofContentType(upload.contentType)) { "형식을 확인하지 않은 파일입니다." }
        // 확장자를 사용자가 보낸 파일 이름에서 가져오면 주소에 임의의 문자가 들어간다.
        val key = objectPrefix + "posts/images/" + UUID.randomUUID() + format.extension
        val request = PutObjectRequest.builder()
            .bucket(bucket)
            .key(key)
            .contentType(upload.contentType)
            .build()
        ReopeningContent(upload.content).use { content ->
            s3.putObject(request, RequestBody.fromContentProvider(content, upload.size, upload.contentType))
        }
        return "$publicBaseUrl/$key"
    }

    /** SDK signing and sending may request separate streams; multipart disk streams cannot reset. */
    private class ReopeningContent(private val source: PostUpload.Content) : ContentStreamProvider, AutoCloseable {
        private var current: InputStream? = source.open()
        private var first = true

        override fun newStream(): InputStream? {
            if (first) {
                first = false
                return current
            }
            try {
                close()
                current = source.open()
                return current
            } catch (failure: IOException) {
                throw UncheckedIOException(failure)
            }
        }

        override fun close() {
            val closing = current
            current = null
            closing?.close()
        }
    }

    private companion object {
        private val OBJECT_PREFIX = Pattern.compile("[A-Za-z0-9_-]+(?:/[A-Za-z0-9_-]+)*/?")

        private fun normalizeObjectPrefix(prefix: String): String {
            if (prefix.isEmpty()) {
                return ""
            }
            if (!OBJECT_PREFIX.matcher(prefix).matches()) {
                throw IllegalArgumentException("저장 경로는 영문, 숫자, 하이픈, 밑줄과 경로 구분자로 구성해야 합니다.")
            }
            return if (prefix.endsWith("/")) prefix else "$prefix/"
        }

        private fun removeTrailingSlashes(url: String): String {
            var end = url.length
            while (end > 0 && url[end - 1] == '/') {
                end--
            }
            return url.substring(0, end)
        }
    }
}
