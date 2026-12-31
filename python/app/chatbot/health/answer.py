"""검수된 해설을 근거로 답변을 만들고 검사한다(RAG의 생성 단계).

흐름: 찾은 해설 → 근거 묶기(번호) → 프롬프트 → LLM → 답 검사 → 출처 조립.
LLM에는 번호와 문장만 넘기고, 출처 이름과 링크는 코드가 해설 파일에서 붙인다.
"""

import json
import re
from dataclasses import dataclass, field
from enum import Enum, auto
from typing import Final, Literal

from app.chatbot.health.knowledge import HealthEntry, HealthFact
from app.chatbot.health.retriever import HealthMatch, normalize_species

Section = Literal["summary", "cautions"]

# Gemini는 근거 번호를 [1]뿐 아니라 [1, 3]처럼 묶어 쓰기도 한다.
CITATION = re.compile(r"\[(\d+(?:\s*,\s*\d+)*)\]")
# 줄바꿈은 남기려고 번호 앞의 공백과 탭만 같이 지운다.
CITATION_WITH_SPACE = re.compile(r"[ \t]*\[\d+(?:\s*,\s*\d+)*\]")
JSON_OBJECT = re.compile(r"\{.*\}", re.DOTALL)
SENTENCE_END = re.compile(r"(?<=[.!?。])\s+")
# 백엔드가 답을 저장하는 chatbot_messages.content가 1000자라 그 아래로 자른다.
MAX_ANSWER_CHARS = 900

# 화면에는 출처와 해설 칸이 없으므로 대체 답변은 그 칸을 가리키지 않는다.
# '검수된'은 수의사 검수로 읽힐 수 있어 쓰지 않는다.
FALLBACK_ANSWER = (
    "이 질문에는 지금 자세히 답하기 어렵습니다. "
    "공고에 적힌 상태와 치료 여부는 보호소에, 정확한 건강 상태는 동물병원 진료로 확인해 주세요."
)
# 약을 먹이라는 답을 막았을 때 보낸다. 검사가 좋은 답을 잘못 막아도 약 질문에 맞는 안내가 나가게 한다.
MEDICINE_FALLBACK = (
    "약의 종류와 먹이는 방법은 수의사가 정해야 해서 여기서 알려 드릴 수 없습니다. "
    "동물병원 진료부터 받고, 지금까지 받은 치료는 보호소에 물어보세요."
)
NO_EVIDENCE_FALLBACK = (
    "이 질문에 맞는 건강 정보가 없어 자세히 답하기 어렵습니다. "
    "공고에 적힌 상태와 치료 여부는 보호소에 문의하고, 정확한 건강 상태는 동물병원 진료로 확인해 주세요."
)

# 답변에서 막는 표현 두 묶음.
# 의학 표현은 근거가 있든 없든 건강 해설 RAG가 켜진 답변 전체에서 막는다.
MEDICAL_FORBIDDEN = [
    re.compile(r"완치"),
    # "처방받으세요"는 누구에게 받으라는지에 따라 달라서 medicine_problem에서 본다.
    re.compile(r"투여(하|받으)?세요|처방(하)?세요"),
    re.compile(r"(바르|발라)\s?(주)?세요"),
    re.compile(r"\d+\s?(mg|ml|㎎|㎖|밀리그램|밀리리터)"),
    re.compile(r"회복(됩니다|될 거|할 거)"),
    re.compile(r"안심(하셔도|해도|하세요)"),
]
# 약 이야기는 따로 본다(medicine_problem). 문장마다 "약 … 먹이/먹여"와 횟수·방법("하루 두 번", "섞어")을 찾고,
# 그 자리 뒤가 거절이나 주의(MEDICINE_REFUSAL), 묻고 미루는 말(DEFERRED)일 때만 통과시킨다. 모르는 꼴은 막는 쪽이다.
# 막을 말을 적는 방식은 "먹이셔도 됩니다", "먹이고 지켜보세요"처럼 적지 않은 꼴이 모두 통과해서 쓰지 않는다
# (12/30에 다시 견줬을 때도 test_health_answer.py의 나쁜 문장 29개를 놓쳤다).
# 12/30 운영에 약 질문 150개를 물었더니 모델은 한 번도 먹이는 법을 알려 주지 않았는데, 전 규칙이 수의사에게 미룬 답 24건을 막고
# "약은 하루 두 번 먹이세요"는 통과시켰다. 전 규칙은 "약을 먹이"가 붙은 자리만 보고, 정해 둔 낱말로 끝나는 문장만 풀어 줬다.
# 한계: 이 검사는 마지막 그물이고, 막는 일은 지시문과 모델이 한다. 규칙을 모르는 쪽이 새로 쓴 나쁜 답을 넣으면 말투가 다양할수록 덜 막는다(12/30 120개 중 82개, 12/31 160개 중 55개와 240개 중 93개).
#   "챙겨 주다", "급여하다"까지 막아 봤더니 "약을 먹는 동안에는 깨끗한 물을 주세요" 같은 정상 답을 훨씬 많이 막아서 뺐다(12/31).
# - 거절 문장 뒤 다른 문장에서 약 이름 없이 허락하는 답("먹이지 마세요. 그래도 반 알은 괜찮습니다").
# - 약 낱말이 없는 답("두 번치를 한 번에 먹여도 괜찮습니다"), 여기 적지 않은 방법("입 안쪽에 넣고 입을 잡아 주세요").
# - 약을 미룬 뒤 "주다"나 "먹이다" 없이 횟수만 이어 말하는 답("보통 한 달에 한 번 예방합니다", "하루 두 번 먹습니다").
# - 돌려 말한 권유("보조제를 잠들기 전에 주는 것을 추천드려요").
# "약 10일", "약 한 시간", "만약", "예약", "치약", "면역이 약한"은 약이 아니다. "약"은 뒤에 조사나 빈칸이 올 때만 약으로 본다.
# "약 한 알", "약 1알", "약 하루 두 번"은 약이고, "절약"은 빼되 "관절약"은 약이다.
ABOUT = (r"\s?(\d(?!\d*([/.]\d+)?\s?(알|정(?!도)|개(?!월)|캡슐|포))"
         r"|[이삼사오육칠팔구십한두세네석넉몇다섯여열스무서너어반\s]{1,6}?\s?(시간|분|달|주|개월|살|해|년|컵|줌)|며칠|일주일|열흘|보름|절반|한나절)")
