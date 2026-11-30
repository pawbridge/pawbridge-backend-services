# Mac 네이티브 vision·임베딩 전용 패키지. 검사 환경에는 설치하지 않으므로 모든 이름을 Any로 본다(python/typings/README.md).
from typing import Any

def __getattr__(name: str) -> Any: ...
