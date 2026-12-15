package com.pawbridge.backend.store.internal

import com.pawbridge.backend.store.api.StorePaymentEvents
import com.pawbridge.backend.store.internal.catalogwrite.infrastructure.JpaCatalogCategories
import com.pawbridge.backend.store.internal.catalogwrite.infrastructure.JpaCatalogOptions
import com.pawbridge.backend.store.internal.catalogwrite.infrastructure.JpaCatalogProducts
import com.pawbridge.backend.store.internal.catalogwrite.web.CategoryManagementController
import com.pawbridge.backend.store.internal.catalogwrite.web.OptionManagementController
import com.pawbridge.backend.store.internal.catalogwrite.web.ProductWriteController
import com.pawbridge.backend.store.internal.payment.web.MockOrderPaymentController
import io.mockk.confirmVerified
import io.mockk.justRun
import io.mockk.mockk
import io.mockk.verify
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put
import org.springframework.test.web.servlet.setup.MockMvcBuilders
import org.springframework.web.bind.MissingPathVariableException

/**
 * Locks in the required (boxed) behaviour of store path variables after the Java to Kotlin conversion.
 *
 * A Kotlin `@PathVariable id: Long?` makes Spring treat the variable as optional, so a blank
 * segment (`/%20`) reached the service as null. The Java original declared a required boxed
 * `Long`, which fails with [MissingPathVariableException] before the handler runs. Every
 * path variable of the controllers below must keep that behaviour.
 *
 * 어드바이스 없는 standalone MockMvc와 mock 서비스만 쓴다. 오류 응답 본문은 boot 공통 어드바이스 시험이 보고,
 * 이 시험은 요청이 어떤 예외로 멈췄는지만 본다. 서블릿 컨테이너, 보안 필터 체인, 오류 디스패치는 다루지 않는다.
 */
class StorePathVariableRegressionTest {
    private val categories: JpaCatalogCategories = mockk<JpaCatalogCategories>()
    private val options: JpaCatalogOptions = mockk<JpaCatalogOptions>()
    private val products: JpaCatalogProducts = mockk<JpaCatalogProducts>()
    private val payments: StorePaymentEvents = mockk<StorePaymentEvents>()

    private lateinit var catalogMvc: MockMvc
    private lateinit var paymentMvc: MockMvc

    @BeforeEach
    fun setUp() {
        catalogMvc = MockMvcBuilders
            .standaloneSetup(
                CategoryManagementController(categories),
                OptionManagementController(options),
                ProductWriteController(products),
            )
            .build()
        paymentMvc = MockMvcBuilders
            .standaloneSetup(MockOrderPaymentController(payments))
            .build()
    }

    // CategoryManagementController

    @Test
    fun `카테고리 ID가 공백일 때__카테고리를 수정하면__경로 변수 누락으로 거절하고 서비스를 호출하지 않는다`() {
        // when
        val rejection = rejectJson(catalogMvc, put("/api/v1/categories/{categoryId}", BLANK_SEGMENT))

        // then
        assertBlankRejected(rejection, "categoryId")
        verify(exactly = 0) { categories.updateCategory(any(), any()) }
        confirmVerified(categories)
    }

    @Test
    fun `카테고리 ID가 공백일 때__카테고리를 삭제하면__경로 변수 누락으로 거절하고 서비스를 호출하지 않는다`() {
        // when
        val rejection = catalogMvc.rejection(delete("/api/v1/categories/{categoryId}", BLANK_SEGMENT))

        // then
        assertBlankRejected(rejection, "categoryId")
        verify(exactly = 0) { categories.deleteCategory(any()) }
        confirmVerified(categories)
    }

    // OptionManagementController: option groups

    @Test
    fun `옵션 그룹 ID가 공백일 때__옵션 그룹을 수정하면__경로 변수 누락으로 거절하고 서비스를 호출하지 않는다`() {
        // when
        val rejection = rejectJson(catalogMvc, put("/api/v1/option-groups/{groupId}", BLANK_SEGMENT))

        // then
        assertBlankRejected(rejection, "groupId")
        verify(exactly = 0) { options.updateOptionGroup(any(), any()) }
        confirmVerified(options)
    }

    @Test
    fun `옵션 그룹 ID가 공백일 때__옵션 그룹을 삭제하면__경로 변수 누락으로 거절하고 서비스를 호출하지 않는다`() {
        // when
        val rejection = catalogMvc.rejection(delete("/api/v1/option-groups/{groupId}", BLANK_SEGMENT))

        // then
        assertBlankRejected(rejection, "groupId")
        verify(exactly = 0) { options.deleteOptionGroup(any()) }
        confirmVerified(options)
    }

