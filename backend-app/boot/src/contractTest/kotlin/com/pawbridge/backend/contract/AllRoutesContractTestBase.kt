package com.pawbridge.backend.contract

import java.sql.Timestamp
import java.time.Instant
import org.junit.jupiter.api.AfterAll
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.context.TestPropertySource
import org.testcontainers.containers.GenericContainer
import org.testcontainers.utility.DockerImageName

/**
 * 운영처럼 모든 공개 API를 켠 계약 시험의 기반.
 *
 * [ContractTestBase]의 공유 컨텍스트는 기능 스위치가 꺼져 있어 동물, 상점, 결제, 챗봇 같은 API가 등록되지 않는다.
 * 여기서는 API를 등록하는 스위치만 켜고, 외부로 요청을 보내는 주기 작업(공공데이터, 관광 API, 사진 보관, 보호소 목록
 * 수집) 스위치는 켜지 않는다. 외부 서비스 주소는 접속되지 않는 로컬 포트(9)를 가리키고 비밀값은 시험용 가짜 값이다.
 * 챗봇과 회원 채팅은 시작할 때 Redis에 접속하므로 시험 동안만 Redis 컨테이너를 띄운다.
 *
 * 실종 갤러리 피드(lost-gallery-feed)는 켜지 않는다. 실제 Cloudflare R2 주소 형식만 받아 시험 중 외부로 나갈 수 있고,
 * 파이썬 서비스만 부르는 내부 API다.
 *
 * 설정이 다르므로 일부러 별도 컨텍스트를 쓴다([ContractTestBase] 설명).
 *
 * 방문 수집을 켜면 앱이 시작하면서 `visit_collection`에 수집 시작 줄을 넣는다. 이 줄은 시험의 원상복구(시험마다
 * 기록한 행으로 되돌림) 전에 생겨 남으므로, 이 컨텍스트를 쓰는 시험 클래스가 끝나면 컨텍스트를 띄운 뒤 생긴 줄만
 * 지운다. 지우지 않으면 공유 컨텍스트의 방문 계약("처음 시작한 시각을 지킨다")이 깨진다.
 */
@TestPropertySource(
    properties = [
        "pawbridge.animal-chatbot.enabled=true",
        "pawbridge.animal-commands.enabled=true",
        "pawbridge.animal-discovery.enabled=true",
        "pawbridge.animal-images.enabled=true",
        "pawbridge.animal-lost-search.enabled=true",
        "pawbridge.animal-query.backend=postgresql",
        "pawbridge.animal-recommendations.enabled=true",
        "pawbridge.animal-reports.enabled=true",
        "pawbridge.animal-shelters.enabled=true",
        "pawbridge.animal-statistics.enabled=true",
        "pawbridge.animal-travel.enabled=true",
        "pawbridge.auth.local-enabled=true",
        "pawbridge.chat.enabled=true",
        "pawbridge.chat.namespace=contract",
        "pawbridge.chat.allowed-origins=https://contract.example.test",
        "pawbridge.payments.enabled=true",
        "pawbridge.shelter-commands.enabled=true",
        "pawbridge.store-carts.enabled=true",
        "pawbridge.store-catalog-management.enabled=true",
        "pawbridge.store-catalog.enabled=true",
        "pawbridge.store-direct-orders.enabled=true",
        "pawbridge.store-mock-payment.enabled=true",
        "pawbridge.store-order-administration.enabled=true",
        "pawbridge.store-payment-events.enabled=true",
        "pawbridge.store-wishlist.enabled=true",
        "pawbridge.visits.collection-enabled=true",
        "pawbridge.usage-records.enabled=true",
        "pawbridge.shelter-membership.enabled=true",
        "pawbridge.user-animal-activities.enabled=true",
        "pawbridge.user-store-mypage.enabled=true",
        "pawbridge.home-videos.management-enabled=true",
        "pawbridge.visits.signing-key=Y29udHJhY3Qtbm90LWEtcmVhbC12aXNpdC1zaWduaW5nLWtleS0wMTIz",
        "pawbridge.visits.allowed-origins=https://contract.example.test",
        // 외부 서비스: 접속되지 않는 주소와 가짜 비밀값
        "toss.secret-key=test_sk_contract_not_a_real_key",
        "toss.base-url=http://127.0.0.1:9/v1",
        "python-ai-service.url=http://127.0.0.1:9",
        "python-ai-service.internal-api-key=contract-not-a-real-key",
        "chatbot.security.ip-hash-secret=contract-not-a-real-secret-0123456789",
    ],
)
abstract class AllRoutesContractTestBase : ApiContractTestBase() {
    companion object {
        private const val IMAGE_PROPERTY = "pawbridge.contract.redis-image"
        private const val IMAGE_ENVIRONMENT = "PAWBRIDGE_CONTRACT_REDIS_IMAGE"
        private const val DEFAULT_IMAGE = "pawbridge-it/redis:7.2.16-prodmatch"
        private const val REDIS_PORT = 6379

        /** 이 컨텍스트를 처음 띄우기 시작한 시각. 그 뒤에 생긴 방문 수집 시작 줄만 이 기반이 만든 것이다. */
        @Volatile
        private var contextStartedAt: Instant? = null

        private val redis: GenericContainer<*> by lazy {
            val image = System.getProperty(IMAGE_PROPERTY)?.takeIf { it.isNotBlank() }
                ?: System.getenv(IMAGE_ENVIRONMENT)?.takeIf { it.isNotBlank() }
                ?: DEFAULT_IMAGE
            GenericContainer(DockerImageName.parse(image).asCompatibleSubstituteFor("redis"))
                .withExposedPorts(REDIS_PORT)
                .also { it.start() }
        }

        @JvmStatic
        @DynamicPropertySource
        fun redisProperties(registry: DynamicPropertyRegistry) {
            if (contextStartedAt == null) {
                contextStartedAt = Instant.now()
            }
            registry.add("spring.data.redis.host") { redis.host }
            registry.add("spring.data.redis.port") { redis.getMappedPort(REDIS_PORT) }
        }

        @JvmStatic
        @AfterAll
        fun removeStartupVisitCollection() {
            val startedAt = contextStartedAt ?: return
            ContractPostgres.admin.update(
                "DELETE FROM pawbridge_community.visit_collection WHERE started_at >= ?",
                Timestamp.from(startedAt),
            )
        }
    }
}
