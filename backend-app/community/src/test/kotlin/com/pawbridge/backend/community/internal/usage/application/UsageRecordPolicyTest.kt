package com.pawbridge.backend.community.internal.usage.application

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import java.time.Instant

class UsageRecordPolicyTest {
    private val now = Instant.parse("2026-12-31T05:00:00Z")
    private val pageId = "123e4567-e89b-12d3-a456-426614174000"

    private fun item(action: String = "CLICK", page: String = "/animals/:id") = UsageItem(action = action, page = page, pageId = pageId)

    @Test
    fun `이름 붙은 버튼을 눌렀을 때__받으면__행동과 화면, 대상과 일어난 시각을 남긴다`() {
        // given
        val pressed = item().copy(name = "call_shelter", targetType = "animal", targetId = "1187", agoMillis = 4_000)

        // when
        val record = UsageRecordPolicy.accept(pressed, now)!!

        // then
        assertThat(record.action).isEqualTo(UsageAction.CLICK)
        assertThat(record.page).isEqualTo("/animals/:id")
        assertThat(record.pageId.toString()).isEqualTo(pageId)
        assertThat(record.name).isEqualTo("call_shelter")
        assertThat(record.targetType to record.targetId).isEqualTo("animal" to "1187")
        assertThat(record.occurredAt).isEqualTo(now.minusMillis(4_000))
    }

    @ParameterizedTest
    @CsvSource(
        "SCROLL, /animals, 123e4567-e89b-12d3-a456-426614174000",
        "CLICK, https://outside.invalid/, 123e4567-e89b-12d3-a456-426614174000",
        "CLICK, /animals?keyword=secret, 123e4567-e89b-12d3-a456-426614174000",
        "CLICK, /admin/users, 123e4567-e89b-12d3-a456-426614174000",
        "CLICK, //admin/users, 123e4567-e89b-12d3-a456-426614174000",
        "CLICK, /animals, not-a-uuid",
    )
    fun `모르는 행동, 주소가 아닌 화면, 관리자 화면, 잘못된 번호일 때__받으면__버린다`(action: String, page: String, id: String) {
        // given
        val item = UsageItem(action = action, page = page, pageId = id)

        // when
        val record = UsageRecordPolicy.accept(item, now)

        // then
        assertThat(record).isNull()
    }

    @ParameterizedTest
    @CsvSource(
        "/community/8841/, /community/:id",
        "/chats/3f2b8c1e-5d4a-4b6c-9e7f-0a1b2c3d4e5f, /chats/:id",
        "/animals/010-1234-5678, /animals/:id",
        "/order-complete, /order-complete",
        "/, /",
    )
    fun `화면 주소에 번호가 섞여 왔을 때__받으면__번호를 가린 화면 종류로 남긴다`(sent: String, stored: String) {
        // given
        val raw = item(page = sent)

        // when
        val record = UsageRecordPolicy.accept(raw, now)!!

        // then
        assertThat(record.page).isEqualTo(stored)
    }

    @Test
    fun `번호를 가린 뒤 칸 길이를 넘는 주소일 때__받으면__버린다`() {
        // given
        val long = item(page = "/1".repeat(40))

        // when
        val record = UsageRecordPolicy.accept(long, now)

        // then
        assertThat(record).isNull()
    }

    @ParameterizedTest
    @CsvSource("/notes/:id", "/chats/:id", "/orders/:id", "/checkout", "/cart", "/mypage", "/login", "/favorite-animals", "/registered-animals")
    fun `쪽지, 채팅, 주문, 내 정보 화면일 때__받으면__누른 사실만 남기고 대상과 내용은 버린다`(page: String) {
        // given
        val pressed = item(page = page).copy(
            name = "send",
            targetType = "post",
            targetId = "77",
            searchText = "비밀",
            detail = mapOf("to" to "/chats/:id", "region" to "서울"),
        )

        // when
        val record = UsageRecordPolicy.accept(pressed, now)!!

        // then
        assertThat(record.name).isEqualTo("send")
        assertThat(record.targetType).isNull()
        assertThat(record.targetId).isNull()
        assertThat(record.searchText).isNull()
        assertThat(record.detail).isEmpty()
    }

