package com.pawbridge.backend.animal.internal.shelter.domain

/**
 * 보호소 정보 수집기(shelterDirectoryJob)가 공공데이터에서 모은 한 등록 건의 운영시간과 휴무일.
 *
 * 값은 공공데이터 원문 그대로라 빈 값이나 뜻을 알 수 없는 값(휴무일 "0", 시각 ":")이 섞여 있다.
 * 같은 시설이 계약한 시마다 따로 등록돼 등록 건끼리 값이 다르기도 하다. 챗봇에 넣을 글은 [describe]가, 보호소 상세 화면에 줄 칸은 [assemble]이 거르고 모아서 만든다.
 */
data class ShelterPublicHours(
    val weekdayOpen: String?,
    val weekdayClose: String?,
    val weekendOpen: String?,
    val weekendClose: String?,
    val closedDays: String?,
) {
    companion object {
        /**
         * 같은 시설의 등록 건들로 챗봇 프롬프트의 운영시간 칸에 넣을 한 줄 글을 만든다.
         * 예: "평일 09:00~18:00, 휴무 토요일, 일요일 (방문 전 전화 확인 필요)". 쓸 수 있는 값이 하나도 없으면 null이다.
         *
         * 어느 등록 건이 맞는지 알 수 없어서 이렇게 정한다(2026-12-10 운영 366건으로 확인).
         * - 시간: 쓸 수 있는 값의 과반이 같으면 그 값, 과반이 없으면 모든 값이 겹치는 구간. 겹치지 않으면 적지 않는다.
         * - 휴무일: 값을 적은 등록 건의 절반 이상이 적은 요일. 토요일과 일요일이 모두 휴무면 주말 시간은 적지 않는다.
         *   평일이나 주말을 0시부터 24시로 적은 등록 건의 연중무휴는 세지 않는다.
         * 방문자가 보는 글이라 공공데이터 출처와 기준일은 적지 않고 전화 확인 안내만 붙인다.
         */
        fun describe(registrations: List<ShelterPublicHours>): String? {
            val hours = assemble(registrations) ?: return null
            val parts = ArrayList<String>()
            if (hours.weekdayOpen != null) {
                parts.add("평일 ${hours.weekdayOpen}~${hours.weekdayClose}")
            }
            if (hours.weekendOpen != null) {
                parts.add("주말 ${hours.weekendOpen}~${hours.weekendClose}")
            }
            if (hours.closedDays.isNotEmpty()) {
                parts.add("휴무 " + hours.closedDays.joinToString(", "))
            } else if (hours.yearRound) {
                parts.add(NO_HOLIDAY)
            }
            return parts.joinToString(", ") + " (방문 전 전화 확인 필요)"
        }

        /** [describe]와 같은 규칙으로 정한 시간과 휴무일을 칸으로 돌려준다. 보호소 상세 화면이 쓴다. 쓸 수 있는 값이 없으면 null이다. */
        fun assemble(registrations: List<ShelterPublicHours>): ShelterHours? {
            val weekday = agreedRange(registrations.map { hours -> timeRange(hours.weekdayOpen, hours.weekdayClose) })
            var weekend = agreedRange(registrations.map { hours -> timeRange(hours.weekendOpen, hours.weekendClose) })

            // 0시부터 24시로 적은 등록 건의 연중무휴는 시간과 같은 채움 값이라 시간과 함께 버린다.
            val closedAnswers = registrations
                .filterNot { hours -> hours.allDayFiller() && closedDaySet(hours.closedDays)?.isEmpty() == true }
                .mapNotNull { hours -> closedDaySet(hours.closedDays) }
            val closed = DAY_NAMES.filter { day -> closedAnswers.count { answer -> day in answer } * 2 >= closedAnswers.size }
                .takeIf { closedAnswers.isNotEmpty() }
                .orEmpty()
            val noHoliday = closed.isEmpty() && closedAnswers.count { answer -> answer.isEmpty() } * 2 > closedAnswers.size
            if (SATURDAY in closed && SUNDAY in closed) {
                weekend = null
            }
            if (weekday == null && weekend == null && closed.isEmpty() && !noHoliday) {
                return null
            }
            return ShelterHours(weekday?.first, weekday?.second, weekend?.first, weekend?.second, closed, noHoliday)
        }


        /**
         * 공공정보 details(jsonb를 읽은 Map)에서 운영시간 칸만 꺼낸다. details가 없으면 null.
         * 글자가 아닌 값(숫자, null)은 원문 모양이 아니므로 없는 것으로 본다.
         */
        fun fromDetails(details: Map<String, *>?): ShelterPublicHours? {
            if (details == null) {
                return null
            }
            return ShelterPublicHours(
                details["weekdayOpen"] as? String,
                details["weekdayClose"] as? String,
                details["weekendOpen"] as? String,
                details["weekendClose"] as? String,
                details["closedDays"] as? String,
            )
        }

        // 원문 시각은 "09:00" 모양이다. 자정 마감을 적는 곳이 있어 24:00도 받는다.
        private val TIME = Regex("""([01]\d|2[0-3]):[0-5]\d|24:00""")

        // 원문 휴무일은 "토요일+일요일+공휴일" 모양이다. 숫자("0", "1+15+10")는 뜻을 알 수 없어 버린다. 글에는 이 순서로 적는다.
        private const val SATURDAY = "토요일"
        private const val SUNDAY = "일요일"
        private val DAY_NAMES = listOf("월요일", "화요일", "수요일", "목요일", "금요일", SATURDAY, SUNDAY, "공휴일")
        private const val NO_HOLIDAY = "연중무휴"
        private val ALL_DAY = "00:00" to "24:00"

        /**
         * 시작과 끝이 모두 시각 모양이고 서로 다를 때만 구간으로 본다.
         * 00:00~24:00은 실제 24시간 운영이 아니라 채워 넣은 값인 경우가 많아 없는 값으로 본다.
         */
        private fun timeRange(open: String?, close: String?): Pair<String, String>? {
            val start = open?.trim()
            val end = close?.trim()
            if (start == null || end == null) {
                return null
            }
            if (!TIME.matches(start) || !TIME.matches(end)) {
                return null
            }
            val range = start to end
            if (start == end || range == ALL_DAY) {
                return null
            }
            return range
        }

        private fun ShelterPublicHours.allDayFiller(): Boolean =
            isAllDay(weekdayOpen, weekdayClose) || isAllDay(weekendOpen, weekendClose)

        private fun isAllDay(open: String?, close: String?): Boolean = (open?.trim() to close?.trim()) == ALL_DAY

        /** 쓸 수 있는 구간의 과반이 같으면 그 구간, 아니면 모두 겹치는 구간. 시각은 "HH:MM" 고정 폭이라 글자 순서가 시간 순서다. */
        private fun agreedRange(ranges: List<Pair<String, String>?>): Pair<String, String>? {
            val usable = ranges.filterNotNull()
            if (usable.isEmpty()) {
                return null
            }
            val most = usable.groupingBy { range -> range }.eachCount().maxByOrNull { count -> count.value }!!
            if (most.value * 2 > usable.size) {
                return most.key
            }
            val start = usable.maxOf { range -> range.first }
            val end = usable.minOf { range -> range.second }
            return if (start < end) start to end else null
        }

        /** 요일과 공휴일로만 이뤄진 값이면 그 요일들을, 연중무휴면 빈 집합을, 뜻을 알 수 없으면 null을 돌려준다. */
        private fun closedDaySet(value: String?): Set<String>? {
            val text = value?.trim()
            if (text.isNullOrEmpty()) {
                return null
            }
            if (text == NO_HOLIDAY) {
                return emptySet()
            }
            val days = text.split("+").map { day -> day.trim() }
            if (days.any { day -> day !in DAY_NAMES }) {
                return null
            }
            return days.toSet()
        }
    }
}