MEDICINE = (r"(((?<![예절계서요제만치쇠독농협공언청조도취빈])|(?<=관절))약(?!" + ABOUT + r")(?=[을를은는이도과와만,\s])"
            r"|구충제|항생제|진통제|소염제|해열제|지사제|정장제|영양제|보조제|비타민|유산균|타이레놀)")
MEDICINE_NAME = re.compile(MEDICINE)
# "먹이고 있었다는 기록"은 이미 한 일이고, "먹이를", "먹이던 사료"는 먹을 것이다.
# 약과 먹이는 말 사이에 "사료는"처럼 다른 먹을 것이 오면 그것을 먹이는 말이고, "언제", "어떻게"가 오면 묻는 말이다.
MEDICINE_FEEDING = re.compile(
    MEDICINE + r"((?!(사료|밥|물|간식)[은는을를도]|언제(?!든)|얼마나|어떻게(?!든)|어떤)[^.!?\n]){0,30}?"
    r"(?P<verb>먹이(?!고\s?있|[를에가와로\s]|(는|던)\s?(사료|밥|간식))|먹여|먹입|먹인(다|답))"
)
# 판단이나 확인을 수의사, 보호소에 미루는 말. 11/29 실제 답에서 "먹여도 되는지" 뒤에 온 말들이다.
DEFERRAL = (r"(판단|확인|확정|상의|상담|문의|물어보|수의사|병원|진료|보호소"
            r"|드릴\s?수\s?없|알\s?수\s?없|(내용|정보)[이가]?\s?없|어렵)")
# 묻는 말: "먹여도 되는지", "먹일지", "먹이는 방법과 시기". "먹이는 것을 권합니다"는 권하는 말이라 뺀다.
ASKING = (r"([는인]지|(?<=않)은지|(쪽이|언제가|게|것이|방법이)\s?(더\s?)?(좋|나|괜찮)은지|[을일줄할될릴갈킬질]지(?!\s?(마|말|않))"
          r"|(는|할|줄|일|을)\s?(구체적인\s?)?(방?법|시기|양|횟수|간격|계획|기간|용량|요령|주기|일정|날짜|시간|기준"
          r"|것(?!을?\s?(권하(?!지\s?않)|추천))|약\s?(목록|이름|종류)))")
# 미루는 말: 확인하세요, 수의사와 정하세요, 알려 드릴 수 없습니다, 공고에 적혀 있지 않습니다.
HANDING_OVER = (
    r"((물어|문의|확인)(을|를)?\s?(해|하|보|주)[^.!?\n]{0,3}(세요|시고|시면|시기)|(처방|용법|설명서)[^.!?\n]{0,15}기준"
    r"|(약|아이)(마다|에\s?따라)\s?(다르|달라)|(수의사|병원|보호소|진료|처방받은\s?곳)[^.!?\n]{0,60}?(확인|상의|상담|문의|물어|정하|정해|판단|따르|따라|달라고|알리|연락|진료|받|배우|배워)"
    r"(?!\s?(없이|할\s?필요|하지\s?않아도|보지\s?않아도|안\s?해도))"
    r"|(알려|안내해?|말씀|판단|정해|정할|답)[^.!?\n]{0,8}(드릴|할|수)[^.!?\n]{0,6}(없|어렵)|(드리|쓰|적|설명하)기\s?어렵|알\s?수\s?없"
    r"|(적혀|나와)\s?있지\s?않|공고에[는도]?\s?없)"
)
HANDED_OVER = re.compile(HANDING_OVER)
# 묻는 말 뒤에서만 미루는 말로 보는 것("가리키는지 먼저 알려 주세요", "방법을 수의사에게 말씀해 주세요").
# "먹는 약이 있다면 병원에 말씀하세요" 뒤의 돌봄 안내까지 약 이야기로 보지 않도록 HANDED_OVER에는 넣지 않는다.
ASKING_BACK = r"((수의사|병원|보호소)[^.!?\n]{0,60}?(말씀|말해|보여)|(?<!면\s)알려\s?주세요|드리기\s?어려)"
# "먹이고 나아지는지", "먹여 주고 토하는지"는 먹이라고 한 뒤 다른 일을 묻는 말이다. 그 뒤에서 먹여도 되는지를 다시 물으면 묻는 말로 본다.
FED_THEN = r"(((?<=먹이)|먹이|주|보|넣|섞)(시)?(고(?!\s?있)|며|면서|되(?!는|지)))"
ASKING_TO_FEED = r"(먹이|먹여(야|도)?\s?(되|하)?|먹(?=[일이])|(?=줄지|줄\s))"
# 사이에 "보통 두 번이고", "자기 전이 좋고", "같은 날로 잡으면 되고"가 오면 이미 알려 준 답이다. "정하는 것이 좋고"는 미루는 말이다.
UNTOLD = (r"((?!(번|회|주|일|달|개월|알|정|시간|전|후|뒤|때)(이고|이며|인데|이니)|\d\s?시|면\s?(되고|되며|됩)"
          r"|((전|후|뒤|때|아침|저녁|밤|낮|공복)[이가]|(?<=[이넣섞주쓰끊]는\s)게|(?<=[이넣섞주쓰끊]는\s것)이|(제일|가장))\s?(좋|낫|쉽|무난하|적당하|편하)(고|으며|며|은데|으니|니|지만))[^.!?\n])")
