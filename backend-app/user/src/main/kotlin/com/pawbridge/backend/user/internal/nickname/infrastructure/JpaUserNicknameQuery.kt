package com.pawbridge.backend.user.internal.nickname.infrastructure

import com.pawbridge.backend.user.api.UserNicknameQuery
import com.pawbridge.backend.user.api.UserNicknameUnavailableException
import com.pawbridge.backend.user.internal.infrastructure.jpa.UserRepository
import jakarta.persistence.PersistenceException
import org.springframework.dao.DataAccessException
import org.springframework.transaction.IllegalTransactionStateException
import org.springframework.transaction.TransactionException
import org.springframework.transaction.support.TransactionOperations
import java.util.Optional

class JpaUserNicknameQuery(
    private val users: UserRepository,
    private val readOnlyTransaction: TransactionOperations,
) : UserNicknameQuery {

    override fun findNickname(userId: Long): Optional<String> {
        try {
            return readOnlyTransaction.execute { users.findNickname(userId) }!!
        } catch (misuse: IllegalTransactionStateException) {
            // JDBC 트랜잭션 안에서 부른 것이다. 조회 불가로 바꾸면 호출한 쪽이 기본 이름을 보여 주어 실수가 숨는다.
            throw misuse
        } catch (exception: PersistenceException) {
            throw UserNicknameUnavailableException(exception)
        } catch (exception: DataAccessException) {
            throw UserNicknameUnavailableException(exception)
        } catch (exception: TransactionException) {
            throw UserNicknameUnavailableException(exception)
        }
    }
}
