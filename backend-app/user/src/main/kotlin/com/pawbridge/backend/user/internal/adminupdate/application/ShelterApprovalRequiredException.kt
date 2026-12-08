package com.pawbridge.backend.user.internal.adminupdate.application

import com.pawbridge.backend.common.error.BusinessException

class ShelterApprovalRequiredException :
    BusinessException(400, "SHELTER_APPROVAL_REQUIRED", "보호소 권한은 담당자 신청 승인으로 부여해야 합니다.")