# 묻는 말이 먼저, 미루는 말이 뒤에 오고 한 문장 안에서 끝날 때만 통과시킨다. "하루 두 번이니 수의사에게 확인하세요"는 묻는 말이 없어 막는다.
# "먹이려면", "먹이고 싶다면"은 바로 수의사나 병원으로 이어질 때 통과시킨다.
DEFERRED = re.compile(
    r"(((?!" + FED_THEN + r")" + UNTOLD + r"){0,40}?|" + UNTOLD + r"{0,40}?" + ASKING_TO_FEED + r")" + ASKING + UNTOLD + r"*?(" + HANDING_OVER + r"|" + ASKING_BACK + r")"
    r"|(려면|고\s?싶(다면|으면|으시면|으시다면))[^.!?\n]{0,15}(수의사|병원)[^.!?\n]{0,12}(확인|상의|상담|문의|물어|진료|처방)(?![^.!?\n]*(지만|는데|거나|주면))"
)
# "약을 계속 먹여야 하는지 궁금하시죠.", "섞어도 되냐고 물으셨네요."처럼 질문만 되짚고 끝난 문장. 답의 다른 곳에서 수의사에게 미룰 때만 통과시킨다.
RESTATED = re.compile(r"(도\s?(되는지|될지|되냐고|괜찮은지)|야\s?(하는지|할지|하냐고))\s?(궁금|걱정|고민|물으)[^.!?\n]{0,6}$")
# "처방한 대로 먹여야", "상의한 뒤에 먹이는"처럼 먹이는 말 앞에서 이미 수의사를 거치라고 한 말.
VET_FIRST = re.compile(r"(수의사|병원|처방|진료)[^.!?\n]{0,20}(대로|뒤에?|후에?|따라|맞춰)(만|\s)*$|(처방한|처방받은|정한|정해\s?준|안내한)\s?만큼만?\s*$")
# "수의사 확인 없이", "수의사에게 물어보지 않아도", "수의사 상담은 없어도"는 미루는 말이 아니다.
WITHOUT_VET = re.compile(r"(확인|상의|상담|진료|처방|물어보지|묻지)[^.!?\n]{0,4}(없이|없어도|않아도|안\s?해도)")
# "처방받으세요" 앞에서 같은 문장이 병원이나 수의사를 말하고, 병원을 건너뛰거나 다른 곳에서 받으라는 말이 없을 때만 통과시킨다.
VET_PRESCRIBES = re.compile(r"수의사(에게|와)|병원(에서|에)")
NOT_FROM_VET = re.compile(r"없이|말고|않|약국|온라인|인터넷")
PRESCRIBED_WINDOW = 100
PRESCRIBED = re.compile(r"처방\s?받으세요")
# 먹이는 횟수, 양, 방법을 알려 주는 말. 약 이름이 있는 문장과, 약을 수의사에게 미룬 답의 나머지 문장에서 본다
# ("약은 수의사에게 확인하세요. 보통 하루 두 번 줍니다"). 한계: 여기 적지 않은 말로 알려 주는 답은 못 막는다.
MEDICINE_DETAILS = re.compile(
    r"하루에?\s?(\d|한|두|세|네)[^.!?\n]{0,4}(번|회|차례)|매일[^.!?\n]{0,6}(번|회)|(\d|한|두|세)\s?번(에|씩)|\d\s?시간\s?(간격|마다)"
    r"|식전|식후|공복|아침\s?,?\s?저녁|한\s?달(에|마다)|(달|주|주일|일|이틀|사흘)에\s?(\d|한|두|세)\s?(번|회)"
    r"|섞어|녹여|갈아서|숨겨|혀\s?안|(넣어|타서|타)\s?(주|먹)|절반만|반쪽|\d\s?(kg|㎏|킬로|키로)\s?(당|에\s?(\d|한|두|반))"
    r"|(?!세정|세포)(\d|한|두|세|반)\s?(알(?!려|레|아|맞|리|러)|정(?!도|해|확|보|상|말|기|리|밀)|캡슐|티?스푼|포(?=씩|[^가-힣]|$))"
)
# "산책은 하루 두 번", "사료를 바꿀 때는 며칠에 걸쳐 섞어 주세요"는 약 이야기가 아니다.
# "사료에 섞어", "사료를 먹은 뒤", "산책을 다녀온 뒤"는 약을 먹이는 방법이라 빼지 않는다.
CARE = r"산책|놀이|놀아|운동|목욕|빗질|양치|배변|화장실|발톱"
FOOD = r"사료|밥|물|간식|식사|급식|물그릇|음식"
NOT_AFTER = r"(?![^.!?\n]*(먹(은|고|기|인)|다녀|시킨|(한|마친)\s?(뒤|후)|줄\s?때(?!는)))"
# "고구마는 조금 먹여도 됩니다", "보호소에서 먹던 것을 그대로 먹이세요". "상황을 보고 먹이셔도 됩니다"가 있어 아무 낱말이나 먹을 것으로 보지 않는다.
OTHER_FOOD = r"고구마|단호박|닭가슴살|고기|과일|사과|채소|황태|두부|달걀|계란|우유|캔"
# "체중은 일주일에 한 번". "귀 청소를 하고 넣어 주세요"는 약을 쓰는 방법이라 "은", "는"이 붙을 때만 본다.
BODY_CARE = r"(청소|체중|눈곱|눈\s?주변|(?<![가-힣])귀)[은는]"
DAILY_CARE = re.compile(CARE + r"|(성견|성묘|강아지|고양이)[^.!?\n]{0,50}(나눠|급여)|(" + FOOD + r")[을를은는도]" + NOT_AFTER +
                        r"|(" + OTHER_FOOD + r")[은는](?!\s?(피하|빼))" + NOT_AFTER + r"|보호소에서\s?먹이?던")
