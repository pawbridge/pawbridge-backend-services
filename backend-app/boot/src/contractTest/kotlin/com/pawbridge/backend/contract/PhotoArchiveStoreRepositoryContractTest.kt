package com.pawbridge.backend.contract

import com.pawbridge.backend.animal.internal.photoarchive.infrastructure.ArchivedPhoto
import com.pawbridge.backend.animal.internal.photoarchive.infrastructure.PhotoArchiveStore
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.springframework.jdbc.core.JdbcTemplate

/** The APMS photo archive queue on the real tables: discovery, lease claims with SKIP LOCKED, completion and retry. */
@Tag("timezone-sensitive")
class PhotoArchiveStoreRepositoryContractTest : AnimalRepositoryContractBase() {
    private lateinit var store: PhotoArchiveStore

    @BeforeEach
    fun build() {
        store = PhotoArchiveStore(JdbcTemplate(writeSource), writeManager)
        seedShelter(1)
    }

    private fun apms(id: Long, first: String?, second: String? = null, source: String = "APMS_ANIMAL", desertion: String? = "D-$id") {
        seedAnimal(id, 1, apiSource = source, desertionNo = desertion)
        execute("UPDATE pawbridge_animal.animals SET image_url = ?, image_url2 = ? WHERE id = ?", first, second, id)
    }

    private fun archive(animal: Long, slot: Int): String? = scalar(
        "SELECT state || '|' || generation || '|' || attempts || '|' || coalesce(source_url, '-') FROM pawbridge_animal.apms_photo_archive WHERE animal_id = ? AND slot = ?",
        animal, slot,
    )

    @Test
    fun `APMS 동물과 다른 출처 동물이 있을 때__처음 탐색하면__APMS 사진 칸만 대기로 만들고 빈 칸과 다른 출처는 만들지 않는다`() {
        // given
        apms(10, " https://fixture.invalid/a.jpg ", "https://fixture.invalid/b.jpg")
        apms(11, "https://fixture.invalid/c.jpg", "  ")
        apms(12, "https://fixture.invalid/d.jpg", source = "MANUAL")
        apms(13, "https://fixture.invalid/e.jpg", desertion = null)

        // when
        val seen = store.discover(10)

        // then
        assertThat(seen).isGreaterThan(0)
        assertThat(archive(10, 1)).isEqualTo("PENDING|1|0|https://fixture.invalid/a.jpg")
        assertThat(archive(10, 2)).isEqualTo("PENDING|1|0|https://fixture.invalid/b.jpg")
        assertThat(archive(11, 1)).isEqualTo("PENDING|1|0|https://fixture.invalid/c.jpg")
        assertThat(archive(11, 2)).isNull()
        assertThat(count("SELECT count(*) FROM pawbridge_animal.apms_photo_archive WHERE animal_id IN (12, 13)")).isZero()
    }

    @Test
    fun `이미 보관 기록이 있는 사진 주소가 바뀌거나 지워졌을 때__다시 탐색하면__세대를 올리고 대기나 없음으로 되돌린다`() {
        // given
        apms(10, "https://fixture.invalid/a.jpg", "https://fixture.invalid/b.jpg")
        apms(11, "https://fixture.invalid/c.jpg", "https://fixture.invalid/d.jpg")
        store.discover(10)
        store.discover(10)
        execute("UPDATE pawbridge_animal.apms_photo_archive SET state = 'READY', attempts = 2 WHERE animal_id = 10")
        execute("UPDATE pawbridge_animal.apms_photo_archive SET state = CASE slot WHEN 1 THEN 'MISSING' ELSE 'REJECTED' END, attempts = 5 WHERE animal_id = 11")
        execute("UPDATE pawbridge_animal.animals SET image_url = 'https://fixture.invalid/a2.jpg', image_url2 = NULL WHERE id = 10")
        execute("UPDATE pawbridge_animal.animals SET image_url = 'https://fixture.invalid/c2.jpg', image_url2 = 'https://fixture.invalid/d2.jpg' WHERE id = 11")

        // when
        var rounds = 0
        while ((archive(10, 1)!!.startsWith("READY") || archive(11, 1)!!.startsWith("MISSING")) && rounds++ < 5) {
            store.discover(10)
        }

        // then
        assertThat(archive(10, 1)).isEqualTo("PENDING|2|0|https://fixture.invalid/a2.jpg")
        assertThat(archive(10, 2)).isEqualTo("ABSENT|2|0|-")
        assertThat(archive(11, 1)).`as`("A missing source starts over once the shelter replaces the URL").isEqualTo("PENDING|2|0|https://fixture.invalid/c2.jpg")
        assertThat(archive(11, 2)).isEqualTo("PENDING|2|0|https://fixture.invalid/d2.jpg")
    }

