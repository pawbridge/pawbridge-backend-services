package com.pawbridge.backend.contract

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import com.fasterxml.jackson.databind.ObjectMapper
import com.pawbridge.backend.common.error.BusinessException
import com.pawbridge.backend.store.internal.application.StoreConflictException
import com.pawbridge.backend.store.internal.application.StoreInvalidRequestException
import com.pawbridge.backend.store.internal.catalogwrite.infrastructure.JpaCatalogCategories
import com.pawbridge.backend.store.internal.catalogwrite.infrastructure.JpaCatalogOptions
import com.pawbridge.backend.store.internal.catalogwrite.infrastructure.JpaCatalogProducts
import com.pawbridge.backend.store.internal.catalogwrite.web.CategoryCreateRequest
import com.pawbridge.backend.store.internal.catalogwrite.web.CategoryUpdateRequest
import com.pawbridge.backend.store.internal.catalogwrite.web.OptionGroupRequest
import com.pawbridge.backend.store.internal.catalogwrite.web.OptionValueRequest
import com.pawbridge.backend.store.internal.catalogwrite.web.ProductCreateRequest
import com.pawbridge.backend.store.internal.catalogwrite.web.ProductUpdateRequest
import com.pawbridge.backend.store.internal.infrastructure.StoreConstraintConflictTranslator
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Autowired

/** The catalog write adapters (JPA): categories, option groups and values, products with their SKUs. */
class StoreCatalogWriteJpaContractTest : JpaContractBase() {
    @Autowired
    lateinit var categories: JpaCatalogCategories

    @Autowired
    lateinit var options: JpaCatalogOptions

    @Autowired
    lateinit var products: JpaCatalogProducts

    private val json = ObjectMapper()

    private fun <T> request(type: Class<T>, text: String): T = json.readValue(text, type)

    private fun category(name: String, parent: Long? = null, description: String? = null) = categories.createCategory(
        request(CategoryCreateRequest::class.java, json.writeValueAsString(mapOf("name" to name, "description" to description, "parentId" to parent))),
    )

    private fun categoryUpdate(name: String?, parent: Long?, description: String? = null) = request(
        CategoryUpdateRequest::class.java,
        json.writeValueAsString(mapOf("name" to name, "description" to description, "parentId" to parent)),
    )

    private val constraints = StoreConstraintConflictTranslator()

    /** 호출이 DB 제약에 걸려 끝났을 때, 공통 처리기가 응답하기 전에 상점 변환기가 붙이는 오류 코드. */
    private fun conflictOf(action: () -> Unit): String? =
        runCatching(action).exceptionOrNull()?.let { constraints.translate(it) }?.errorCode

