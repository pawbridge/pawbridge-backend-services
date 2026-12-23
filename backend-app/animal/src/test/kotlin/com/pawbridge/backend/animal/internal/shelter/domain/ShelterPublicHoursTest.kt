package com.pawbridge.backend.animal.internal.shelter.domain

import com.fasterxml.jackson.core.type.TypeReference
import com.fasterxml.jackson.databind.ObjectMapper
import com.pawbridge.backend.animal.internal.shelterdirectory.infrastructure.ShelterPublicDetails
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import java.util.stream.Stream

class ShelterPublicHoursTest {

    @Test
    fun `평일 시각과 휴무일이 있을 때__글로 만들면__전화 확인 안내만 붙이고 출처와 기준일은 적지 않는다`() {
        // given
        val hours = ShelterPublicHours("09:00", "18:00", null, null, "토요일+일요일+공휴일")

        // when
        val text = ShelterPublicHours.describe(listOf(hours))

        // then
        assertEquals("평일 09:00~18:00, 휴무 토요일, 일요일, 공휴일 (방문 전 전화 확인 필요)", text)
    }

    @Test
    fun `주말 시각과 연중무휴가 있을 때__글로 만들면__평일과 주말과 연중무휴를 차례로 적는다`() {
        // given
        val hours = ShelterPublicHours(" 10:00 ", "17:00", "10:00", "15:00", " 연중무휴 ")

        // when
        val text = ShelterPublicHours.describe(listOf(hours))

        // then
        assertEquals("평일 10:00~17:00, 주말 10:00~15:00, 연중무휴 (방문 전 전화 확인 필요)", text)
    }

    @ParameterizedTest
    @MethodSource("junkOnly")
    fun `쓸 수 있는 값이 하나도 없을 때__글로 만들면__null이다`(hours: ShelterPublicHours) {
        // given
        // when
        val text = ShelterPublicHours.describe(listOf(hours))

        // then
        assertNull(text)
    }

    @Test
    fun `시각 하나만 잘못됐을 때__글로 만들면__그 구간만 빼고 나머지는 쓴다`() {
        // given
        val hours = ShelterPublicHours("09:00", "18:00", ":", ":", "0")

        // when
        val text = ShelterPublicHours.describe(listOf(hours))

        // then
        assertEquals("평일 09:00~18:00 (방문 전 전화 확인 필요)", text)
    }

    @Test
    fun `휴무일 요일이 겹치거나 순서가 섞였을 때__글로 만들면__월요일부터 공휴일 순으로 한 번씩 적는다`() {
        // given
        val hours = ShelterPublicHours(null, null, null, null, "공휴일+일요일+월요일+일요일")

        // when
        val text = ShelterPublicHours.describe(listOf(hours))

        // then
        assertEquals("휴무 월요일, 일요일, 공휴일 (방문 전 전화 확인 필요)", text)
    }

