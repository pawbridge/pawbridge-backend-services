package com.pawbridge.backend.boot.configuration

import com.pawbridge.backend.user.internal.infrastructure.UserRollbackCharsetTranslator
import com.pawbridge.backend.user.internal.nickname.application.ChangeUserNickname
import com.pawbridge.backend.user.internal.nickname.application.UserNicknameStore
import com.pawbridge.backend.user.internal.nickname.infrastructure.JdbcUserNicknameStore
import com.pawbridge.backend.user.internal.nickname.web.UserNicknameController
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.context.annotation.Import
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.transaction.annotation.EnableTransactionManagement
import java.time.Clock

@Configuration(proxyBeanMethods = false)
@EnableTransactionManagement(proxyTargetClass = true)
@Import(ServiceClockConfiguration::class)
class UserNicknameConfiguration {
    @Bean
    fun userNicknameStore(
        @Qualifier("writeJdbc") jdbc: JdbcTemplate,
        @Qualifier("serviceClock") clock: Clock,
    ): UserNicknameStore {
        return JdbcUserNicknameStore(jdbc, clock)
    }

    @Bean
    fun changeUserNickname(users: UserNicknameStore): ChangeUserNickname {
        return ChangeUserNickname(users)
    }

    @Bean
    fun userNicknameController(change: ChangeUserNickname): UserNicknameController {
        return UserNicknameController(change)
    }

    /** 닉네임, 관리자 회원 수정, 보호소 신청이 회원 문자셋 제약에 걸린 오류를 400으로 바꾼다. */
    @Bean
    fun userRollbackCharsetTranslator(): UserRollbackCharsetTranslator {
        return UserRollbackCharsetTranslator()
    }
}
