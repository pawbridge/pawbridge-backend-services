package com.pawbridge.backend.store.internal.infrastructure

import com.pawbridge.backend.common.error.BusinessException
import com.pawbridge.backend.common.error.BusinessExceptionTranslator
import com.pawbridge.backend.store.internal.application.StoreConflictException
import com.pawbridge.backend.store.internal.application.StoreConflictException.Conflict
import org.postgresql.util.PSQLException
import java.sql.SQLException
import java.util.ArrayDeque
import java.util.Collections
import java.util.IdentityHashMap

/**
 * DB가 상점 고유 제약으로 저장을 거절한 오류를 409 업무 충돌로 바꾼다.
 *
 * 흔한 충돌은 서비스가 저장 전에 확인해 같은 409로 답한다. DB 제약에 걸리면 Hibernate가 SQL 오류를 ERROR로
 * 남겨 경보가 울리기 때문이다. 그래도 두 요청이 거의 동시에 오면 둘 다 "없음"을 보고 저장해 뒤 요청이 DB 제약에
 * 걸린다. 이 경쟁의 응답만 여기서 바꾼다(ERROR 로그는 그대로 남는다).
 * 목록에 없는 제약은 사람이 봐야 하는 결함일 수 있어 바꾸지 않고 500과 경보로 둔다.
 *
 * 카테고리 외래 키 위반은 여기서 바꾸지 않는다. 카테고리를 지울 때와 상품을 저장할 때 DB가 같은 표와 같은
 * 제약 이름을 알려 줘서, 이 자리에서는 "사용 중"인지 "카테고리가 사라졌는지" 가를 수 없다. 카테고리 삭제
 * 경로가 자기 트랜잭션 안에서 직접 바꾼다.
 */
class StoreConstraintConflictTranslator : BusinessExceptionTranslator {
    override fun translate(failure: Throwable): BusinessException? {
        val conflict = StoreConstraintViolations.of(failure).firstNotNullOfOrNull { UNIQUE_CONFLICTS[it] } ?: return null
        return StoreConflictException(conflict, failure)
    }

    private companion object {
        val UNIQUE_CONFLICTS = mapOf(
            StoreConstraintViolations.unique("ukt8o6pivur7nn124jehx7cygw5") to Conflict.CATEGORY_NAME_ALREADY_EXISTS,
            StoreConstraintViolations.unique("uk6h9l8ox1btal6pp5iov8of08j") to Conflict.OPTION_GROUP_ALREADY_EXISTS,
            StoreConstraintViolations.unique("uk7j7kyn1tsyb9xlluxn1x62us0") to Conflict.SKU_CODE_ALREADY_EXISTS,
        )
    }
}

/**
 * 상점 스키마 제약 위반을 예외의 원인 사슬에서 찾는다.
 *
 * 제약 이름은 운영 DB(12-23 조회)와 `db/postgresql/store/V1__store_schema.sql`에서 같은지 확인했고,
 * `StoreCatalogWriteJpaContractTest`가 진짜 DB로 이름을 고정한다. PostgreSQL은 따옴표 없는 제약 이름을
 * 소문자로 저장하고 알려 준다.
 */
internal object StoreConstraintViolations {
    private const val STORE_SCHEMA = "pawbridge_store"
    private const val UNIQUE_VIOLATION = "23505"
    private const val FOREIGN_KEY_VIOLATION = "23503"

    /** 상품이 카테고리를 가리키는 외래 키 위반. */
    val CATEGORY_REFERENCE = Violation(FOREIGN_KEY_VIOLATION, "fkog2rp4qthbtt2lfyhfo32lsw9")

    fun unique(constraint: String) = Violation(UNIQUE_VIOLATION, constraint)

    /** [failure] 안에 든 상점 스키마 제약 위반들. 제약 위반은 Spring과 Hibernate 예외에 여러 겹 감싸여 온다. */
    fun of(failure: Throwable): List<Violation> {
        val found = ArrayList<Violation>()
        val visited: MutableSet<Throwable> = Collections.newSetFromMap(IdentityHashMap())
        val pending = ArrayDeque<Throwable>()
        pending.add(failure)
        while (pending.isNotEmpty()) {
            val cause = pending.removeFirst()
            if (!visited.add(cause)) {
                continue
            }
            if (cause is PSQLException) {
                val details = cause.serverErrorMessage
                if (details != null && details.schema == STORE_SCHEMA) {
                    found.add(Violation(cause.sqlState, details.constraint))
                }
            }
            val nested = cause.cause
            if (nested != null) {
                pending.addLast(nested)
            }
            // 배치 저장이면 제약 정보가 JDBC 다음 예외에 들어 있다.
            if (cause is SQLException) {
                val next = cause.nextException
                if (next != null) {
                    pending.addLast(next)
                }
            }
        }
        return found
    }

    data class Violation(val sqlState: String?, val constraint: String?)
}