    @Test
    fun `이미 훑고 지나간 동물의 사진 주소가 나중에 생기거나 바뀌었을 때__탐색하면__보호소에 있는 동물은 다음 회차에 떠난 동물은 훑기 차례에 대기로 만든다`() {
        // given
        apms(10, null)
        apms(11, "https://fixture.invalid/old.jpg")
        apms(12, null)
        apms(13, "\thttps://fixture.invalid/same.jpg\n", "\t")
        apms(14, "https://fixture.invalid/first.jpg")
        execute("UPDATE pawbridge_animal.animals SET status = 'NOTICE' WHERE id = 11")
        execute("UPDATE pawbridge_animal.animals SET status = 'ADOPTED' WHERE id = 12")
        store.discover(10)
        execute("UPDATE pawbridge_animal.animals SET image_url = 'https://fixture.invalid/late.jpg' WHERE id IN (10, 12)")
        execute("UPDATE pawbridge_animal.animals SET image_url = 'https://fixture.invalid/OLD.jpg' WHERE id = 11")
        execute("UPDATE pawbridge_animal.animals SET image_url2 = 'https://fixture.invalid/second.jpg' WHERE id = 14")

        // when
        val seen = store.discover(10)

        // then
        assertThat(archive(10, 1)).isEqualTo("PENDING|1|0|https://fixture.invalid/late.jpg")
        assertThat(archive(11, 1)).`as`("주소는 대소문자까지 비교한다").isEqualTo("PENDING|2|0|https://fixture.invalid/OLD.jpg")
        assertThat(archive(14, 2)).isEqualTo("PENDING|1|0|https://fixture.invalid/second.jpg")
        assertThat(archive(12, 1)).`as`("보호소를 떠난 동물은 전체 훑기가 맡는다").isNull()
        assertThat(seen).`as`("앞뒤 공백만 다른 13번은 바뀐 것이 아니다").isEqualTo(3)

        // when: 훑기 위치가 맨 위로 돌아온 다음 회차
        store.discover(10)

        // then
        assertThat(archive(12, 1)).isEqualTo("PENDING|1|0|https://fixture.invalid/late.jpg")
    }

    @Test
    fun `사진 주소가 바뀐 동물이 한도보다 많을 때__탐색을 거듭하면__한도만큼 최근 동물부터 처리하고 다음 회차에 이어 간다`() {
        // given
        (10L..12L).forEach { apms(it, null) }
        store.discover(10)
        execute("UPDATE pawbridge_animal.animals SET image_url = 'https://fixture.invalid/' || id || '.jpg' WHERE id IN (10, 11, 12)")

        // when
        store.discover(2)
        val afterFirst = (10L..12L).filter { archive(it, 1) != null }
        store.discover(2)
        val afterSecond = (10L..12L).filter { archive(it, 1) != null }

        // then
        assertThat(afterFirst).containsExactly(11L, 12L)
        assertThat(afterSecond).containsExactly(10L, 11L, 12L)
    }

    @Test
    fun `기한이 된 사진과 안 된 사진과 만료된 임대가 있을 때__받아 가면__기한 순서로 하나만 주고 임대를 건다`() {
        // given
        apms(10, "https://fixture.invalid/a.jpg", "https://fixture.invalid/b.jpg")
        apms(11, "https://fixture.invalid/c.jpg")
        store.discover(10)
        execute("UPDATE pawbridge_animal.apms_photo_archive SET next_attempt_at = $SERVICE_NOW - interval '1 hour'")
        execute("UPDATE pawbridge_animal.apms_photo_archive SET next_attempt_at = $SERVICE_NOW + interval '1 hour' WHERE animal_id = 10 AND slot = 1")
        execute("UPDATE pawbridge_animal.apms_photo_archive SET next_attempt_at = $SERVICE_NOW - interval '3 hour' WHERE animal_id = 10 AND slot = 2")
        execute("UPDATE pawbridge_animal.apms_photo_archive SET next_attempt_at = $SERVICE_NOW - interval '2 hour' WHERE animal_id = 11")

        // when
        val first = store.claim(60).get()
        val second = store.claim(60).get()
        val none = store.claim(60)
        execute("UPDATE pawbridge_animal.apms_photo_archive SET lease_until = $SERVICE_NOW - interval '1 second' WHERE animal_id = 11")
        val reclaimed = store.claim(60).get()
        val reclaimedAgain = store.claim(60)

        // then
        assertThat(first.animalId to first.slot).`as`("The oldest due attempt first").isEqualTo(10L to 2)
        assertThat(second.animalId to second.slot).isEqualTo(11L to 1)
        assertThat(none).`as`("The remaining photo is not due, the others hold leases").isEmpty
        assertThat(reclaimed.animalId).isEqualTo(11)
        assertThat(reclaimedAgain).isEmpty
        assertThat(reclaimed.token).isNotEqualTo(first.token)
        assertThat(archive(11, 1)).startsWith("PROCESSING")
    }

