@file:Suppress("PLATFORM_CLASS_MAPPED_TO_KOTLIN")

package com.pawbridge.backend.user.internal.deletion.web

import com.pawbridge.backend.user.internal.deletion.application.MemberCleanupUnavailableException
import com.pawbridge.backend.user.internal.deletion.application.UserDeletion
import com.pawbridge.backend.user.internal.profile.application.UserNotFoundException
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import org.springframework.dao.DataAccessResourceFailureException
import org.springframework.transaction.TransactionSystemException
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.PathVariable

/** Direct controller/handler unit contracts, not MVC binding or ROLE_ADMIN/filter-chain evidence. */
class AdminUserDeletionControllerTest {
    @Test
    fun `승인된 컨트롤러 진입일 때__삭제하면__한 번만 호출하고 원래의 성공 응답 형식을 유지한다`() {
        // given
        val ids = ArrayList<Long>()
        val controller = AdminUserDeletionController(UserDeletion { id -> ids.add(id) })

        // when
        val response = controller.delete(7L as java.lang.Long)

        // then
        assertEquals(listOf(7L), ids)
        assertEquals(200, response.statusCode.value())
        assertEquals(AdminUserDeletionController.Response<Void>(200, "회원이 삭제되었습니다.", null), response.body)
    }

    @Test
    fun `기존 관리자 삭제 진입점만 있을 때__진입점을 살펴보면__정확한 매핑을 유지한다`() {
        // given
        val method = AdminUserDeletionController::class.java.getMethod("delete", java.lang.Long::class.java)

        // when
        val mapping = method.getAnnotation(DeleteMapping::class.java)

        // then
        assertEquals("userId", method.parameters[0].getAnnotation(PathVariable::class.java).value)
        assertArrayEquals(arrayOf("/api/v1/admin/users/{userId}"), mapping.value)
    }

    @ParameterizedTest
    @EnumSource(Failure::class)
    fun `회원 없음 또는 정리나 계정 실패일 때__삭제하면__컨트롤러가 같은 예외를 그대로 전파한다`(kind: Failure) {
        // given
        val failure: RuntimeException = when (kind) {
            Failure.MISSING -> UserNotFoundException()
            Failure.COMMUNITY -> MemberCleanupUnavailableException()
            Failure.SQL -> DataAccessResourceFailureException("private-sql-token")
            Failure.COMMIT -> TransactionSystemException("private-commit-body")
        }
        val controller = AdminUserDeletionController(UserDeletion { _ -> throw failure })

        // when
        val thrown = assertThrows(RuntimeException::class.java) { controller.delete(7L as java.lang.Long) }

        // then
        assertSame(failure, thrown)
    }

    enum class Failure { MISSING, COMMUNITY, SQL, COMMIT }
}