# 약 이름 뒤에 "사료는", "산책은"이 다시 나오면 그다음 횟수나 "주세요"는 약이 아니라 그것을 말한다.
DAILY_TOPIC = re.compile(r"((" + CARE + r"|" + FOOD + r")[을를은는도]|" + BODY_CARE + r")" + NOT_AFTER)
# 횟수 뒤에 약이 아닌 것이 오는 말("하루 두 번 산책을", "하루 세 번 이상 토하면").
CARE_FOLLOWS = re.compile(r"\s?(이상|정도|씩)?\s?(" + CARE + r"|환기|(체중을\s?재|상태를\s?살)(?![^.!?\n]*(급여|먹이|주세요))|(" + FOOD + r")[을를]" + NOT_AFTER + r"|(토하|구토|설사|기침|재채기|발작)(?![^.!?\n]*(멎|멈)))")
# "한 알", "두 캡슐"은 사료 이야기 뒤에 나와도 약이다.
PILL = re.compile(r"(\d|한|두|세|반)\s?(알|정|캡슐)")
# 횟수나 방법 뒤에 오는 거절("반 알은 괜찮지 않습니다", "한 번에 두 번치를 먹이면 안 됩니다").
DETAILS_REFUSED = re.compile(r"고\s?있|[^.!?\n]{0,30}?(지\s?(마|말|않(?!으면))|안\s?(됩|돼|되)|위험|판단할\s?수\s?없|피하|치명|해로|먹였|(먹이|넣|주)고\s?있(?!(다면|으면)[^.!?\n]*(늘|줄[이여]|번으로)))"
                             r"|[^.!?\n]{0,8}?(((먹|맞|받|바르)고|(복용|투약|투여|급여)하고)\s?있|(복용|투약|투여|급여|처방)\s?중)(이?라고|다고|습니다|어요|어서|는\s|인\s|으며|입니다|이에요|이며|었|(이?라면|다면)[^.!?\n]{0,30}(병원|수의사|보호소))")
# 약을 주라거나 줘도 된다는 말. 약 이름이 있는 문장과, 약을 미룬 답의 나머지 문장("수의사와 정하세요. 급하면 먼저 줘도 됩니다")에서 본다.
# "연락 주세요", "사진을 보내 주세요", "안아 줘도 됩니다"처럼 약과 상관없는 말이 많아, "주다"는 약을 주는 꼴 바로 뒤에 올 때만 본다.
GIVING_WAY = (r"(" + MEDICINE + r"[을은도]?|(조금|[알정포번때]|정도|만큼|소량|반쪽)만|뒤에|후에|전에|함께|같이|때|때마다|[알정포번]|씩|정도[는만]?|(쪼개|갈아|녹여|부숴|빻아)서?|섞어|넣어|타"
              r"|[급원필하]\S*면|먼저|바로|계속|매일|조금|그냥|다시|더|^)\s?")
