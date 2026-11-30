package com.pawbridge.backend.animal.internal.discovery.web

import com.pawbridge.backend.animal.internal.discovery.application.AnimalNotFoundException
import com.pawbridge.backend.animal.internal.discovery.application.SearchProjectionPendingException
import org.springframework.dao.DataAccessException
import org.springframework.http.ResponseEntity
import org.springframework.validation.BindException
import org.springframework.validation.BindingResult
import org.springframework.web.bind.MethodArgumentNotValidException
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.RestControllerAdvice

@RestControllerAdvice(assignableTypes = [AnimalDiscoveryController::class])
class AnimalDiscoveryExceptionHandler {

    @ExceptionHandler(AnimalNotFoundException::class)
    fun notFound(failure: AnimalNotFoundException): ResponseEntity<Failure> = error(404, failure.message)

    @ExceptionHandler(SearchProjectionPendingException::class)
    fun pending(failure: SearchProjectionPendingException): ResponseEntity<Failure> = error(503, failure.message)

    @ExceptionHandler(IllegalArgumentException::class)
    fun invalid(failure: IllegalArgumentException): ResponseEntity<Failure> = error(400, failure.message)

    @ExceptionHandler(BindException::class)
    fun binding(failure: BindException): ResponseEntity<Failure> {
        val conversion = conversionFailure(failure.bindingResult)
        if (conversion != null) {
            return error(400, conversion)
        }
        return error(400, failure.bindingResult.allErrors.first().defaultMessage)
    }

    @ExceptionHandler(MethodArgumentNotValidException::class)
    fun validation(failure: MethodArgumentNotValidException): ResponseEntity<Failure> {
        val conversion = conversionFailure(failure.bindingResult)
        if (conversion != null) {
            return error(400, conversion)
        }
        val message = failure.bindingResult.fieldErrors
            .joinToString(", ") { field -> field.field + ": " + field.defaultMessage }
        return error(400, message)
    }

    @ExceptionHandler(DataAccessException::class)
    fun database(failure: DataAccessException): ResponseEntity<Failure> = error(500, "데이터베이스 오류가 발생했습니다.")

    @ExceptionHandler(Exception::class)
    fun unexpected(failure: Exception): ResponseEntity<Failure> = error(500, "서버 내부 오류가 발생했습니다.")

    @JvmRecord
    data class Failure(
        val code: Int,
        val message: String?,
        val data: Any?,
    )

    private companion object {
        // 검색 조건 글자를 열거형, 숫자, 날짜로 바꾸지 못한 경우다. Spring 문구는 영어이고 내부 타입 이름이 들어 있어
        // 내보내지 않고, 넣은 값도 싣지 않은 채 어느 조건이 틀렸는지만 알린다.
        private fun conversionFailure(result: BindingResult): String? {
            val fields = result.fieldErrors
                .filter { field -> field.isBindingFailure }
                .map { field -> field.field }
                .distinct()
            if (fields.isEmpty()) {
                return null
            }
            return "검색 조건 값이 올바르지 않습니다: " + fields.joinToString(", ")
        }

        private fun error(code: Int, message: String?): ResponseEntity<Failure> {
            return ResponseEntity.status(code).body(Failure(code, message, null))
        }
    }
}