    /**
     * 호출이 업무 오류로 거절됐을 때 그 오류 코드. 그동안 ERROR 로그가 없어야 한다.
     * 운영 Slack 경보는 ERROR 로그 수로 울리고, DB 제약에 걸리면 Hibernate가 SQL 오류를 ERROR로 남긴다.
     * 그래서 흔한 충돌은 저장 전에 확인해 DB까지 가지 않아야 한다.
     */
    private fun refusedWith(action: () -> Unit): String? {
        val root = LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME) as Logger
        val logs = ListAppender<ILoggingEvent>()
        logs.start()
        root.addAppender(logs)
        val failure = try {
            runCatching(action).exceptionOrNull()
        } finally {
            root.detachAppender(logs)
        }
        assertThat(logs.list.filter { it.level.isGreaterOrEqual(Level.ERROR) }.map { "${it.loggerName}: ${it.formattedMessage}" })
            .`as`("A refused request logs no ERROR").isEmpty()
        return (failure as? BusinessException)?.errorCode
    }

    private fun productRows() = count("SELECT count(*) FROM pawbridge_store.products")

    private fun searchOption(product: Long) =
        scalar("SELECT source_option FROM pawbridge_store.product_search_documents WHERE product_id = ?", product)

    private fun createProduct(name: String, category: Long? = null, skus: List<Map<String, Any?>>) = products.createProduct(
        request(
            ProductCreateRequest::class.java,
            json.writeValueAsString(mapOf("name" to name, "description" to "설명", "imageUrl" to "https://fixture.invalid/p.png", "categoryId" to category, "skus" to skus)),
        ),
    )

    private fun skuSpec(code: String, price: Long, stock: Int, vararg optionValues: Long) =
        mapOf("skuCode" to code, "price" to price, "stockQuantity" to stock, "optionValueIds" to optionValues.toList())

    @Test
    fun `부모가 있고 없을 때__카테고리를 만들면__행을 저장하고 없는 부모나 겹치는 이름은 저장하지 않는다`() {
        // given
        val root = category("사료 루트", description = "설명")

        // when
        val child = category("하위", parent = root.id)

        // then
        assertThat(row("pawbridge_store.categories", "id", root.id!!).get("parent_id").isNull).isTrue()
        assertThat(row("pawbridge_store.categories", "id", child.id!!).get("parent_id").asLong()).isEqualTo(root.id)
        assertThat(child.parentId).isEqualTo(root.id)
        assertThatThrownBy { category("고아", parent = 99_999_999L) }.isInstanceOf(StoreInvalidRequestException::class.java)
        assertThat(refusedWith { category("사료 루트") }).`as`("Unique category name").isEqualTo("CATEGORY_NAME_ALREADY_EXISTS")
        assertThat(count("SELECT count(*) FROM pawbridge_store.categories")).isEqualTo(2)
    }

    @Test
    fun `카테고리 트리가 있을 때__수정하면__이름과 설명과 부모를 바꾸고 자기 자신이나 자손 아래로는 옮기지 않는다`() {
        // given
        val a = category("A")
        val b = category("B", parent = a.id)
        val c = category("C", parent = b.id)

        // when
        val moved = categories.updateCategory(c.id, categoryUpdate("C2", a.id, "새 설명"))

        // then
        assertThat(moved.name).isEqualTo("C2")
        assertThat(row("pawbridge_store.categories", "id", c.id!!).let { listOf(it.get("name").asText(), it.get("description").asText(), it.get("parent_id").asLong()) })
            .isEqualTo(listOf("C2", "새 설명", a.id))
        assertThatThrownBy { categories.updateCategory(a.id, categoryUpdate("A", a.id)) }.isInstanceOf(StoreInvalidRequestException::class.java)
        assertThat(refusedWith { categories.updateCategory(b.id, categoryUpdate("A", a.id)) }).`as`("Renamed to a taken name").isEqualTo("CATEGORY_NAME_ALREADY_EXISTS")
        assertThatThrownBy { categories.updateCategory(a.id, categoryUpdate("A", b.id)) }.isInstanceOf(StoreInvalidRequestException::class.java)
        assertThatThrownBy { categories.updateCategory(99_999_999L, categoryUpdate("X", null)) }.isInstanceOf(StoreInvalidRequestException::class.java)
        assertThat(row("pawbridge_store.categories", "id", a.id!!).get("parent_id").isNull).isTrue()
        categories.updateCategory(c.id, categoryUpdate("C3", null))
        assertThat(row("pawbridge_store.categories", "id", c.id!!).get("parent_id").isNull).`as`("A null parent moves it to the root").isTrue()
    }

    @Test
    fun `자식이 있거나 삭제되지 않은 상품이 쓰는 카테고리일 때__삭제하면__거부하고 삭제된 상품만 쓰는 카테고리는 그 연결을 비우고 지운다`() {
        // given
        val parent = category("부모")
        val used = category("사용 중", parent = parent.id)
        val leaf = category("잎", parent = parent.id)
        val retired = category("삭제된 상품만", parent = parent.id)
        seedProduct(7_700_001, "상품", category = used.id)
        seedProduct(7_700_002, "숨긴 상품", status = "HIDDEN", category = used.id)
        seedProduct(7_700_003, "삭제된 상품", status = "DELETED", category = retired.id)
        seedProduct(7_700_004, "삭제된 상품 2", status = "DELETED", category = used.id)

        // when
        categories.deleteCategory(leaf.id)
        categories.deleteCategory(retired.id)

        // then
        assertThat(count("SELECT count(*) FROM pawbridge_store.categories WHERE id IN (?, ?)", leaf.id!!, retired.id!!)).isZero()
        assertThat(row("pawbridge_store.products", "id", 7_700_003L).get("category_id").isNull).`as`("The deleted product loses only its link").isTrue()
        assertThat(row("pawbridge_store.products", "id", 7_700_003L).get("status").asText()).isEqualTo("DELETED")
        assertThatThrownBy { categories.deleteCategory(parent.id) }.isInstanceOf(StoreConflictException::class.java).hasFieldOrPropertyWithValue("errorCode", "CATEGORY_HAS_CHILDREN")
        assertThat(refusedWith { categories.deleteCategory(used.id) }).`as`("Live and hidden products use it").isEqualTo("CATEGORY_IN_USE")
        assertThat(row("pawbridge_store.products", "id", 7_700_004L).get("category_id").asLong()).`as`("A refused delete changes nothing").isEqualTo(used.id)
        assertThatThrownBy { categories.deleteCategory(99_999_999L) }.isInstanceOf(StoreInvalidRequestException::class.java)
        assertThat(count("SELECT count(*) FROM pawbridge_store.categories")).isEqualTo(2)
    }

    /**
     * [table]에 [event] 문장이 돌 때 [statement]를 먼저 실행하게 해, 앱의 저장 전 확인과 저장 사이에 끼어든 다른 요청을
     * 흉내 낸다. 시각에 기대지 않고 앱 경로 그대로 같은 DB 거절을 일으키려는 것이다. [statement]에서 NEW와 OLD를 쓸 수
     * 있고, [statement]가 같은 표에 쓰더라도 다시 불리지 않는다.
     */
    private fun <T> whileWriting(table: String, event: String, statement: String, action: () -> T): T {
        execute(
            "CREATE FUNCTION pawbridge_store.contract_cut_in() RETURNS trigger LANGUAGE plpgsql AS " +
                "\$contract\$ BEGIN IF pg_trigger_depth() = 1 THEN $statement; END IF; " +
                "IF TG_OP = 'DELETE' THEN RETURN OLD; END IF; RETURN NEW; END \$contract\$",
        )
        execute("CREATE TRIGGER contract_cut_in BEFORE $event ON pawbridge_store.$table FOR EACH ROW EXECUTE FUNCTION pawbridge_store.contract_cut_in()")
        try {
            return action()
        } finally {
            execute("DROP TRIGGER contract_cut_in ON pawbridge_store.$table")
            execute("DROP FUNCTION pawbridge_store.contract_cut_in()")
        }
    }

    @Test
    fun `확인 뒤 삭제 전에 다른 요청이 카테고리를 쓰게 됐을 때__삭제하면__상품이 붙은 경우만 사용 중 충돌로 바꾸고 아무것도 바꾸지 않는다`() {
        // given
        val used = category("나중에 쓰임")
        val before = ContractPostgres.snapshot()

        // when
        val product = whileWriting(
            "categories",
            "DELETE",
            "INSERT INTO pawbridge_store.products(id, name, status, view_count, category_id, created_at, updated_at, description, image_url) " +
                "VALUES (7700011, '끼어든 상품', 'ACTIVE', 0, OLD.id, now(), now(), '설명', 'https://fixture.invalid/race.jpg')",
        ) { runCatching { categories.deleteCategory(used.id) }.exceptionOrNull() }
        val child = whileWriting(
            "categories",
            "DELETE",
            "INSERT INTO pawbridge_store.categories(id, name, parent_id) VALUES (7700012, '끼어든 하위', OLD.id)",
        ) { runCatching { categories.deleteCategory(used.id) }.exceptionOrNull() }

        // then
        assertThat(product).isInstanceOf(StoreConflictException::class.java).hasFieldOrPropertyWithValue("errorCode", "CATEGORY_IN_USE")
        assertThat(child).`as`("Another constraint stays as it was").isNotInstanceOf(BusinessException::class.java)
        assertThat(sqlState(child)).isEqualTo("23503")
        assertThat(ContractPostgres.snapshot()).`as`("The refused deletes roll back with what cut in").isEqualTo(before)
    }

    @Test
    fun `카테고리와 옵션 값이 있을 때__SKU가 있는 상품을 만들면__상품과 SKU와 옵션 연결과 검색 문서를 저장한다`() {
        // given
        val group = options.createOptionGroup(request(OptionGroupRequest::class.java, """{"name":"맛","values":["연어","닭"]}"""))
        val salmon = group.values!!.first { it.name == "연어" }.id!!
        val chicken = group.values!!.first { it.name == "닭" }.id!!
        val food = category("사료")

        // when
        val created = createProduct("연어 사료", food.id, listOf(skuSpec("S-1", 3_000, 4, salmon), skuSpec("S-2", 2_000, 6, chicken)))

        // then
        assertThat(row("pawbridge_store.products", "id", created.id!!).let { listOf(it.get("status").asText(), it.get("category_id").asLong(), it.get("name").asText()) })
            .isEqualTo(listOf("ACTIVE", food.id, "연어 사료"))
        assertThat(created.skus!!.map { it.skuCode to it.stockQuantity }.toSet()).isEqualTo(setOf("S-1" to 4, "S-2" to 6))
        assertThat(count("SELECT count(*) FROM pawbridge_store.sku_values")).isEqualTo(2)
        assertThat(count("SELECT sku_id FROM pawbridge_store.product_search_documents WHERE product_id = ?", created.id!!))
            .`as`("The cheapest SKU represents the product").isEqualTo(created.skus!!.single { it.skuCode == "S-2" }.skuId!!)
        assertThat(searchOption(created.id!!)).isEqualTo("맛: 닭")
    }

    @Test
    fun `SKU 코드가 겹치거나 없는 옵션 값이나 카테고리일 때__상품을 만들면__거부하고 아무것도 저장하지 않는다`() {
        // given
        createProduct("기존", skus = listOf(skuSpec("DUP", 1_000, 1)))
        val before = ContractPostgres.snapshot()

        // when
        // then
        assertThat(refusedWith { createProduct("중복", skus = listOf(skuSpec("DUP", 1_000, 1))) }).`as`("Unique SKU code").isEqualTo("SKU_CODE_ALREADY_EXISTS")
        assertThat(refusedWith { createProduct("요청 안 중복", skus = listOf(skuSpec("TWIN", 1_000, 1), skuSpec("TWIN", 2_000, 1))) })
            .`as`("The same code twice in one request").isEqualTo("INVALID_REQUEST")
        assertThatThrownBy { createProduct("옵션 없음", skus = listOf(skuSpec("NEW-1", 1_000, 1, 99_999_999L))) }.isInstanceOf(StoreInvalidRequestException::class.java)
        assertThatThrownBy { createProduct("분류 없음", category = 99_999_999L, skus = listOf(skuSpec("NEW-2", 1_000, 1))) }.isInstanceOf(StoreInvalidRequestException::class.java)
        assertThat(ContractPostgres.snapshot()).isEqualTo(before)
    }

    @Test
    fun `SKU가 없는 상품 요청일 때__만들면__검색 문서 없이 상품만 저장한다`() {
        // given
        // when
        val created = createProduct("빈 상품", skus = emptyList())

        // then
        assertThat(productRows()).isEqualTo(1)
        assertThat(searchDocumentCount(created.id!!)).isZero()
    }

    @Test
    fun `상품이 있을 때__이름과 상태와 SKU 가격과 재고를 수정하면__행과 검색 문서가 함께 바뀐다`() {
        // given
        val created = createProduct("처음 이름", skus = listOf(skuSpec("U-1", 3_000, 4)))
        val sku = created.skus!!.single().skuId!!

        // when
        val updated = products.updateProduct(
            created.id,
            request(
                ProductUpdateRequest::class.java,
                """{"name":"바뀐 이름","status":"SOLD_OUT","skus":[{"id":$sku,"price":1500,"stockQuantity":9},{"id":99999999,"price":1}]}""",
            ),
        )

        // then
        assertThat(updated.name).isEqualTo("바뀐 이름")
        assertThat(row("pawbridge_store.products", "id", created.id!!).get("status").asText()).isEqualTo("SOLD_OUT")
        assertThat(row("pawbridge_store.product_skus", "id", sku).let { it.get("price").asLong() to it.get("stock_quantity").asInt() }).isEqualTo(1500L to 9)
        assertThat(scalar("SELECT source_name FROM pawbridge_store.product_search_documents WHERE product_id = ?", created.id!!)).isEqualTo("바뀐 이름")
        assertThatThrownBy { products.updateProduct(99_999_999L, request(ProductUpdateRequest::class.java, """{"name":"x"}""")) }
            .isInstanceOf(StoreInvalidRequestException::class.java)
    }

    @Test
    fun `장바구니에 담기지 않은 상품일 때__삭제하면__삭제 상태로 바꾸고 담긴 상품과 이미 삭제된 상품은 거부한다`() {
        // given
        val free = createProduct("자유", skus = listOf(skuSpec("F-1", 1_000, 1)))
        val carted = createProduct("담김", skus = listOf(skuSpec("C-1", 1_000, 1)))
        execute("INSERT INTO pawbridge_store.carts(id, user_id) VALUES (7700001, 7700101)")
        execute(
            "INSERT INTO pawbridge_store.cart_items(cart_id, sku_id, product_sku_id, quantity) VALUES (7700001, ?, ?, 1)",
            carted.skus!!.single().skuId, carted.skus!!.single().skuId,
        )

        // when
        products.deleteProduct(free.id)

        // then
        assertThat(row("pawbridge_store.products", "id", free.id!!).get("status").asText()).isEqualTo("DELETED")
        assertThat(count("SELECT count(*) FROM pawbridge_store.product_skus WHERE product_id = ?", free.id!!)).`as`("Soft delete").isEqualTo(1)
        assertThatThrownBy { products.deleteProduct(free.id) }.isInstanceOf(StoreConflictException::class.java).hasFieldOrPropertyWithValue("errorCode", "PRODUCT_ALREADY_DELETED")
        assertThatThrownBy { products.deleteProduct(carted.id) }.isInstanceOf(StoreConflictException::class.java).hasFieldOrPropertyWithValue("errorCode", "PRODUCT_IN_CART")
        assertThat(row("pawbridge_store.products", "id", carted.id!!).get("status").asText()).isEqualTo("ACTIVE")
        assertThatThrownBy { products.deleteProduct(99_999_999L) }.isInstanceOf(StoreInvalidRequestException::class.java)
    }

    @Test
    fun `옵션이 상품에 쓰이고 있을 때__그룹과 값의 이름을 바꾸면__영향받는 상품의 검색 문서가 다시 만들어진다`() {
        // given
        val group = options.createOptionGroup(request(OptionGroupRequest::class.java, """{"name":"크기","values":["대"]}"""))
        val large = group.values!!.single().id!!
        val product = createProduct("사료", skus = listOf(skuSpec("O-1", 1_000, 1, large)))
        assertThat(searchOption(product.id!!)).isEqualTo("크기: 대")

        // when
        options.updateOptionValue(large, request(OptionValueRequest::class.java, """{"name":"특대"}"""))
        val afterValue = searchOption(product.id!!)
        options.updateOptionGroup(group.id, request(OptionGroupRequest::class.java, """{"name":"사이즈"}"""))

        // then
        assertThat(afterValue).isEqualTo("크기: 특대")
        assertThat(searchOption(product.id!!)).isEqualTo("사이즈: 특대")
        assertThatThrownBy { options.updateOptionGroup(99_999_999L, request(OptionGroupRequest::class.java, """{"name":"x"}""")) }
            .isInstanceOf(StoreInvalidRequestException::class.java)
    }

    @Test
    fun `쓰이는 옵션과 쓰이지 않는 옵션이 있을 때__삭제하면__쓰이는 것은 거부하고 쓰이지 않는 것만 지운다`() {
        // given
        val used = options.createOptionGroup(request(OptionGroupRequest::class.java, """{"name":"쓰임","values":["값"]}"""))
        val unused = options.createOptionGroup(request(OptionGroupRequest::class.java, """{"name":"안 쓰임","values":["하나","둘"]}"""))
        createProduct("상품", skus = listOf(skuSpec("D-1", 1_000, 1, used.values!!.single().id!!)))
        val extra = options.addOptionValue(unused.id, request(OptionValueRequest::class.java, """{"name":"셋"}"""))

        // when
        options.deleteOptionValue(extra.id)
        options.deleteOptionGroup(unused.id)

        // then
        assertThat(extra.groupId).isEqualTo(unused.id)
        assertThat(count("SELECT count(*) FROM pawbridge_store.option_groups")).isEqualTo(1)
        assertThat(count("SELECT count(*) FROM pawbridge_store.option_values")).isEqualTo(1)
        assertThatThrownBy { options.deleteOptionValue(used.values!!.single().id) }.isInstanceOf(StoreConflictException::class.java).hasFieldOrPropertyWithValue("errorCode", "OPTION_VALUE_IN_USE")
        assertThatThrownBy { options.deleteOptionGroup(used.id) }.isInstanceOf(StoreConflictException::class.java).hasFieldOrPropertyWithValue("errorCode", "OPTION_GROUP_IN_USE")
        assertThat(refusedWith { options.createOptionGroup(request(OptionGroupRequest::class.java, """{"name":"쓰임"}""")) })
            .isEqualTo("OPTION_GROUP_ALREADY_EXISTS")
        val other = options.createOptionGroup(request(OptionGroupRequest::class.java, """{"name":"다른 그룹"}"""))
        assertThat(refusedWith { options.updateOptionGroup(other.id, request(OptionGroupRequest::class.java, """{"name":"쓰임"}""")) })
            .`as`("Renamed to a taken name").isEqualTo("OPTION_GROUP_ALREADY_EXISTS")
    }

    @Test
    fun `저장 전 확인을 지난 뒤 다른 요청이 같은 이름이나 코드를 먼저 저장했을 때__DB가 고유 제약으로 거절하면__같은 409로 바꾸고 다른 제약은 그대로 둔다`() {
        // given
        val renamed = category("바꿀 카테고리")
        val group = options.createOptionGroup(request(OptionGroupRequest::class.java, """{"name":"바꿀 그룹"}"""))
        val before = ContractPostgres.snapshot()

        // when
        // 저장은 생성에서는 save 때, 이름 변경에서는 커밋 때 실패한다. 둘 다 앱이 받는 예외 그대로 변환기에 넘긴다.
        val created = whileWriting("categories", "INSERT", "INSERT INTO pawbridge_store.categories(name) VALUES (NEW.name)") {
            conflictOf { category("새 카테고리") }
        }
        val renamedTo = whileWriting("categories", "UPDATE", "INSERT INTO pawbridge_store.categories(name) VALUES (NEW.name)") {
            conflictOf { categories.updateCategory(renamed.id, categoryUpdate("바뀐 카테고리", null)) }
        }
        val groupRenamedTo = whileWriting("option_groups", "UPDATE", "INSERT INTO pawbridge_store.option_groups(name) VALUES (NEW.name)") {
            conflictOf { options.updateOptionGroup(group.id, request(OptionGroupRequest::class.java, """{"name":"바뀐 그룹"}""")) }
        }
        val skuCode = whileWriting(
            "product_skus",
            "INSERT",
            "INSERT INTO pawbridge_store.product_skus(product_id, sku_code, price, stock_quantity) VALUES (NEW.product_id, NEW.sku_code, 1, 1)",
        ) { conflictOf { createProduct("경쟁 상품", skus = listOf(skuSpec("RACE", 1_000, 1))) } }
        val primaryKey = runCatching { execute("INSERT INTO pawbridge_store.categories(id, name) VALUES (?, '다른 이름')", renamed.id) }.exceptionOrNull()

        // then
        assertThat(listOf(created, renamedTo, groupRenamedTo, skuCode))
            .isEqualTo(listOf("CATEGORY_NAME_ALREADY_EXISTS", "CATEGORY_NAME_ALREADY_EXISTS", "OPTION_GROUP_ALREADY_EXISTS", "SKU_CODE_ALREADY_EXISTS"))
        assertThat(ContractPostgres.snapshot()).`as`("Each refused write rolls back with what cut in").isEqualTo(before)
        assertThat(sqlState(primaryKey)).isEqualTo("23505")
        assertThat(constraints.translate(primaryKey!!)).`as`("A constraint outside the list stays a server error").isNull()
    }
}
