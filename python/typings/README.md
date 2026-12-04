# pyright용 빈 타입 파일

pyright는 운영 python-api 이미지와 같은 의존성(`-c constraints.txt -r requirements.txt`)을 설치한 환경에서 돌린다.
Mac 네이티브 vision·임베딩 전용 패키지는 그 환경에 없다(`requirements-lost-mps.txt`, `requirements-embedding.txt`).

- `sam3`는 해시를 확인한 패치 소스로만 설치한다.
- Mac arm64에 고정한 판(`deploy/macos/*.constraints.txt`)은 Linux CI에 그대로 깔 수 없다.
- `torch`는 크다.

그래서 이 폴더에 패키지 경로마다 모든 이름을 `Any`로 보는 빈 `.pyi` 파일을 둔다.
이 패키지들을 부르는 방법은 검사하지 않고, Mac 네이티브 가상환경의 시험으로 확인한다.
우리 모듈을 지우거나 이름을 바꾸면 "모듈을 못 찾음" 오류로 잡힌다.

vision 전용 패키지를 새로 import하면 pyright가 `Import "..." could not be resolved`를 낸다.
그 경로의 파일을 같은 내용으로 더한다. 예: `torch.nn.functional` → `torch/nn/functional.pyi`.
`requirements.txt`에 있는 패키지는 여기에 두지 않는다. 실제 타입으로 검사해야 한다.

이 줄은 push마다 자동 리뷰가 다시 도는지 확인하려는 시험 PR의 변경이다. 병합하지 않는다.
둘째 변경: 내용을 바꾼 push에서 리뷰가 다시 도는지 본다.
