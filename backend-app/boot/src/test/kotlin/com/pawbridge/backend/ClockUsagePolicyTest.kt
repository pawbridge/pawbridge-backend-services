package com.pawbridge.backend

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import kotlin.io.path.extension
import kotlin.io.path.isRegularFile
import kotlin.io.path.readLines
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * The service has one clock (`serviceClock`, Korean time). Production code must not read the current time without
 * a clock and must not create a clock of its own; both make the result depend on the zone of the JVM.
 *
 * The places that still do are listed below with their counts. The list may only shrink: fix a place, then lower
 * or remove its entry. A new place, or a count that does not match, fails this test.
 */
class ClockUsagePolicyTest {
    @Test
    fun `운영 코드 전체를 훑으면__시계 없이 지금을 구하는 곳은 알려진 목록뿐이다`() {
        // when
        val found = occurrences(NOW_WITHOUT_CLOCK)

        // then
        assertThat(found).`as`("now() without a clock, by file").containsExactlyInAnyOrderEntriesOf(KNOWN_NOW_WITHOUT_CLOCK)
    }

    @Test
    fun `운영 코드 전체를 훑으면__시계를 만드는 곳은 서비스 시계 설정과 알려진 목록뿐이다`() {
        // when
        val found = occurrences(CLOCK_CREATION)

        // then
        assertThat(found).`as`("Clock created outside serviceClock, by file")
            .containsExactlyInAnyOrderEntriesOf(KNOWN_CLOCK_CREATION + (SERVICE_CLOCK to 1))
    }

    private fun occurrences(pattern: Regex): Map<String, Int> {
        val root = backendRoot()
        val counts = sortedMapOf<String, Int>()
        MODULES.forEach { module ->
            val main = root.resolve(module).resolve("src/main")
            if (!Files.isDirectory(main)) return@forEach
            Files.walk(main).use { paths ->
                paths.filter { it.isRegularFile() && (it.extension == "kt" || it.extension == "java") }.forEach { file ->
                    val count = file.readLines().filterNot { it.trimStart().startsWith("//") || it.trimStart().startsWith("*") }
                        .sumOf { line -> pattern.findAll(line).count() }
                    if (count > 0) counts.merge(module + "/" + file.fileName.toString(), count, Int::plus)
                }
            }
        }
        return counts
    }

    private fun backendRoot(): Path {
        var directory: Path? = Paths.get("").toAbsolutePath()
        while (directory != null && !Files.exists(directory.resolve("settings.gradle"))) directory = directory.parent
        return checkNotNull(directory) { "settings.gradle not found above the working directory" }
    }

    private companion object {
        val MODULES = listOf("animal", "boot", "common", "community", "payment", "store", "user")
        val NOW_WITHOUT_CLOCK = Regex(
            """\b(LocalDate|LocalDateTime|LocalTime|Instant|Year|YearMonth|ZonedDateTime|OffsetDateTime)\.now\(\)""" +
                """|\bSystem\.currentTimeMillis\(\)|(?<![A-Za-z.])Date\(\)""",
        )
        val CLOCK_CREATION = Regex("""\bClock\.(system|systemUTC|systemDefaultZone|fixed|offset|tick)\w*\(""")
        const val SERVICE_CLOCK = "boot/ServiceClockConfiguration.kt"

        // Reads that only need a date (age, today): to be moved to serviceClock next.
        // Suppliers that feed stored timestamps: they move together with the UTC calendar of their writer.
        val KNOWN_NOW_WITHOUT_CLOCK = mapOf(
            "animal/Animal.kt" to 2,
            "animal/JdbcAnimalDiscovery.kt" to 4,
            "animal/JdbcAnimalMemberReads.kt" to 1,
            "animal/JdbcAnimalRecommendations.kt" to 1,
            "animal/JdbcAnimalFavoriteCounts.kt" to 1,
            "animal/PostgresqlTravelCatalog.kt" to 1,
            "boot/AdminUserUpdateConfiguration.kt" to 1,
            "user/JdbcAdminUserUpdate.kt" to 1,
            "user/JdbcShelterMembership.kt" to 1,
            "user/JdbcSocialLogin.kt" to 1,
            "user/JdbcUserAnimalActivities.kt" to 1,
            "user/JdbcUserNicknameStore.kt" to 1,
            "user/JwtSessionTokens.kt" to 1,
        )

        // Clocks made before serviceClock existed. Each one changes what is stored or compared, so it moves
        // together with the stored values of its tables.
        val KNOWN_CLOCK_CREATION = mapOf(
            "animal/AnimalCommandService.kt" to 1,
            "animal/AnimalItemWriter.kt" to 1,
            "animal/JdbcAnimalStatistics.kt" to 1,
            "boot/AnimalApmsCollectionConfiguration.kt" to 2,
            "boot/AnimalGalleryFeedConfiguration.kt" to 1,
            "boot/ChatbotRetentionConfiguration.kt" to 1,
            "boot/HomeVideoReadConfiguration.kt" to 1,
            "boot/PaymentConfirmationConfiguration.kt" to 1,
            "boot/ShutdownDiagnosticsConfiguration.kt" to 1,
            "boot/StorePaymentEventsConfiguration.kt" to 1,
            "boot/StoreWishlistConfiguration.kt" to 1,
            "boot/UserAnimalActivitiesConfiguration.kt" to 1,
            "community/JdbcCommentDeletion.kt" to 1,
            "community/JdbcCommentWriter.kt" to 1,
            "community/JdbcPostDeletion.kt" to 1,
            "community/JdbcPostWriter.kt" to 1,
        )
    }
}