    @Test
    fun `다른 세션이 가장 앞 행을 잠그고 있을 때__받아 가면__잠긴 행을 건너뛰어 다음 행을 받는다`() {
        // given
        apms(10, "https://fixture.invalid/a.jpg")
        apms(11, "https://fixture.invalid/b.jpg")
        store.discover(10)
        execute("UPDATE pawbridge_animal.apms_photo_archive SET next_attempt_at = $SERVICE_NOW - interval '1 hour'")

        // when
        val claimed = ContractPostgres.adminConnection { other ->
            other.autoCommit = false
            other.createStatement().use { it.execute("SELECT 1 FROM pawbridge_animal.apms_photo_archive WHERE animal_id = 10 AND slot = 1 FOR UPDATE") }
            val claim = store.claim(60).get()
            other.rollback()
            claim
        }

        // then
        assertThat(claimed.animalId).`as`("Animal 10 is locked by the other session").isEqualTo(11)
    }

    @Test
    fun `임대를 가진 작업이 끝났을 때__완료하면__보관 정보를 쓰고 대기하며 세대 토큰 만료 원본이 어긋난 작업은 거절한다`() {
        // given
        apms(10, "https://fixture.invalid/a.jpg")
        store.discover(10)
        execute("UPDATE pawbridge_animal.apms_photo_archive SET next_attempt_at = $SERVICE_NOW - interval '1 hour'")
        val claim = store.claim(60).get()
        val photo = ArchivedPhoto(ByteArray(4), "a".repeat(64), "b".repeat(64), "image/webp", 10, 20, "recipe-v1")

        // when
        val staleToken = store.complete(claim.copy(token = "other-token"), photo, 3600)
        val staleGeneration = store.complete(claim.copy(generation = claim.generation + 1), photo, 3600)
        execute("UPDATE pawbridge_animal.animals SET image_url = 'https://fixture.invalid/changed.jpg' WHERE id = 10")
        val sourceChanged = store.complete(claim, photo, 3600)
        execute("UPDATE pawbridge_animal.animals SET image_url = 'https://fixture.invalid/a.jpg' WHERE id = 10")
        execute("UPDATE pawbridge_animal.apms_photo_archive SET lease_until = $SERVICE_NOW - interval '1 second' WHERE animal_id = 10")
        val leaseExpired = store.complete(claim, photo, 3600)
        execute("UPDATE pawbridge_animal.apms_photo_archive SET lease_until = $SERVICE_NOW + interval '1 hour' WHERE animal_id = 10")
        val done = store.complete(claim, photo, 3600)

        // then
        assertThat(listOf(staleToken, staleGeneration, sourceChanged, leaseExpired)).containsOnly(false)
        assertThat(done).isTrue()
        assertThat(archive(10, 1)).startsWith("READY|1|0|")
        assertThat(scalar("SELECT object_key || '|' || content_type || '|' || stored_bytes || '|' || width || 'x' || height || '|' || (lease_token IS NULL) FROM pawbridge_animal.apms_photo_archive WHERE animal_id = 10"))
            .isEqualTo("apms/photos/${"b".repeat(64)}.webp|image/webp|4|10x20|true")
        assertThat(store.complete(claim, photo, 3600)).`as`("The lease is gone after completion").isFalse()
    }

    @Test
    fun `임대를 가진 작업이 실패했을 때__재시도로 기록하면__시도 수를 올리고 다음 시각을 미루며 임대가 없는 작업은 거절한다`() {
        // given
        apms(10, "https://fixture.invalid/a.jpg")
        store.discover(10)
        execute("UPDATE pawbridge_animal.apms_photo_archive SET next_attempt_at = $SERVICE_NOW - interval '1 hour'")
        val claim = store.claim(60).get()

        // when
        val wrongToken = store.retry(claim.copy(token = "other"), "TIMEOUT", 600)
        val retried = store.retry(claim, "TIMEOUT", 600)
        val again = store.retry(claim, "TIMEOUT", 600)

        // then
        assertThat(wrongToken).isFalse()
        assertThat(retried).isTrue()
        assertThat(again).isFalse()
        assertThat(archive(10, 1)).isEqualTo("RETRY|1|1|https://fixture.invalid/a.jpg")
        assertThat(scalar("SELECT error_code || '|' || (next_attempt_at > $SERVICE_NOW) FROM pawbridge_animal.apms_photo_archive WHERE animal_id = 10")).isEqualTo("TIMEOUT|true")
    }

