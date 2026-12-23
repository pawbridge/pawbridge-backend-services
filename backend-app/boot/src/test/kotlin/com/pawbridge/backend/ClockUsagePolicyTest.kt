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

    @Test
    fun `운영 코드 전체를 훑으면__UTC 시계를 받아 쓰는 곳은 알려진 목록뿐이다`() {
        // when
        val found = occurrences(UTC_CLOCK_USE)

        // then
        assertThat(found).`as`("readClock (UTC) taken instead of serviceClock, by file")
            .containsExactlyInAnyOrderEntriesOf(KNOWN_UTC_CLOCK_USE)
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
        val UTC_CLOCK_USE = Regex("""@Qualifier\("readClock"\)""")
        const val SERVICE_CLOCK = "boot/ServiceClockConfiguration.kt"

        // Suppliers that feed stored timestamps: they move together with the UTC calendar of their writer.
        val KNOWN_NOW_WITHOUT_CLOCK = mapOf(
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
        )

        // These take only the instant, or name the Korean zone themselves, so the UTC zone of the clock does not show.
        // Code that takes the date or the wall clock from its clock needs serviceClock.
        val KNOWN_UTC_CLOCK_USE = mapOf(
            "boot/AnimalTravelCollectionConfiguration.kt" to 1,
            "boot/HomeVideoManagementConfiguration.kt" to 3,
            "boot/HomeVideoReadConfiguration.kt" to 1,
            "boot/MemberChatConfiguration.kt" to 1,
            "boot/MemberChatTransportConfiguration.kt" to 3,
            "boot/NoteBlockCreateConfiguration.kt" to 1,
            "boot/NoteDeletionConfiguration.kt" to 1,
            "boot/NoteExpiryConfiguration.kt" to 1,
            "boot/NoteFavoriteConfiguration.kt" to 1,
            "boot/NoteNotificationsReadConfiguration.kt" to 1,
            "boot/NoteReadStreamConfiguration.kt" to 2,
            "boot/NoteSendConfiguration.kt" to 1,
            "boot/PrivateNoteListConfiguration.kt" to 1,
            "boot/PrivateNoteReadConfiguration.kt" to 1,
            "boot/ShelterMembershipConfiguration.kt" to 1,
            "boot/SignupStatisticsReadConfiguration.kt" to 1,
            "boot/VisitCollectionConfiguration.kt" to 2,
            "boot/VisitReadConfiguration.kt" to 1,
        )
    }
}
