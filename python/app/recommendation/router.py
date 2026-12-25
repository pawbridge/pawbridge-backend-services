import logging
from typing import Literal
from fastapi import APIRouter, Depends, HTTPException, Path, Request
from app.internal_auth import require_internal_key
from app.recommendation.service import recommend_animals
from app.gallery.pg_store import RecommendationGalleryUnavailable, RecommendationSourceUnavailable

router = APIRouter()
logger = logging.getLogger(__name__)


@router.get('/{animal_id}/similar', response_model=list[int], dependencies=[Depends(require_internal_key)])
def similar_animals(request: Request, species: Literal['DOG', 'CAT'], animal_id: int = Path(gt=0)):
    refresh = getattr(request.app.state, 'gallery_refresh', None)
    if refresh is not None and not refresh.ready:
        logger.warning('Animal recommendation unavailable: animal_id=%s reason=GALLERY_NOT_READY', animal_id)
        raise HTTPException(503, '추천 자료를 준비하고 있습니다')
    try:
        return recommend_animals(animal_id, species)
    except RecommendationSourceUnavailable:
        # 기준 동물의 벡터가 갤러리에 없다. 대부분 원본 사진이 404라 계속 없고, 방금 등록된 공고는 사진이
        # 보관되고 갤러리에 반영되면 풀린다. 어느 쪽도 고장이 아니라 503 대신 빈 목록으로 답한다. 건수를
        # 이 로그로 세는데, 운영 사진 검색 서비스는 앱 로그를 WARNING부터 남기므로 INFO로 낮추지 않는다.
        logger.warning('Animal recommendation empty: animal_id=%s reason=SOURCE_FEATURES_NOT_READY', animal_id)
        return []
    except Exception as exc:
        reason = ('GALLERY_CONTRACT_UNAVAILABLE' if isinstance(exc, RecommendationGalleryUnavailable)
                  else 'QUERY_FAILED')
        # Exception messages may contain DSNs or signed URLs; never log them or a traceback.
        logger.warning('Animal recommendation unavailable: animal_id=%s reason=%s exception_type=%s',
                       animal_id, reason, type(exc).__name__)
        raise HTTPException(503, '추천 자료를 확인하지 못했습니다. 잠시 후 다시 시도해 주세요') from exc
