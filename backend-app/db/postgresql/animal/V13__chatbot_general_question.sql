-- 포우 AI(AI 입양 도우미)를 메인 화면처럼 특정 동물 공고 없이도 쓰게 한다.
-- 공고 없이 시작한 대화와 그 대화에서 막힌 질문은 animal_id를 NULL로 남긴다. 기존 행과 외래 키는 그대로이고,
-- 값이 있으면 지금처럼 animals를 가리켜야 한다.
-- 이 파일을 적용한 뒤에 공고 없는 질문을 받는 애플리케이션을 배포한다(먼저 배포하면 그 질문의 저장이 실패한다).
ALTER TABLE chatbot_sessions ALTER COLUMN animal_id DROP NOT NULL;
ALTER TABLE chatbot_block_logs ALTER COLUMN animal_id DROP NOT NULL;