    @Test
    fun `임대를 가진 작업이 원본 없음이나 거절로 끝났을 때__기록하면__그 상태와 시도 수와 이유를 남기고 임대가 없는 작업은 거절한다`() {
        // given
        apms(10, "https://fixture.invalid/a.jpg", "https://fixture.invalid/b.jpg")
        store.discover(10)
        execute("UPDATE pawbridge_animal.apms_photo_archive SET next_attempt_at = $SERVICE_NOW - interval '1 hour', attempts = 2")
        val first = store.claim(60).get()
        val second = store.claim(60).get()
        val (missingClaim, rejectedClaim) = if (first.slot == 1) first to second else second to first

        // when
        val wrongToken = store.missing(missingClaim.copy(token = "other"), "SOURCE_HTTP_404", 172800)
        val missing = store.missing(missingClaim, "SOURCE_HTTP_404", 172800)
        val missingAgain = store.missing(missingClaim, "SOURCE_HTTP_404", 172800)
        val rejected = store.reject(rejectedClaim, "OPTIMIZER_HTTP_422")
        val rejectedAgain = store.reject(rejectedClaim, "OPTIMIZER_HTTP_422")

        // then
        assertThat(listOf(wrongToken, missingAgain, rejectedAgain)).containsOnly(false)
        assertThat(listOf(missing, rejected)).containsOnly(true)
        assertThat(archive(10, 1)).isEqualTo("MISSING|1|3|https://fixture.invalid/a.jpg")
        assertThat(archive(10, 2)).isEqualTo("REJECTED|1|3|https://fixture.invalid/b.jpg")
        assertThat(scalar("SELECT error_code || '|' || (next_attempt_at > $SERVICE_NOW + interval '1 day') || '|' || (lease_token IS NULL) FROM pawbridge_animal.apms_photo_archive WHERE animal_id = 10 AND slot = 1"))
            .isEqualTo("SOURCE_HTTP_404|true|true")
        assertThat(scalar("SELECT error_code || '|' || (lease_token IS NULL) FROM pawbridge_animal.apms_photo_archive WHERE animal_id = 10 AND slot = 2"))
            .isEqualTo("OPTIMIZER_HTTP_422|true")
    }

    @Test
    fun `원본 없음과 거절 상태의 사진이 기한이 됐을 때__받아 가면__공고 중이거나 보호 중인 동물의 원본 없음만 주고 떠난 동물과 거절은 주지 않는다`() {
        // given
        apms(10, "https://fixture.invalid/protected.jpg")
        apms(11, "https://fixture.invalid/adopted.jpg")
        apms(12, "https://fixture.invalid/rejected.jpg")
        apms(13, "https://fixture.invalid/notice.jpg")
        execute("UPDATE pawbridge_animal.animals SET status = 'ADOPTED' WHERE id = 11")
        execute("UPDATE pawbridge_animal.animals SET status = 'NOTICE' WHERE id = 13")
        store.discover(10)
        execute("UPDATE pawbridge_animal.apms_photo_archive SET state = 'MISSING', next_attempt_at = $SERVICE_NOW - interval '1 hour' WHERE animal_id IN (10, 11, 13)")
        execute("UPDATE pawbridge_animal.apms_photo_archive SET state = 'REJECTED', next_attempt_at = $SERVICE_NOW - interval '2 hour' WHERE animal_id = 12")

        // when
        val claimed = listOf(store.claim(60, false), store.claim(60, true)).map { it.map { claim -> claim.animalId }.orElse(null) }
        val rest = store.claim(60, false)

        // then
        assertThat(claimed).containsExactlyInAnyOrder(10L, 13L)
        assertThat(rest).`as`("A departed animal's missing photo and a rejected photo are not retried").isEmpty
    }

    private companion object {
        // The store compares these columns with the database clock of the application session, which is Korean
        // time whatever zone the JVM runs in. The seeding connection follows the JVM zone, so it says the zone.
        const val SERVICE_NOW = "(now() AT TIME ZONE 'Asia/Seoul')"
    }
}
