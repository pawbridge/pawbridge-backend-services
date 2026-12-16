package com.pawbridge.backend

import com.pawbridge.backend.community.internal.note.application.ReadBlockedAuthors
import com.pawbridge.backend.community.internal.post.application.PostNotFoundException
import com.pawbridge.backend.community.internal.post.application.ReadPost
import com.pawbridge.backend.store.internal.cart.application.CartActorRejectedException
import com.pawbridge.backend.store.internal.cart.application.Carts
import com.pawbridge.backend.store.internal.directorder.application.DirectOrders
import com.pawbridge.backend.store.internal.directorder.application.OrderActorRejectedException
import com.pawbridge.backend.store.internal.orderadministration.application.AdminOrderNotFoundException
import com.pawbridge.backend.store.internal.orderadministration.application.AdminOrders
import com.pawbridge.backend.store.internal.orderadministration.application.AdministratorRejectedException
import com.pawbridge.backend.user.internal.profile.application.UserNotFoundException
import com.pawbridge.backend.user.internal.profile.application.UserProfileQuery
import com.pawbridge.backend.user.internal.statistics.application.TotalUserCountQuery
import io.mockk.clearAllMocks
import io.mockk.every
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource
import org.springframework.http.HttpMethod
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request
import org.springframework.transaction.TransactionSystemException

/**
 * Exception handlers are scoped to their own controllers. With every controller and handler assembled together,
 * a failure raised by one controller must still be answered by its own handler and nobody else's. One row per
 * failure replaces the copy each feature test kept to prove that the neighbouring handlers leave it alone.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class AdviceScopeHttpTest {
    private val assembly = SecurityChainFixture.assemble(AllControllers::class.java)
    private val mvc: MockMvc = assembly.mvc

    @AfterAll
    fun closeAssembly() {
        assembly.close()
    }

    @BeforeEach
    fun forgetEarlierStubs() {
        clearAllMocks()
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("rows")
    fun `모든 컨트롤러와 어드바이스가 함께 있을 때__한 컨트롤러가 실패하면__자기 어드바이스의 응답만 돌려준다`(row: Row) {
        // given
        row.arrange()
        val request = request(HttpMethod.GET, row.path)
        row.query.forEach { (name, value) -> request.param(name, value) }
        request.header("Authorization", row.authorization)

        // when
        val result = mvc.perform(request).andReturn().response

        // then
        assertThat(result.status).describedAs("%s", row).isEqualTo(row.status)
        assertThat(result.contentAsString).describedAs("%s", row).isEqualTo(row.body)
        assertThat(result.getHeader("Cache-Control")).describedAs("%s", row).isEqualTo(row.cacheControl)
    }

    class Row(
        private val name: String,
        val path: String,
        val authorization: String,
        val status: Int,
        val body: String,
        val cacheControl: String = SecurityChainFixture.SECURITY_CACHE,
        val query: Map<String, String> = emptyMap(),
        val arrange: () -> Unit,
    ) {
        override fun toString(): String = name
    }

    companion object {
        private val user = SecurityChainFixture.bearer(7, "ROLE_USER")
        private val admin = SecurityChainFixture.bearer(7, "ROLE_ADMIN")
        private const val INVALID = "Bearer invalid"

        @JvmStatic
        fun rows(): List<Row> = listOf(
            Row(
                "게시글 없음", "/api/v1/posts/read/42", INVALID, 404,
                "{\"code\":404,\"errorCode\":\"POST_NOT_FOUND\",\"message\":\"게시글을 찾을 수 없습니다.\",\"data\":null}",
            ) { every { RelaxedBeans.mock<ReadPost>().read(any()) } throws PostNotFoundException() },
            Row(
                "게시글 조회 런타임 실패", "/api/v1/posts/read/42", INVALID, 500,
                "{\"code\":500,\"errorCode\":\"INTERNAL_SERVER_ERROR\",\"message\":\"서버 내부 오류가 발생했습니다.\",\"data\":null}",
            ) { every { RelaxedBeans.mock<ReadPost>().read(any()) } throws IllegalStateException("synthetic-private-post") },
            Row(
                "관리자 집계 런타임 실패", "/api/v1/admin/users/stats/total-users", admin, 500,
                "{\"code\":500,\"errorCode\":\"INTERNAL_SERVER_ERROR\",\"message\":\"서버 내부 오류가 발생했습니다.\",\"data\":null}",
            ) { every { RelaxedBeans.mock<TotalUserCountQuery>().count() } throws IllegalStateException("synthetic-admin-count") },
            // 쪽지에 남은 실시간 알림 어드바이스가 다른 쪽지 컨트롤러의 실패를 가로채지 않는다.
            Row(
                "차단 상태 저장소 실패", "/api/v1/notes/blocks/status", user, 500,
                "{\"code\":500,\"errorCode\":\"INTERNAL_SERVER_ERROR\",\"message\":\"서버 내부 오류가 발생했습니다.\",\"data\":null}",
                query = mapOf("memberIds" to "8"),
            ) {
                every { RelaxedBeans.mock<ReadBlockedAuthors>().read(any(), any()) } throws
                    TransactionSystemException("synthetic-status-commit")
            },
            Row(
                "회원 없음", "/api/v1/users/me", user, 404,
                "{\"code\":404,\"errorCode\":\"USER_NOT_FOUND\",\"message\":\"존재하지 않는 회원입니다.\",\"data\":null}",
            ) { every { RelaxedBeans.mock<UserProfileQuery>().require(any()) } throws UserNotFoundException() },
            // 상점 업무 거절도 예외가 정한 상태와 오류 코드로 공통 어드바이스가 응답한다.
            Row(
                "주문을 볼 수 없는 회원", "/api/v1/orders/42", admin, 403,
                "{\"code\":403,\"errorCode\":\"STORE_ACCESS_DENIED\",\"message\":\"접근 권한이 없습니다.\",\"data\":null}",
            ) { every { RelaxedBeans.mock<DirectOrders>().get(any(), any()) } throws OrderActorRejectedException() },
            Row(
                "장바구니를 쓸 수 없는 회원", "/api/v1/carts", admin, 403,
                "{\"code\":403,\"errorCode\":\"STORE_ACCESS_DENIED\",\"message\":\"접근 권한이 없습니다.\",\"data\":null}",
            ) { every { RelaxedBeans.mock<Carts>().get(any()) } throws CartActorRejectedException() },
            Row(
                "주문을 관리할 수 없는 회원", "/api/v1/admin/orders/42", admin, 403,
                "{\"code\":403,\"errorCode\":\"STORE_ACCESS_DENIED\",\"message\":\"접근 권한이 없습니다.\",\"data\":null}",
            ) { every { RelaxedBeans.mock<AdminOrders>().get(any(), any()) } throws AdministratorRejectedException() },
            Row(
                "관리할 주문 없음", "/api/v1/admin/orders/42", admin, 404,
                "{\"code\":404,\"errorCode\":\"ORDER_NOT_FOUND\",\"message\":\"주문을 찾을 수 없습니다.\",\"data\":null}",
            ) { every { RelaxedBeans.mock<AdminOrders>().get(any(), any()) } throws AdminOrderNotFoundException() },
        )
    }
}
