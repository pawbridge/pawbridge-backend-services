package com.pawbridge.backend.community.internal.homevideo.web

import jakarta.validation.constraints.Min
import jakarta.validation.constraints.NotNull
import jakarta.validation.constraints.Size
import java.util.UUID

/**
 * The container element constraint `List<@NotNull UUID>` is a type-use annotation. Kotlin 1.9 only writes it to the
 * class file with `-Xemit-jvm-type-annotations` (enabled for every module in the root build.gradle); without the
 * flag a null id would no longer be rejected here (400 turning into a 409 from the service).
 */
@JvmRecord
data class HomeVideoOrderRequest(
    @field:NotNull(message = "영상 순서를 보내 주세요.")
    @field:Size(max = 3, message = "영상은 3개까지 정할 수 있습니다.")
    val ids: List<@NotNull(message = "영상 ID가 비었습니다.") UUID>?,
    @field:Min(0, message = REVISION_INVALID)
    val revision: Long,
)