    @Test
    fun `옵션 그룹 ID가 공백일 때__옵션 값을 추가하면__경로 변수 누락으로 거절하고 서비스를 호출하지 않는다`() {
        // when
        val rejection = rejectJson(catalogMvc, post("/api/v1/option-groups/{groupId}/values", BLANK_SEGMENT))

        // then
        assertBlankRejected(rejection, "groupId")
        verify(exactly = 0) { options.addOptionValue(any(), any()) }
        confirmVerified(options)
    }

    // OptionManagementController: option values

    @Test
    fun `옵션 값 ID가 공백일 때__옵션 값을 수정하면__경로 변수 누락으로 거절하고 서비스를 호출하지 않는다`() {
        // when
        val rejection = rejectJson(catalogMvc, put("/api/v1/option-groups/values/{valueId}", BLANK_SEGMENT))

        // then
        assertBlankRejected(rejection, "valueId")
        verify(exactly = 0) { options.updateOptionValue(any(), any()) }
        confirmVerified(options)
    }

    @Test
    fun `옵션 값 ID가 공백일 때__옵션 값을 삭제하면__경로 변수 누락으로 거절하고 서비스를 호출하지 않는다`() {
        // when
        val rejection = catalogMvc.rejection(delete("/api/v1/option-groups/values/{valueId}", BLANK_SEGMENT))

        // then
        assertBlankRejected(rejection, "valueId")
        verify(exactly = 0) { options.deleteOptionValue(any()) }
        confirmVerified(options)
    }

    // ProductWriteController

    @Test
    fun `상품 ID가 공백일 때__상품을 수정하면__경로 변수 누락으로 거절하고 서비스를 호출하지 않는다`() {
        // when
        val rejection = rejectJson(catalogMvc, patch("/api/v1/products/{productId}", BLANK_SEGMENT))

        // then
        assertBlankRejected(rejection, "productId")
        verify(exactly = 0) { products.updateProduct(any(), any()) }
        confirmVerified(products)
    }

    @Test
    fun `상품 ID가 공백일 때__상품을 삭제하면__경로 변수 누락으로 거절하고 서비스를 호출하지 않는다`() {
        // when
        val rejection = catalogMvc.rejection(delete("/api/v1/products/{productId}", BLANK_SEGMENT))

        // then
        assertBlankRejected(rejection, "productId")
        verify(exactly = 0) { products.deleteProduct(any()) }
        confirmVerified(products)
    }

    // MockOrderPaymentController

    @Test
    fun `주문 ID가 공백일 때__모의 결제를 처리하면__경로 변수 누락으로 거절하고 서비스를 호출하지 않는다`() {
        // when
        val rejection = paymentMvc.rejection(post("/api/v1/orders/{orderId}/payment", BLANK_SEGMENT))

        // then
        assertBlankRejected(rejection, "orderId")
        verify(exactly = 0) { payments.processPayment(any()) }
        confirmVerified(payments)
    }

    @Test
    fun `주문 ID가 숫자일 때__모의 결제를 처리하면__서비스에 그 ID를 넘긴다`() {
        // given
        justRun { payments.processPayment(any()) }

        // when
        paymentMvc.perform(post("/api/v1/orders/{orderId}/payment", ID))

        // then
        verify(exactly = 1) { payments.processPayment(ID) }
        confirmVerified(payments)
    }

    companion object {
        /** Expanded into the URI template, so it reaches Spring as the blank segment `%20`. */
        private const val BLANK_SEGMENT = " "
        private const val ID = 10L
        private const val CATALOG_BODY = "{\"name\":\"x\"}"

        // helpers

        private fun rejectJson(mvc: MockMvc, request: MockHttpServletRequestBuilder): Throwable {
            return mvc.rejection(request.contentType(MediaType.APPLICATION_JSON).content(CATALOG_BODY))
        }

        /**
         * 공백 경로 변수는 처리기에 닿기 전에 [MissingPathVariableException]으로 멈춘다. 경로 변수를 필수 Long으로
         * 둔 덕분에 공백 값이 서비스까지 가지 않는다.
         */
        private fun assertBlankRejected(rejection: Throwable, variable: String) {
            assertThat(rejection).isInstanceOf(MissingPathVariableException::class.java)
            assertThat((rejection as MissingPathVariableException).variableName).isEqualTo(variable)
        }
    }
}