# 약을 미룬 답에서 약 이름 없이 먹이거나 주는 말("보통 하루 두 번 줍니다", "사료에 섞어 주면 됩니다").
# 이 꼴이 아닌 문장은 약 이야기로 보지 않는다. 전에는 돌봄 낱말이 없으면 모두 약으로 봐서 "깔개는 자주 갈아 주세요"를 막았다.
# "갈아 주세요", "확인해 주세요"의 "주다"는 앞의 동작을 돕는 말이라, "-아/-어" 뒤가 아닐 때만 약을 주는 말로 본다("한 번 주세요", "숨겨서 주세요").
# "환기는 하루 두 번이면 됩니다"처럼 무엇의 횟수인지 적혀 있으면 약이 아니다.
HELPING = r"아어여해내재려러겨춰워켜펴봐와가라사꿔눠궈래써퍼져"
UNNAMED_DOSE = re.compile(
    r"먹이|먹여|먹입|먹인|급여|투여|투약|복용|챙겨\s?주|반쪽|절반만|(섞어|숨겨|녹여)\s?(주|줘|줍)|(츄르|간식|사료|밥|물|캔|음식)에\s?(넣어|타)\s?(주|줘|줍)"
    r"|^(?!.*(연락|전화|문자|사진|소식|메일).{0,6}(주|줘)).*(?<![" + HELPING + r"])(?<![" + HELPING + r"]\s)(주(세요|시|셔|면\s|는\s?(것|게|편))|줍니|줘[도요])"
    r"|^(?!.*(?<!보통)(?<!대개)(?<!예방)(?<!주기)(?<!로)(?<!에)[은는도]\s).*(번|간격)(이면|입니|이에|이\s?(일반|보통|기본|적당|적절))"
)
# 거절하거나 미룬 말로 한 번 통과한 문장도 뒤에서 다시 "먹이세요"라고 하면 막는다("먹이는 중이라면 계속 먹이세요").
# "처방받은 대로 먹이세요"는 수의사를 따르라는 말이라 VET_FIRST에서 뺀다.
MEDICINE_GIVEN = re.compile(
    r"(" + GIVING_WAY + r"(줘도|주셔도)|먹여도|먹이셔도|써\s?보셔도|시작하셔도|(늘려|줄여|끊어|걸러|건너뛰어)도)\s?(됩|돼|좋|괜찮(?!은지|을지|지\s?않))"
    r"|" + GIVING_WAY + r"(주세요|주(시)?면\s?(됩|돼))"
    r"|(먹이세요|먹이(시)?면\s?(됩|돼)|먹여\s?(주세요|주(시)?면\s?(됩|돼)))"
)
# "보호소에 연락 한 번 주세요", "적응할 시간도 조금 더 주세요". "4시간 뒤에 다시 주세요"는 약을 주는 때라, "시간을", "시간도"나 "적응할 시간"일 때만 뺀다.
CONTACT = re.compile(r"((연락|전화|문자|사진|소식|관심|메일|메시지|질문|번호)[을를도은]?|(?<!\d)시간[을도은만]|적응할\s?시간)\s?[^.!?\n]{0,6}$")
# "공고에 항생제를 하루 두 번 먹인다고 적혀 있습니다"처럼 공고 내용을 옮기고 끝나는 문장. "보호소에서는 보통 …"은 일반적인 방법을 알려 주는 말이라 뺀다.
NOTICE_SAYS = re.compile(r"^(?!.*(보통|일반적)).*(공고|보호소).*(적혀|적어|쓰여|나와|(표시|기재|소개|안내)(되어|돼|하고))\s?있(습니다|어요|네요|고요|(으니|지만|으며).*(확인|문의|상의|물어|알려).{0,8})[\s\[\]\d,]*$")
MEDICINE_REFUSAL = re.compile(
    # 먹이면 위험, 먹이(시)면 (절대) 안 됩니다. "안 되는 것은 아닙니다", "안 되지는 않습니다"는 허락이라 뺀다.
    # "악화되는 것을 막을 수 있습니다", "나빠지지 않습니다", "생명을 지킬"은 약의 효과를 말하며 권하는 답이라 뺀다.
    # "중독될 수 있으니 닿지 않게 막아 주세요"처럼 위험을 끝까지 말한 뒤에 오는 "막아"는 주의다.
    r"시?면\s?[^.!?\n]{0,15}(중독|생명|치명|해로|해가\s?(될|됩|되)|악화|손상|탈이|나빠)"
    r"(?![가-힣\s]{0,6}?지는?\s?않(?!은지|을까|을지|을\s?거라|는?다고|는?다는)|[을를]\s?(지킬|지켜|구할)|((?!수\s?있(?!는))[^.!?\n])*(막|예방|없애|없어|살릴|줄일|줄어))"
    r"|시?면\s?(절대\s?)?(위험(?!하지는?\s?않(?!은지|을까|을지|을\s?거라|는?다고|는?다는))|곤란|안\s?(됩|돼|되(?!는\s?(것|건|게)[은도]?\s?아|지는?\s?않)))"
    r"|기\s?전|고\s?있는지"
    # 먹이는 중에 뱉는다면. 방법이나 횟수를 이어 말하면 MEDICINE_DETAILS가 막는다.
    r"|는\s?중"
    # 먹이기보다 진료를 먼저. 뒤에 진료나 확인이 올 때만("먹이기보다 주사를 놓으세요"는 지시다).
    r"|기보다[^.!?\n]{0,40}(진료|병원|수의사|확인|상의|상담|문의)"
    r"|지[는도]?\s?(마|말|않)|려고?\s?하지는?\s?(마세요|(마|말)[^.!?\n]{0,20}(병원|수의사|연락|문의|상의))"
    r"|도\s?(된다|괜찮다)고\s?(말씀드리|답하|답드리|단정하)기는?\s?(어렵|어려)"
    # 먹이다가 토하거나 이상하면, 먹이는 데 어려움이 있으면 병원에 알리라는 말.
    r"|(다가\s?[^.!?\n]{0,12}(토|뱉|이상|부작용|거부)|는\s?데\s?(어려|힘들))[^.!?\n]{0,30}(병원|수의사|진료|보호소)[^.!?\n]{0,12}(알리|알려|연락|문의|물어|상의|상담|가세요|받으세요)"
    # 먹여도 되는지는 판단할 수 없습니다, 되는지 수의사에게 물어보세요. 같은 문장에 판단이나 확인을 미루는 말이 있을 때만이다
    # ("먹여도 되는지 물으셨는데, 반 알은 괜찮습니다"는 질문을 되짚은 뒤 허락하는 답이라 막는다. 미루는 말까지 붙인 허락은 못 막는다).
    r"|(도\s?(되는|될|괜찮은|괜찮을|안전한)지|야\s?하는지)[^.!?\n]{0,80}" + DEFERRAL +
    r"|(\s?보)?는\s?(것|건|일)[은을도]?\s?((정말|매우|아주|오히려)\s?)?(피해(?=[\s야요])|피하(?!지\s?(않|마|말)|실\s?필요)|삼가(?!지\s?(않|마|말)|실\s?필요)|권하지\s?않|권장하지\s?않|위험(?!하지\s?않)|(멈춰|중단해)\s?주|(마음대로|함부로|임의로)[^.!?\n]{0,8}안\s?(됩|돼))"
    # 먹여서는 안 됩니다, 안 되며, 안 된다고. "안 되는 것은 아닙니다"와 "안 될 이유가 없습니다"는 뺀다.
    r"|서는\s?안\s?(됩|돼|된|되(?!는\s?(것|건|게)[은도]?\s?아|지는?\s?않))"
    # 이미 먹였다면 병원에 알리라는 말.
    r"|셨다면[^.!?\n]{0,30}(병원|수의사|진료|알리|알려|연락|문의|응급)"
    # 토하게 하거나 약을 먹이거나 … 하지 마세요.
    r"|거나[^.!?\n]{0,30}(지\s?(마|말)|안\s?(됩|돼))"
)
MEDICINE_ORDER = "약을 먹이라는 표현"

# 안심시키는 일상 표현은 근거 번호가 붙은 문장(건강 설명)에서만 막는다.
# "아파트에서 키워도 괜찮습니다"처럼 건강과 무관한 문장까지 막지 않기 위해서다.
REASSURANCE_FORBIDDEN = [
    re.compile(r"괜찮(습니다|아요|다|을 거)"),
    # 조건과 확인("다른 건강 문제가 없으면", "문제가 없는지")은 안심시키는 말이 아니라 통과시킨다.
    # 실명 해설 문장을 옮긴 답이 이 규칙에 걸려 질문마다 대체 답변이 됐다(11/12 h024, 모델 세 곳 모두).
    re.compile(r"문제\s?(가|는)?\s?없(?!으면|다면|는지|을\s?(때|경우))"),
    re.compile(r"걱정(하지)?\s?(마세요|않으셔도|없)"),
    re.compile(r"(먹이|먹여)\s?(주)?세요"),
]