    @ParameterizedTest
    @CsvSource(
        "푸들 010-1234-5678, 푸들 [전화번호]",
        "01012345678 갈색, [전화번호] 갈색",
        "02-123-4567, [전화번호]",
        "02)123-4567, [전화번호]",
        "+82 10-1234-5678, [전화번호]",
        "+821012345678, [전화번호]",
        "0507-1234-5678, [전화번호]",
        "050712345678, [전화번호]",
        "010 - 1234 - 5678, [전화번호]",
        "010–1234–5678, [전화번호]",
        "０１０-１２３４-５６７８, [전화번호]",
        "010/1234/5678, [전화번호]",
        "홍길동@mail.example, [이메일]",
        "900101 - 1234567, [주민등록번호]",
        "2026-12-31 접수, 2026-12-31 접수",
        "서울 2026-01-01 2026-01-31, 서울 2026-01-01 2026-01-31",
        "a.b+c@mail.example, [이메일]",
        "900101-1234567, [주민등록번호]",
        "1234-5678-9012-3456, [카드번호]",
        "경남-사천-2026-00123, 경남-사천-2026-00123",
        "448540202600123, 448540202600123",
    )
    fun `검색어에 연락처나 번호가 있을 때__받으면__그 부분만 가리고 공고번호는 그대로 둔다`(typed: String, stored: String) {
        // given
        val search = item("SEARCH", "/animals").copy(searchText = "  $typed ")

        // when
        val record = UsageRecordPolicy.accept(search, now)!!

        // then
        assertThat(record.searchText).isEqualTo(stored)
    }

    @Test
    fun `검색이 아닌 행동에 검색어가 실려 왔을 때__받으면__검색어를 버린다`() {
        // given
        val pressed = item().copy(searchText = "푸들")

        // when
        val record = UsageRecordPolicy.accept(pressed, now)!!

        // then
        assertThat(record.searchText).isNull()
    }

    @Test
    fun `검색 조건에 정해 두지 않은 칸이 섞여 있을 때__받으면__정한 칸만 남기고 글자 값도 가린다`() {
        // given
        val search = item("SEARCH", "/animals").copy(
            detail = mapOf(
                "species" to "DOG",
                "ageGroup" to listOf("BABY", "ADULT"),
                "breed" to "푸들 010-1234-5678",
                "resultCount" to 42,
                "email" to "a@mail.example",
                "region" to mapOf("nested" to "x"),
                "city" to "가".repeat(200),
            ),
        )

        // when
        val record = UsageRecordPolicy.accept(search, now)!!

        // then
        assertThat(record.detail).isEqualTo(
            mapOf("species" to "DOG", "ageGroup" to listOf("BABY", "ADULT"), "breed" to "푸들 [전화번호]", "resultCount" to 42L),
        )
    }

    @ParameterizedTest
    @CsvSource("40, 40", "0, 0", "7200, 1800")
    fun `화면을 떠났을 때__받으면__머문 시간을 최대 30분까지만 남긴다`(sent: Int, stored: Long) {
        // given
        val left = item("PAGE_LEAVE").copy(detail = mapOf("seconds" to sent, "moved" to true))

        // when
        val record = UsageRecordPolicy.accept(left, now)!!

        // then
        assertThat(record.detail).isEqualTo(mapOf("seconds" to stored, "moved" to true))
    }

    @Test
    fun `머문 시간이 음수이거나 숫자가 아닐 때__받으면__0초로 바꾸지 않고 모름으로 둔다`() {
        // given
        val negative = item("PAGE_LEAVE").copy(detail = mapOf("seconds" to -5))
        val text = item("PAGE_LEAVE").copy(detail = mapOf("seconds" to "forty"))

        // when
        val records = listOf(negative, text).map { UsageRecordPolicy.accept(it, now)!! }

        // then
        assertThat(records).allSatisfy { assertThat(it.detail).doesNotContainKey("seconds") }
    }

    @ParameterizedTest
    @CsvSource("-1000", "3600001")
    fun `지난 시간이 미래이거나 한 시간을 넘을 때__받으면__받은 시각으로 남긴다`(ago: Long) {
        // given
        val item = item().copy(agoMillis = ago)

        // when
        val record = UsageRecordPolicy.accept(item, now)!!

        // then
        assertThat(record.occurredAt).isEqualTo(now)
    }

    @Test
    fun `이름이나 대상 형식이 정한 모양이 아닐 때__받으면__행동은 남기고 그 값만 비운다`() {
        // given
        val odd = item().copy(name = "버튼에 적힌 글자", targetType = "member", targetId = "7")

        // when
        val record = UsageRecordPolicy.accept(odd, now)!!

        // then
        assertThat(record.name).isNull()
        assertThat(record.targetType).isNull()
        assertThat(record.targetId).isNull()
    }

    @ParameterizedTest
    @CsvSource(
        nullValues = ["-"],
        value = [
            "Mozilla/5.0 (iPhone; CPU iPhone OS 27_2 like Mac OS X), MOBILE",
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64), DESKTOP",
            "'', -",
            "-, -",
        ],
    )
    fun `브라우저 정보가 주어졌을 때__기기를 나누면__종류만 돌려주고 없으면 모름이다`(userAgent: String?, expected: UsageDevice?) {
        // given
        // when
        // then
        assertThat(UsageDevice.fromUserAgent(userAgent)).isEqualTo(expected)
    }
}
