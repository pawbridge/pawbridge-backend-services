package com.pawbridge.backend.community.internal.visit.application

import com.pawbridge.backend.common.error.BusinessException

class VisitCollectionRejectedException(private val reason: Reason) :
    BusinessException(reason.status, reason.code, reason.message) {

    enum class Reason(val status: Int, val code: String, val message: String) {
        COOKIE(409, "VISIT_COOKIE_RESET_REQUIRED", "방문 쿠키 초기화가 필요합니다."),
        RANGE(400, "VISIT_RANGE_EXCEEDED", "오늘까지 최대 366일을 조회할 수 있습니다."),
    }

    fun reason(): Reason = reason
}