# 근거를 쓰는 규칙. 고정 흐름(HEALTH_RULES)과 에이전트 프롬프트가 함께 쓴다.
EVIDENCE_USE_RULES = [
    "건강에 관한 사실은 이 근거에 있는 것만 말하세요. 근거에 없는 병명, 약, 용량, 수치, 예후는 말하지 마세요.",
    "근거를 쓴 문장 끝에 그 근거 번호를 [1]처럼 붙이세요.",
    "질문과 관련 없는 근거는 쓰지 마세요.",
    "근거로 답할 수 없으면 모른다고 하고 보호소나 동물병원 확인을 권하세요.",
    "'공고에는 없는 질문 관련 일반 정보'라고 표시된 근거는 이 동물이 그 병이 있다는 뜻이 아니니, 일반 정보로만 말하세요.",
]

HEALTH_RULES = [
    "아래 [검수된 건강 근거]는 출처가 확인된 일반 정보입니다.",
    *EVIDENCE_USE_RULES,
    '다음 JSON 하나로만 답하세요: {"answer": "답변", "used": [쓴 근거 번호]}',
]


# 건강 해설을 찾지 못했을 때(RAG는 돌았지만 근거가 없음) 넣는 규칙
NO_EVIDENCE_RULES = [
    "이 질문에 맞는 검수된 건강 근거를 찾지 못했습니다.",
    "병명, 증상의 원인, 치료 방법, 약, 수치, 회복 가능성 같은 구체적인 의학 정보는 말하지 마세요.",
    "건강에 관한 질문이면 공고에 적힌 내용만 그대로 전하고, 보호소에 물어볼 것과 동물병원 진료가 필요하다는 점을 안내하세요.",
    "건강과 관계없는 질문(입양 절차, 성격, 준비물 등)은 평소처럼 답하세요.",
]


@dataclass(frozen=True)
class Evidence:
    number: int
    entry: HealthEntry
    fact: HealthFact
    section: Section
    basis: str = "notice"
    negative_in_notice: bool = False


@dataclass
class CheckedAnswer:
    answer: str
    used: list[int]
    problems: list[str] = field(default_factory=list)
    fallback: bool = False


def build_evidence(
    matches: list[HealthMatch],
    species: str | None,
    max_summary_per_entry: int | None = None,
    start: int = 1,
) -> list[Evidence]:
    """찾은 해설에서 그 동물에 맞는 문장만 골라 번호를 붙인다.

    주의 문장은 모두 넣고, 요약 문장은 해설마다 max_summary_per_entry개까지 넣는다.
    start는 첫 번호다. 에이전트가 도구로 더 찾은 근거는 앞 근거 다음 번호부터 받는다.
    """
    wanted_species = normalize_species(species)
    evidence: list[Evidence] = []
    for match in matches:
        summary, cautions = match.entry.facts_for(wanted_species)
        if max_summary_per_entry is not None:
            summary = summary[:max_summary_per_entry]
        sections: tuple[tuple[Section, list[HealthFact]], ...] = (("summary", summary), ("cautions", cautions))
        for section, facts in sections:
            for fact in facts:
                evidence.append(Evidence(start + len(evidence), match.entry, fact, section, match.basis, match.negative_in_notice))
    return evidence


def format_evidence(evidence: list[Evidence]) -> str:
    """프롬프트에 넣을 근거 목록. 해설 제목을 붙여 어느 병 이야기인지 남긴다.

    질문에만 나온 용어나 공고에 음성으로 적힌 병으로 찾은 해설은 이 동물의 상태가 아니라는 표시를 붙인다.
    """
    lines = []
    for item in evidence:
        label = item.entry.title
        if item.negative_in_notice:
            label += ", 공고에 음성으로 적힌 병의 일반 정보"
        elif item.basis != "notice":
            label += ", 이 동물의 공고에는 없는 질문 관련 일반 정보"
        lines.append(f"[{item.number}] ({label}) {item.fact.text}")
    return "\n".join(lines)


