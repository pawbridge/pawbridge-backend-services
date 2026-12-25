package com.pawbridge.backend.store.internal.application

import com.pawbridge.backend.common.error.BusinessException

/**
 * 요청 값은 맞지만 지금 데이터 상태 때문에 처리할 수 없을 때 쓰는 409 오류.
 *
 * 예전에는 이런 경우를 `IllegalStateException`으로 던져 500이 됐고, 공통 처리기로 옮긴 뒤에는 ERROR 로그와
 * 경보까지 남았다. 관리자가 찜을 두 번 누르는 것처럼 정상 사용 중에 생기는 일이라 서버 오류로 다루지 않는다.
 * 데이터 결함이나 트랜잭션 설정 오류처럼 사람이 봐야 하는 경우는 계속 `IllegalStateException`으로 둔다.
 * DB 제약 위반에서 바꾼 경우는 [cause]에 원래 오류를 담는다.
 */
class StoreConflictException(val conflict: Conflict, cause: Throwable? = null) :
    BusinessException(409, conflict.code, conflict.message, cause) {

    // 오류 코드는 API 계약이라 enum 이름과 따로 둔다. 상수 이름을 바꿔도 응답이 바뀌지 않게 하려는 것이다.
    enum class Conflict(val code: String, val message: String) {
        CATEGORY_HAS_CHILDREN("CATEGORY_HAS_CHILDREN", "하위 카테고리가 있어 삭제할 수 없습니다."),
        CATEGORY_IN_USE("CATEGORY_IN_USE", "삭제되지 않은 상품(숨김, 품절 포함)이 쓰는 카테고리는 삭제할 수 없습니다."),
        CATEGORY_NAME_ALREADY_EXISTS("CATEGORY_NAME_ALREADY_EXISTS", "이미 있는 카테고리 이름입니다."),
        OPTION_GROUP_ALREADY_EXISTS("OPTION_GROUP_ALREADY_EXISTS", "이미 있는 옵션 그룹 이름입니다."),
        OPTION_GROUP_IN_USE("OPTION_GROUP_IN_USE", "사용 중인 옵션 그룹은 삭제할 수 없습니다."),
        OPTION_VALUE_IN_USE("OPTION_VALUE_IN_USE", "사용 중인 옵션 값은 삭제할 수 없습니다."),
        PRODUCT_ALREADY_DELETED("PRODUCT_ALREADY_DELETED", "이미 삭제된 상품입니다."),
        PRODUCT_IN_CART("PRODUCT_IN_CART", "장바구니에 담긴 상품은 삭제할 수 없습니다."),
        PRODUCT_NOT_ORDERABLE("PRODUCT_NOT_ORDERABLE", "판매 중인 상품만 주문할 수 있습니다."),
        SKU_CODE_ALREADY_EXISTS("SKU_CODE_ALREADY_EXISTS", "이미 있는 SKU 코드입니다."),
        OUT_OF_STOCK("OUT_OF_STOCK", "재고가 부족합니다."),
        WISHLIST_ALREADY_EXISTS("WISHLIST_ALREADY_EXISTS", "이미 찜한 상품입니다."),

        // 모의 결제 경로다. store는 payment 모듈에 의존할 수 없어, 결제 모듈의 같은 경우와 코드와 문구를 일부러 똑같이 적는다.
        PAYMENT_ORDER_NOT_PAYABLE("PAYMENT_ORDER_NOT_PAYABLE", "결제 대기 상태의 주문만 결제할 수 있습니다."),
    }
}
