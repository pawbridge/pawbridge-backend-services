package com.pawbridge.backend.animal.internal.recommendation.application

import com.pawbridge.backend.common.error.BusinessException

class RecommendationUnavailableException : BusinessException(503, "RECOMMENDATION_UNAVAILABLE", "추천 자료를 준비 중입니다. 잠시 후 다시 시도해 주세요")