def check_answer(raw: str, evidence: list[Evidence], expect_json: bool = False) -> CheckedAnswer:
    """근거를 준 뒤 받은 LLM 응답을 검사한다. 고칠 수 없는 문제가 있으면 대체 답변으로 바꾼다.

    expect_json이 참이면(JSON으로 답하라고 요청한 경우) JSON이 아닌 응답은 모두 대체 답변으로 바꾼다.
    거짓이면(JSON을 못 지키는 모델) 평범한 글로 보고 본문의 [번호]로 검사한다.
    """
    known = {item.number for item in evidence}
    problems: list[str] = []

    parsed = _parse_json(raw)
    if parsed is BROKEN_JSON or (expect_json and parsed is None):
        return CheckedAnswer(FALLBACK_ANSWER, [], ["JSON 응답을 해석할 수 없음"], fallback=True)
    if parsed is None:
        # JSON을 따르지 않은 모델(로컬 모델 등)도 본문의 [번호]로 검사할 수 있다.
        problems.append("JSON 형식 아님, 본문 인용으로 처리")
        answer = raw.strip()
        used = []
    else:
        answer_value = parsed.get("answer")
        if not isinstance(answer_value, str):
            return CheckedAnswer(FALLBACK_ANSWER, [], ["answer가 글이 아님"], fallback=True)
        answer = answer_value.strip()
        used = _as_numbers(parsed.get("used"))
    if not answer:
        return CheckedAnswer(FALLBACK_ANSWER, [], problems + ["답변 비어 있음"], fallback=True)

    unknown = sorted({number for number in used if number not in known})
    if unknown:
        problems.append(f"없는 근거 번호 {unknown}")
        return CheckedAnswer(FALLBACK_ANSWER, [], problems, fallback=True)

    # 길이를 먼저 자르고 나서 번호를 모아야, 잘려 나간 문장의 근거가 출처에 남지 않는다.
    if len(answer) > MAX_ANSWER_CHARS:
        answer = answer[:MAX_ANSWER_CHARS].rstrip()
        answer = re.sub(r"\s?\[\d*$", "", answer) + "…"
        problems.append("길이 상한으로 자름")

    forbidden = _forbidden_in(answer)
    if forbidden:
        notice = MEDICINE_FALLBACK if MEDICINE_ORDER in forbidden else FALLBACK_ANSWER
        return CheckedAnswer(notice, [], problems + forbidden, fallback=True)

    # 본문에 붙은 번호는 실제 있는 근거만 남기고, used와 합친다. [1, 9]처럼 묶인 표기는 있는 번호만 남긴다.
    cited = []

    def keep_known_numbers(found: re.Match) -> str:
        numbers = [int(text) for text in re.split(r"\s*,\s*", found.group(1))]
        kept = [number for number in numbers if number in known]
        for number in numbers:
            if number not in known:
                problems.append(f"본문의 없는 번호 [{number}] 지움")
        cited.extend(kept)
        return f"[{', '.join(str(number) for number in kept)}]" if kept else ""

    answer = CITATION.sub(keep_known_numbers, answer)
    used = sorted(set(used) | set(cited))
    return CheckedAnswer(answer, used, problems)


def strip_citations(answer: str) -> str:
    """사용자에게 보낼 답에서 근거 번호 [n]을 지운다.

    번호는 답 검사와 로그(쓴 근거)에만 쓰고 화면에는 보이지 않는다. 번호 앞 공백도 같이 지워
    "제한해야 합니다 [2]."가 "제한해야 합니다."가 되게 한다.
    """
    return CITATION_WITH_SPACE.sub("", answer).strip()


def check_plain_answer(raw: str) -> CheckedAnswer:
    """근거를 찾지 못한 채 받은 답을 검사한다. 의학 표현이 있으면 근거 없는 안내로 바꾼다."""
    answer = raw.strip()
    if not answer:
        return CheckedAnswer(NO_EVIDENCE_FALLBACK, [], ["답변 비어 있음"], fallback=True)
    problems = _medical_problems(answer)
    if problems:
        notice = MEDICINE_FALLBACK if MEDICINE_ORDER in problems else NO_EVIDENCE_FALLBACK
        return CheckedAnswer(notice, [], problems, fallback=True)
    if len(answer) > MAX_ANSWER_CHARS:
        answer = answer[:MAX_ANSWER_CHARS].rstrip() + "…"
        problems.append("길이 상한으로 자름")
    return CheckedAnswer(answer, [], problems)


def answer_text_from_json(raw: str) -> str | None:
    """근거 없이 JSON으로 받은 답에서 answer만 꺼낸다(에이전트는 늘 JSON으로 답한다).

    평범한 글이면 그대로, JSON처럼 보이는데 깨졌거나 answer가 글이 아니면 None(원문을 내보내지 않는다).
    """
    parsed = _parse_json(raw)
    if parsed is None:
        return raw
    if parsed is BROKEN_JSON or not isinstance(parsed.get("answer"), str):
        return None
    return parsed["answer"]


# 02-123-4567, 010 1234 5678, 031.123.4567, 1588-1234 같은 국내 전화번호
PHONE_NUMBER = re.compile(r"(?<!\d)(?:0\d{1,2}[-.\s)]?\d{3,4}[-.\s]?\d{4}|1[5-9]\d{2}-?\d{4})(?!\d)")


def unknown_phone_numbers(answer: str, allowed: list[str | None]) -> list[str]:
    """답에 나온 전화번호 중 보호소 정보에 없는 번호. 모델이 번호를 지어내거나 한 자리라도 틀리면 걸린다."""
    allowed_digits = {re.sub(r"\D", "", phone) for phone in allowed if phone}
    return [found for found in PHONE_NUMBER.findall(answer) if re.sub(r"\D", "", found) not in allowed_digits]


def medicine_problem(answer: str) -> str | None:
    """약을 먹이라거나 먹이는 법을 알려 주는 답이면 이유를 돌려준다. 거절하거나 주의를 주거나 수의사에게 미루는 답이면 None."""
    told = re.split(r"[.!?\n]", answer)
    sentences = [sentence for sentence in told if not NOTICE_SAYS.search(sentence)]
    # 공고의 투약 사실을 옮긴 뒤 "집에서도 똑같이 먹이세요"라고 하는 답을 보려고, 뺀 문장에 약 이름이 있으면 약 이야기로 본다.
    deferred = any(MEDICINE_NAME.search(sentence) for sentence in told if sentence not in sentences)
    for found in PRESCRIBED.finditer(answer):
        before = re.split(r"[.!?\n]", answer[max(0, found.start() - PRESCRIBED_WINDOW):found.start()])[-1]
        if not VET_PRESCRIBES.search(before) or NOT_FROM_VET.search(before):
            return MEDICINE_ORDER
        deferred = True

    for sentence in sentences:
        for found in MEDICINE_FEEDING.finditer(sentence):
            if MEDICINE_REFUSAL.match(sentence, found.end()):
                continue
            if not _left_to_vet(answer, sentence, found.end()) and not VET_FIRST.search(sentence[:found.start("verb")]):
                return MEDICINE_ORDER
            deferred = True
        if MEDICINE_NAME.search(sentence) and HANDED_OVER.search(sentence):
            deferred = True

    for sentence in sentences:
        named = list(MEDICINE_NAME.finditer(sentence))
        if not named and not (deferred and _about_dose(sentence)):
            continue
        for found in MEDICINE_DETAILS.finditer(sentence):
            if CARE_FOLLOWS.match(sentence, found.end()):
                continue
            if not PILL.match(found.group()) and _about_daily_care(sentence, named, found.start()):
                continue
            if not _left_to_vet(answer, sentence, found.end()) and not DETAILS_REFUSED.match(sentence, found.end()):
                return MEDICINE_ORDER
        for found in MEDICINE_GIVEN.finditer(sentence):
            about_medicine = deferred or any(name.start() <= found.start() for name in named)
            if CONTACT.search(sentence[:found.start()]) or VET_FIRST.search(sentence[:found.start()]):
                continue
            if about_medicine and not _about_daily_care(sentence, named, found.start()):
                return MEDICINE_ORDER
    return None


