package com.pawbridge.backend.community.support

/** 형식을 알아보는 앞부분만 진짜인 합성 사진. */
object PhotoBytes {
    val JPEG: ByteArray = bytes(0xFF, 0xD8, 0xFF, 0xE0) + "jpeg-body".toByteArray()
    val PNG: ByteArray = bytes(0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A) + "png-body".toByteArray()
    val GIF87: ByteArray = "GIF87a-body".toByteArray()
    val GIF89: ByteArray = "GIF89a-body".toByteArray()
    val WEBP: ByteArray = riff("WEBP")

    fun riff(kind: String): ByteArray = "RIFF".toByteArray() + bytes(0x24, 0, 0, 0) + kind.toByteArray() + "VP8 ".toByteArray()

    fun bytes(vararg values: Int): ByteArray = ByteArray(values.size) { index -> values[index].toByte() }
}
