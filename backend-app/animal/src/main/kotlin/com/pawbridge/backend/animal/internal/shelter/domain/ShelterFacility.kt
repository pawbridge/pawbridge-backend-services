package com.pawbridge.backend.animal.internal.chatbot.infrastructure.dto

import com.pawbridge.backend.animal.internal.command.infrastructure.repository.ShelterRegistration

/**
 * 공공데이터에는 한 시설이 계약한 시마다 따로 등록돼 있다(2026-12-10 운영 366건 가운데 115건이 25개 시설에 몰려 있다).
 * 등록 건마다 운영시간이 달라 어느 공고에서 묻느냐에 따라 답이 갈리므로, 같은 시설의 등록 건을 찾아 한 번에 본다.
 */
object ShelterFacility {
    // 주소에서 도로명(번길 포함)과 건물번호만 본다. 뒤에 붙는 동 이름, 건물 이름, 층과 시도·구 이름 변경은 같은 주소로 친다.
    // "가현산로 23번길 36"과 "가현산로23번길 36"은 같게, 번호 뒤에 글자가 바로 붙는 "원효로2가 84-10"(지번)은 주소로 읽지 않는다.
    private val ROAD_ADDRESS = Regex("""([가-힣0-9]+(?:로|길|거리))\s*(\d+번[가-힣]?길)?\s*(\d+(?:-\d+)?)(?![가-힣0-9])""")
    private val NOT_DIGIT = Regex("""\D""")
    private val SPACE = Regex("""\s+""")

    /**
     * [shelterId]와 같은 시설인 등록 건의 id(자기 자신 포함).
     *
     * 전화번호(숫자만), 도로명 주소, 이름(띄어쓰기 무시) 가운데 둘 이상이 같으면 같은 시설로 본다. 전화만 같으면 묶지 않는다
     * (운영에 서로 다른 도시의 두 곳이 같은 전화로 등록돼 있다). 직접 맞지 않아도 다른 등록 건을 거쳐 이어지면 한 시설이다.
     * 그래야 어느 등록 건에서 물어도 같은 묶음이 나온다.
     */
    fun sameFacility(shelterId: Long, registrations: List<ShelterRegistration>): Set<Long> {
        val group = HashMap<Long, Long>()
        fun root(id: Long): Long {
            var current = id
            while (group.getValue(current) != current) {
                current = group.getValue(current)
            }
            return current
        }

        val firstWithKey = HashMap<String, Long>()
        for (registration in registrations) {
            group[registration.id] = registration.id
            for (key in pairKeys(registration)) {
                val other = firstWithKey.putIfAbsent(key, registration.id) ?: continue
                group[root(registration.id)] = root(other)
            }
        }
        if (shelterId !in group) {
            return setOf(shelterId)
        }
        val target = root(shelterId)
        return registrations.map { registration -> registration.id }.filter { id -> root(id) == target }.toSet()
    }

    /** 세 칸 가운데 값이 있는 둘씩을 묶은 열쇠. 열쇠가 하나라도 같으면 둘 이상이 같은 것이다. */
    private fun pairKeys(registration: ShelterRegistration): List<String> {
        val phone = registration.phone?.replace(NOT_DIGIT, "")?.takeIf { digits -> digits.isNotEmpty() }
        val road = registration.address?.let { address -> ROAD_ADDRESS.find(address) }
            ?.let { match -> match.groupValues[1] + match.groupValues[2] + " " + match.groupValues[3] }
        val name = registration.name?.replace(SPACE, "")?.takeIf { text -> text.isNotEmpty() }

        val keys = ArrayList<String>()
        if (phone != null && road != null) {
            keys.add("phone+road|$phone|$road")
        }
        if (phone != null && name != null) {
            keys.add("phone+name|$phone|$name")
        }
        if (road != null && name != null) {
            keys.add("road+name|$road|$name")
        }
        return keys
    }
}