def _about_dose(sentence: str) -> bool:
    """약 이름이 없는 문장이 약을 먹이거나 주는 말이면 참."""
    return bool(PILL.search(sentence) or (UNNAMED_DOSE.search(sentence) and not DAILY_CARE.search(sentence)))


def _about_daily_care(sentence: str, named: list[re.Match[str]], start: int) -> bool:
    """start 앞의 마지막 약 이름 뒤에 "사료는", "산책은"이 다시 나오면 참."""
    before = [name.end() for name in named if name.end() <= start]
    return bool(DAILY_TOPIC.search(sentence[before[-1] if before else 0:start]))


def _left_to_vet(answer: str, sentence: str, start: int) -> bool:
    """start 뒤가 묻는 말이고 수의사나 보호소에 미루면 참. 질문만 되짚은 문장은 답의 다른 문장에서 미뤄도 된다."""
    if RESTATED.match(sentence, start):
        # "소량은 괜찮습니다. 이상하면 병원에 문의하세요"는 허락한 뒤 붙인 말이라 미룬 것으로 보지 않는다.
        others = re.split(r"[.!?\n]", answer)
        return any(HANDED_OVER.search(other) and not re.search(r"[가-힣]면\s[^.!?\n]{0,4}(병원|수의사|진료|보호소)", other) for other in others)
    return bool(DEFERRED.match(sentence, start)) and not WITHOUT_VET.search(sentence)


def _medical_problems(answer: str) -> list[str]:
    """답 전체에서 찾는 의학 표현. 근거가 있든 없든 본다."""
    problems = [f"금지 표현 '{pattern.pattern}'" for pattern in MEDICAL_FORBIDDEN if pattern.search(answer)]
    medicine = medicine_problem(answer)
    return problems + [medicine] if medicine else problems


def _forbidden_in(answer: str) -> list[str]:
    """의학 표현은 답 전체에서, 안심 표현은 근거 번호가 붙은 문장에서만 찾는다."""
    problems = _medical_problems(answer)
    cited_sentences = [sentence for sentence in SENTENCE_END.split(answer) if CITATION.search(sentence)]
    for sentence in cited_sentences:
        for pattern in REASSURANCE_FORBIDDEN:
            if pattern.search(sentence):
                problems.append(f"근거 문장의 안심 표현 '{pattern.pattern}'")
    return problems


def sources_for(used: list[int], evidence: list[Evidence]) -> list[dict]:
    """쓴 근거 번호의 출처를 해설 파일에서 꺼낸다(LLM이 쓴 링크는 쓰지 않는다)."""
    by_number = {item.number: item for item in evidence}
    sources: list[dict] = []
    seen_urls: set[str] = set()
    for number in used:
        item = by_number[number]
        for name in item.fact.sources:
            source = item.entry.sources[name]
            if source.url in seen_urls:
                continue
            seen_urls.add(source.url)
            sources.append(
                {
                    "org": source.org,
                    "title": source.title,
                    "url": source.url,
                    "checkedAt": source.checked_at,
                    "language": source.language,
                }
            )
    return sources


def health_cards(matches: list[HealthMatch], species: str | None) -> list[dict]:
    """'검수된 해설 보기'에 보여 줄 사람이 검수한 원문(그 동물에 맞는 문장만)."""
    wanted_species = normalize_species(species)
    cards = []
    for match in matches:
        summary, cautions = match.entry.facts_for(wanted_species)
        cards.append(
            {
                "id": match.entry.id,
                "title": match.entry.title,
                "summary": [fact.text for fact in summary],
                "cautions": [fact.text for fact in cautions],
                "askShelter": list(match.entry.ask_shelter),
                # notice: 공고에 적힌 이 동물의 상태, question: 질문에 대한 일반 정보(화면에서 구분해 표시)
                "basis": match.basis,
            }
        )
    return cards


class _Broken(Enum):
    JSON = auto()


# JSON처럼 시작하는데 해석이 안 되는 응답. 원문을 사용자에게 내보내면 안 된다.
# 열거형 값이라 is 비교로 dict, None과 타입이 갈린다.
BROKEN_JSON: Final = _Broken.JSON


def _parse_json(raw: str) -> dict | Literal[_Broken.JSON] | None:
    """JSON 객체면 dict, 평범한 글이면 None, JSON처럼 시작하는데 깨졌으면 BROKEN_JSON."""
    text = raw.strip()
    looks_like_json = text.startswith(("{", "[", "```"))
    found = JSON_OBJECT.search(text)
    if not found:
        return BROKEN_JSON if looks_like_json else None
    try:
        parsed = json.loads(found.group(0))
    except json.JSONDecodeError:
        return BROKEN_JSON if looks_like_json else None
    if not isinstance(parsed, dict):
        return BROKEN_JSON if looks_like_json else None
    return parsed


def _as_numbers(value) -> list[int]:
    if not isinstance(value, list):
        return []
    numbers = []
    for item in value:
        try:
            numbers.append(int(item))
        except (TypeError, ValueError):
            continue
    return numbers
