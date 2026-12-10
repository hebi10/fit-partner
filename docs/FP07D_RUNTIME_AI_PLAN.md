# FP-07D 실제 AI 운동 계획 서버 경로
2026-12-10 · FP-07C는 개발용 체험 트랜잭션이므로 후속 실제 서버 경로를 FP-07D로 구분.
- canonical catalog 66종 모두 pending/releaseReady=false: 실제 모델 호출 및 체험 시작은 차단. 검수 조작 금지. 테스트는 별도 합성 카탈로그만 사용.
- POST /v1/ai/plan 및 GET /v1/plans/current, default disabled, Firebase Auth/App Check 및 UID rate limit, 프로필 revision/성인·건강/AI 동의·현재 안전 확인·3/4일 선택 검증. 모델 입력은 목표·경력·방문 offset·검수된 운동 ID 그룹만. 이름·키·체중·제한 태그·자유 텍스트·API key는 전송하지 않음(키는 서버 Authorization에만 사용).
- Responses API structured output: 선택한 날짜별 push/pull/lower ID만, 서버가 검수된 cue ID와 잠정 보수적 2세트·8~10회·90초·RPE5로 구성. 임의 모델 수치/텍스트·금기·미검수 운동·잘못된 날짜는 거절. 이는 최초 안전 기반 규칙이지 전문 검수 또는 개인화된 부하 보장이 아님.
- 최초 체험 명시 동의 및 미사용/미구매 계정 한정; 첫 계획 검증·영속화·비용 정산과 서버 168h 체험 활성화를 단일 Firestore transaction에 저장. 기존 report/meal owner lock·사용량·global budget 공유, plan별 UTC 하루 2회, 유료 월 8회, 체험 총 2회 시도(알려진 실패도 비용/시도 차감, 최초 성공 전 체험 권한은 차감하지 않음). 사전 미전송 확인만 예약 해제. timeout/불명 사용량은 보류, 자동 재호출 없음. 동의·프로필·권한·카탈로그 변경/상한 초과 시 결과 미제공, known cost 정산. 과다 사용량은 global halt.
- 서버 프로필 timezone 기준 오늘을 시작일로 한 7일 계획으로 제한(잠정 구현 선택). 선택 일정 오프셋과 휴식일 일치. 기존 계획 읽기 경로는 구독 만료와 독립하나 프로필/카탈로그 변경 시 재검토 필요. 역사 조회·삭제/보존·오프라인 캐시/Android 실제 버튼·세션/TTS·체험 UI 및 제품 가격 설정은 후속. 운영 호스트·Secret·결제·API 실제 과금·Play 배포 없음.
- 신규 의존성 없음. 실제 model/price/FX·카탈로그 전문 검수·부하·비용/안전·실기기 검증 전 활성화 금지.