    @Test
    fun `평일이 0시부터 24시로 적혔을 때__글로 만들면__그 시간은 빼고 나머지만 쓴다`() {
        // given
        // 공공데이터의 00:00~24:00은 실제 24시간 운영이 아니라 채워 넣은 값인 경우가 많다(2026-12-08 운영 집계 25건).
        val hours = ShelterPublicHours("00:00", "24:00", "09:00", "13:00", "일요일")

        // when
        val text = ShelterPublicHours.describe(listOf(hours))

        // then
        assertEquals("주말 09:00~13:00, 휴무 일요일 (방문 전 전화 확인 필요)", text)
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("sameFacility")
    fun `같은 시설의 등록 건이 여럿일 때__글로 만들면__과반인 값을 쓰고 과반이 없으면 겹치는 구간을 쓴다`(
        case: String,
        registrations: List<ShelterPublicHours>,
        expected: String?,
    ) {
        // given
        // when
        val text = ShelterPublicHours.describe(registrations)

        // then
        assertEquals(expected, text)
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("assembled")
    fun `같은 시설의 등록 건이 여럿일 때__칸으로 정리하면__글과 같은 규칙으로 정한 시간과 휴무일을 돌려준다`(
        case: String,
        registrations: List<ShelterPublicHours>,
        expected: ShelterHours?,
    ) {
        // given
        // when
        val hours = ShelterPublicHours.assemble(registrations)

        // then
        assertEquals(expected, hours)
    }

    @Test
    fun `수집기가 저장한 모양의 details일 때__꺼내면__같은 키 이름으로 운영시간 칸을 채운다`() {
        // given
        // 수집기가 실제로 쓰는 변환(ShelterPublicDetails)으로 만든 뒤 JSON을 거쳐 Map으로 읽는다(jsonb를 읽는 것과 같은 모양).
        // 수집기 쪽 키 이름이 바뀌면 이 시험이 깨진다.
        val written = ShelterPublicDetails.details(
            mapOf(
                "careTel" to "000-0000-0000",
                "weekOprStime" to "09:00",
                "weekOprEtime" to "18:00",
                "weekendOprStime" to "10:00",
                "weekendOprEtime" to "15:00",
                "closeDay" to "일요일+공휴일",
                "lat" to "37.5",
                "lng" to "127.0",
                "dataStdDt" to "2026-01-02",
            ),
        )
        val mapper = ObjectMapper()
        val details = mapper.readValue(mapper.writeValueAsString(written), object : TypeReference<Map<String, Any?>>() {})

        // when
        val hours = ShelterPublicHours.fromDetails(details)

        // then
        assertEquals(ShelterPublicHours("09:00", "18:00", "10:00", "15:00", "일요일+공휴일"), hours)
    }

    @Test
    fun `글자가 아닌 값이나 빠진 키가 있을 때__꺼내면__그 칸만 비운다`() {
        // given
        val details = mapOf("weekdayOpen" to 900, "weekdayClose" to null, "closedDays" to "일요일")

        // when
        val hours = ShelterPublicHours.fromDetails(details)

        // then
        assertEquals(ShelterPublicHours(null, null, null, null, "일요일"), hours)
    }

    @Test
    fun `details가 없을 때__꺼내면__null이다`() {
        // given
        // when
        val hours = ShelterPublicHours.fromDetails(null)

        // then
        assertNull(hours)
    }

    companion object {
        private const val NOTE = " (방문 전 전화 확인 필요)"

        private fun weekday(open: String?, close: String?) = ShelterPublicHours(open, close, null, null, null)

        private fun weekend(open: String?, close: String?, closedDays: String? = null) =
            ShelterPublicHours(null, null, open, close, closedDays)

        private fun closed(days: String?) = ShelterPublicHours(null, null, null, null, days)

        @JvmStatic
        fun junkOnly(): Stream<Arguments> = Stream.of(
            // 모두 비어 있음
            Arguments.of(ShelterPublicHours(null, null, null, null, null)),
            // 공공데이터에 실제로 있는 뜻 모를 값: 시각 ":", 휴무일 "0"
            Arguments.of(ShelterPublicHours(":", ":", ":", ":", "0")),
            // 시작과 끝이 같은 시각, 끝만 있는 시각
            Arguments.of(ShelterPublicHours("09:00", "09:00", null, "18:00", "")),
            // 시각 모양이 아님, 숫자가 섞인 휴무일
            Arguments.of(ShelterPublicHours("9시", "18시", "25:00", "26:00", "1+15+10")),
            // 요일 이름이 아닌 글이 섞인 휴무일
            Arguments.of(ShelterPublicHours(null, null, null, null, "일요일+격주 토요일")),
            // 평일과 주말이 모두 0시부터 24시
            Arguments.of(ShelterPublicHours("00:00", "24:00", " 00:00", "24:00 ", null)),
            // 0시부터 24시와 함께 적힌 연중무휴(늘 연다는 같은 채움 값이라 시간과 함께 버린다)
            Arguments.of(ShelterPublicHours("00:00", "24:00", null, null, "연중무휴")),
            Arguments.of(ShelterPublicHours(null, null, "00:00", "24:00", "연중무휴")),
        )

        @JvmStatic
        fun assembled(): Stream<Arguments> = Stream.of(
            Arguments.of(
                "운영 한국야생동물보호협회 6건 모양: 평일은 과반이 없어 겹치는 구간, 주말은 과반, 휴무는 절반 이상",
                listOf(
                    ShelterPublicHours("09:00", "24:00", null, null, "0"),
                    ShelterPublicHours("00:00", "24:00", "09:00", "17:00", "일요일+공휴일"),
                    ShelterPublicHours("09:00", "18:00", "09:00", "17:00", "0"),
                    ShelterPublicHours("10:00", "17:00", "13:00", "15:00", "일요일"),
                    ShelterPublicHours("10:00", "17:00", null, null, "일요일"),
                    ShelterPublicHours("09:00", "18:00", "09:00", "17:00", "일요일+공휴일"),
                ),
                ShelterHours("10:00", "17:00", "09:00", "17:00", listOf("일요일", "공휴일"), false),
            ),
            Arguments.of(
                "토요일과 일요일이 모두 휴무면 주말 시간은 비운다",
                listOf(ShelterPublicHours("09:00", "18:00", "09:00", "13:00", "토요일+일요일")),
                ShelterHours("09:00", "18:00", null, null, listOf("토요일", "일요일"), false),
            ),
            Arguments.of(
                "연중무휴면 휴무 요일 없이 연중무휴로 표시한다",
                listOf(ShelterPublicHours(null, null, "10:00", "15:00", "연중무휴")),
                ShelterHours(null, null, "10:00", "15:00", emptyList(), true),
            ),
            Arguments.of(
                "쓸 수 있는 값이 하나도 없으면 null이다",
                listOf(ShelterPublicHours("00:00", "24:00", ":", ":", "0")),
                null,
            ),
        )

        @JvmStatic
        fun sameFacility(): Stream<Arguments> = Stream.of(
            Arguments.of("등록 건이 없으면 글이 없다", emptyList<ShelterPublicHours>(), null),
            Arguments.of(
                "쓸 수 있는 값의 과반이 같으면 좁은 값이 섞여도 그 값을 쓴다(운영 부산동물보호센터 모양)",
                listOf(
                    weekday("09:00", "18:00"), weekday("09:00", "18:00"), weekday("09:00", "18:00"),
                    weekday("13:00", "16:00"), weekday("09:00", "16:00"), weekday("00:00", "24:00"), weekday("00:00", "24:00"),
                ),
                "평일 09:00~18:00$NOTE",
            ),
            Arguments.of(
                "과반이 없으면 가장 늦은 시작과 가장 이른 끝을 쓴다(운영 한국야생동물보호협회 모양)",
                listOf(
                    weekday("09:00", "18:00"), weekday("00:00", "24:00"), weekday("09:00", "24:00"),
                    weekday("09:00", "18:00"), weekday("10:00", "17:00"), weekday("10:00", "17:00"),
                ),
                "평일 10:00~17:00$NOTE",
            ),
            Arguments.of(
                "정확히 절반씩이면 과반이 아니므로 겹치는 구간을 쓴다",
                listOf(weekday("10:00", "20:00"), weekday("10:00", "18:00")),
                "평일 10:00~18:00$NOTE",
            ),
            Arguments.of(
                "못 쓰는 값은 과반을 셀 때 빼므로 3건 중 2건이 같으면 그 값이다",
                listOf(
                    weekday("09:00", "18:00"), weekday("09:00", "18:00"), weekday("10:00", "17:00"),
                    weekday(":", ":"), weekday(null, null), weekday("00:00", "24:00"),
                ),
                "평일 09:00~18:00$NOTE",
            ),
            Arguments.of(
                "겹치는 구간이 없으면 그 시간은 적지 않는다",
                listOf(weekday("09:00", "12:00"), ShelterPublicHours("13:00", "18:00", null, null, "일요일")),
                "휴무 일요일$NOTE",
            ),
            Arguments.of(
                "끝과 시작이 맞닿기만 하면 겹치는 구간이 아니다",
                listOf(weekday("09:00", "13:00"), weekday("13:00", "18:00")),
                null,
            ),
            Arguments.of(
                "주말도 평일과 따로 같은 규칙으로 정한다",
                listOf(
                    ShelterPublicHours("09:00", "18:00", "09:00", "14:00", null),
                    ShelterPublicHours("09:00", "18:00", "09:30", "13:00", null),
                    ShelterPublicHours("09:00", "18:00", null, null, null),
                ),
                "평일 09:00~18:00, 주말 09:30~13:00$NOTE",
            ),
            Arguments.of(
                "휴무일은 값을 적은 등록 건의 절반 이상이 적은 요일만 쓴다",
                listOf(closed("토요일+일요일"), closed("일요일"), closed("일요일"), closed("일요일+공휴일"), closed("0"), closed(null)),
                "휴무 일요일$NOTE",
            ),
            Arguments.of(
                "휴무일이 정확히 절반이면 쉬는 날로 본다(쉬는 날에 찾아가게 하지 않는다)",
                listOf(closed("토요일"), closed("일요일")),
                "휴무 토요일, 일요일$NOTE",
            ),
            Arguments.of(
                "연중무휴는 과반이 그렇게 적고 절반 이상이 적은 휴무 요일이 없을 때만 쓴다",
                listOf(closed("연중무휴"), closed("연중무휴"), closed("일요일")),
                "연중무휴$NOTE",
            ),
            Arguments.of(
                "연중무휴가 정확히 절반이고 절반에 이른 휴무 요일도 없으면 휴무일을 적지 않는다",
                listOf(closed("연중무휴"), closed("연중무휴"), closed("일요일"), closed("토요일")),
                null,
            ),
            Arguments.of(
                "0시부터 24시로 적은 등록 건의 연중무휴는 휴무일을 정할 때 세지 않는다",
                listOf(
                    ShelterPublicHours("09:00", "18:00", null, null, "토요일+일요일"),
                    ShelterPublicHours("00:00", "24:00", null, null, "연중무휴"),
                    ShelterPublicHours("00:00", "24:00", "09:00", "13:00", "연중무휴"),
                ),
                "평일 09:00~18:00, 휴무 토요일, 일요일$NOTE",
            ),
            Arguments.of(
                "연중무휴와 휴무 요일이 절반씩이면 휴무 요일을 쓴다",
                listOf(closed("연중무휴"), closed("일요일")),
                "휴무 일요일$NOTE",
            ),
            Arguments.of(
                "토요일과 일요일이 모두 휴무면 주말 시간은 적지 않는다(운영 한국동물구조관리협회 모양의 모순)",
                listOf(weekend("09:00", "16:00", "토요일+일요일"), weekend("09:00", "16:00", "토요일+일요일+공휴일")),
                "휴무 토요일, 일요일, 공휴일$NOTE",
            ),
            Arguments.of(
                "주말 가운데 하루만 휴무면 주말 시간을 그대로 적는다",
                listOf(weekend("09:00", "13:00", "일요일")),
                "주말 09:00~13:00, 휴무 일요일$NOTE",
            ),
        )
    }
}
