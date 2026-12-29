package com.pawbridge.backend.community.internal.post.application

interface PostMediaUploader {
    /** 개수와 크기 검사를 보장하지 않는다. 부르기 전에 부르는 쪽이 받을 수 있는 파일인지 확인한다. */
    fun upload(uploads: List<PostUpload>?): List<String>
}
