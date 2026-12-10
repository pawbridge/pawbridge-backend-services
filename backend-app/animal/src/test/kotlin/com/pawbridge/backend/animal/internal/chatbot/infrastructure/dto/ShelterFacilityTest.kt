package com.pawbridge.backend.animal.internal.chatbot.infrastructure.dto

import com.pawbridge.backend.animal.internal.command.infrastructure.repository.ShelterRegistration
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import java.util.stream.Stream

class ShelterFacilityTest {

    @ParameterizedTest(name = "{0}")
    @MethodSource("cases")
    fun `등록 건 목록이 있을 때__같은 시설을 찾으면__전화와 도로명 주소와 이름 가운데 둘 이상이 같은 건을 묶는다`(
        case: String,
        shelterId: Long,
        registrations: List<ShelterRegistration>,
        expected: Set<Long>,
    ) {
        // given
        // when
        val ids = ShelterFacility.sameFacility(shelterId, registrations)

        // then
        assertEquals(expected, ids)
    }

    companion object {
        private fun reg(id: Long, name: String?, phone: String?, address: String?) = ShelterRegistration(id, name, phone, address)

        // 1·2(이름+전화)와 3·4(전화+주소)가 따로 묶인 뒤, 5가 1과는 주소+이름으로 4와는 전화+이름으로 이어진다.
        private val bridged = listOf(
            reg(1, "가 병원", "031-000-0001", "경기도 예시시 가나로 1"),
            reg(2, "가 병원", "031-000-0001", null),
            reg(3, "나 센터", "031-000-0002", "경기도 예시시 다라로 2"),
            reg(4, "가 병원", "031-000-0002", "경기도 예시시 다라로 2 (예시동)"),
            reg(5, "가 병원", "031-000-0002", "경기도 예시시 가나로 1 1층"),
        )

        @JvmStatic
        fun cases(): Stream<Arguments> = Stream.of(
            Arguments.of(
                "전화와 도로명 주소가 같으면 주소 뒤에 붙은 글과 이름이 달라도 같은 시설이다(운영 한국야생동물보호협회 모양)",
                1L,
                listOf(
                    reg(1, "가나 보호협회", "031-000-0001", "경기도 예시시 예시구 청곡길 50 (부곡동)"),
                    reg(2, "(사)가나 보호협회", "0310000001", "경기도 예시시 예시구 청곡길 50 (부곡동) 예시시 부곡동 231-5"),
                    reg(3, "다른 병원", "031-000-0009", "경기도 예시시 예시구 청곡길 99"),
                ),
                setOf(1L, 2L),
            ),
            Arguments.of(
                "전화만 같고 주소와 이름이 다르면 다른 시설이다(운영에 다른 도시의 두 곳이 같은 전화로 등록돼 있다)",
                1L,
                listOf(
                    reg(1, "가나 보호소", "062-000-0001", "광주광역시 북구 지야길 2 (지야동)"),
                    reg(2, "다라 동물병원", "062-000-0001", "대구광역시 수성구 용학로 294 (범물동) 2층"),
                ),
                setOf(1L),
            ),
            Arguments.of(
                "이름과 도로명 주소가 같으면 전화가 달라도 같은 시설이고 이름의 띄어쓰기는 보지 않는다",
                2L,
                listOf(
                    reg(1, "제주동물보호센터", "064-000-4067", "제주특별자치도 제주시 첨단동길 184-14 (용강동)"),
                    reg(2, "제주 동물보호센터", "064-000-4065", "제주특별자치도 제주시 첨단동길 184-14 (용강동)"),
                ),
                setOf(1L, 2L),
            ),
            Arguments.of(
                "이름과 전화가 같으면 한쪽이 지번 주소여도 같은 시설이다",
                1L,
                listOf(
                    reg(1, "울산 보호센터", "052-000-6113", "울산광역시 울주군 온양읍 화산발리로 543 (온양읍)"),
                    reg(2, "울산 보호센터", "052-000-6113", "울산광역시 울주군 온양읍 발리 1144"),
                ),
                setOf(1L, 2L),
            ),
            Arguments.of(
                "시도와 구 이름이 바뀌어도 도로명과 건물번호가 같으면 같은 주소로 본다",
                1L,
                listOf(
                    reg(1, "가 동물병원", "032-000-0001", "인천광역시 서구 가현산로23번길 36 (마전동) 4번지"),
                    reg(2, "가 동물의료센터", "032-000-0001", "인천광역시 검단구 가현산로23번길 36 (마전동) 4번지"),
                ),
                setOf(1L, 2L),
            ),
            Arguments.of(
                "거리로 끝나는 도로명도 주소로 읽는다",
                1L,
                listOf(
                    reg(1, "가 입양센터", "052-000-0001", "울산광역시 중구 젊음의거리 31"),
                    reg(2, "나 병원", "052-000-0001", "울산광역시 중구 젊음의거리 31 2층"),
                ),
                setOf(1L, 2L),
            ),
            Arguments.of(
                "직접 맞지 않아도 가운데 등록 건으로 이어지면 한 시설이다(어느 등록 건에서 물어도 답이 같아야 한다)",
                1L,
                listOf(
                    reg(1, "가나 협회", "031-000-9119", "경기도 양주시 남면 상수리 410-1"),
                    reg(2, "가나 협회", "031-000-9119", "경기도 양주시 남면 감악산로 63-37"),
                    reg(3, "가나 협회", "031-000-2851", "경기도 양주시 남면 감악산로 63-37 (남면)"),
                ),
                setOf(1L, 2L, 3L),
            ),
            Arguments.of(
                "뒤에 온 등록 건 하나가 앞의 두 묶음을 이으면 어느 쪽에서 물어도 모두 한 시설이다",
                3L,
                bridged,
                setOf(1L, 2L, 3L, 4L, 5L),
            ),
            Arguments.of(
                "등록 건이 거꾸로 들어와도 묶음은 같다",
                2L,
                bridged.reversed(),
                setOf(1L, 2L, 3L, 4L, 5L),
            ),
            Arguments.of(
                "번길 앞을 띄어 쓴 주소와 붙여 쓴 주소는 같은 주소이고 큰길의 같은 번호 건물과는 다르다",
                1L,
                listOf(
                    reg(1, "가 병원", "032-000-0001", "인천광역시 서구 가현산로23번길 36 (마전동)"),
                    reg(2, "나 센터", "032-000-0001", "인천광역시 서구 가현산로 23번길 36"),
                    reg(3, "다 병원", "032-000-0001", "인천광역시 서구 가현산로 23"),
                ),
                setOf(1L, 2L),
            ),
            Arguments.of(
                "도로명처럼 보이는 지번 주소(원효로2가 84-10)는 도로명 주소로 읽지 않는다",
                1L,
                listOf(
                    reg(1, "가 병원", "02-000-0001", "서울특별시 용산구 원효로2가 84-10"),
                    reg(2, "나 병원", "02-000-0001", "서울특별시 용산구 원효로 2"),
                ),
                setOf(1L),
            ),
            Arguments.of(
                "비어 있는 칸끼리는 같은 값으로 치지 않는다",
                1L,
                listOf(reg(1, null, " ", "주소 없음"), reg(2, null, "", "주소 없음"), reg(3, "", null, null)),
                setOf(1L),
            ),
            Arguments.of(
                "목록에 그 보호소가 없으면 자기 자신만 돌려준다",
                9L,
                listOf(reg(1, "가", "02-000-0000", "서울특별시 강남구 테헤란로 1")),
                setOf(9L),
            ),
        )
    }
}
