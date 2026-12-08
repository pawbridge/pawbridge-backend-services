package com.pawbridge.backend.user.internal.animalactivity.application

import com.pawbridge.backend.common.error.BusinessException

class FavoriteActivityRejectedException(private val reason: Reason) :
    BusinessException(reason.status(), reason.code, reason.message()) {

    enum class Reason(
        private val status: Int,
        val code: String,
        private val message: String,
    ) {
        ALREADY_EXISTS(409, "FAVORITE_ALREADY_EXISTS", "이미 찜한 동물입니다."),
        NOT_FOUND(404, "FAVORITE_NOT_FOUND", "찜 내역을 찾을 수 없습니다."),
        ANIMAL_NOT_FOUND(404, "ANIMAL_NOT_FOUND", "동물을 찾을 수 없습니다"),
        ;

        // Java callers use the record-style accessor names.
        fun status(): Int = status

        fun message(): String = message
    }

    fun reason(): Reason = reason
}
