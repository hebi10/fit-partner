# FP-05A — AI 중계 정책 코어 (독립 개발)
현재 코드는 로컬·CI 테스트 전용, 외부 HTTP/실제 Firebase/OpenAI/Play 연결 없음. Node.js 24, 외부 npm 패키지 없음. 실행: `node --test server/test/*.test.mjs`.
## 구현 범위
- 서버 신뢰 레코드 기반 성인·계정 활성·동의 버전·구독/체험 권한 검증, 15분 구독 검증 신선도(잠정 정책), UTC 일별 쿼터/서버 청구 기간, 168시간 체험 시작(검증된 플랜 저장 성공 계약 이후), 재지급 차단.
- 밀리원 단위 사용자·운영자 상한 및 예약, 동시 중복 요청 차단, 동일 UID+키+본문 digest의 idempotency, 사용량/보고서 기간 중복, 실제 비용 정산/미전송 해제/불확실 보류. 로컬 비용 예약 단가는 예시이며 실제 결제 원가가 아니다.
- 시험 fixture 인증 및 가짜 provider만 사용. 원본 입력/건강데이터·실제 토큰/키를 보관하지 않고 digest와 최소 사용량 상태만 테스트. Synchronous memory store로 원자 처리 모델 검증; 다중 인스턴스·장애 복구·영속화는 검증되지 않음.
## 남은 FP-05B 통합 게이트
Firebase Admin ID token(폐기 포함)과 App Check 검증, 서버 전용 entitlement/동의 자료, Firebase rules/emulator, Firestore transaction 내 읽기→예약·lease·idempotency(재실행 가능한 트랜잭션 안에서 공급자 호출 금지), 외부 호출과 timeout/reconciliation, 실제 schema·safety 검증, 개인정보/삭제/리전, Secret Manager와 모델/가격 설정, 실제 원가/부하 시험. Trial plan 저장+활성화는 동일 durable transaction. 실패한/검증 거절 응답의 재시도 정책·5주 달 리포트·청구 기간 정책은 후속 확정. 외부 요청 digest는 서버에서 정규화·계산, 클라이언트 제공값 신뢰 금지. 기간 키는 서버 데이터로 계산. 서버 실제 quota/rate/TTL/보관·삭제 및 권한 철회 동시성 검증 필수.
현재 API HTTP 라우트는 만들지 않는다. production 연결 및 deploy 별도 승인. mock 결과는 실제 사용권한/자세/영양 피드백/AI 리포트가 아니다. FP-03 통합 전 기존 foundation workflow 단일 파일 제한을 명시적 검증 전용 workflow allowlist로 변경하고 정확한 최신 main/PR에서 재검증. 기존 검사 제거 금지.
공식 참고: https://firebase.google.com/docs/auth/admin/verify-id-tokens ; https://firebase.google.com/docs/firestore/manage-data/transactions ; docs/ARCHITECTURE.md ; docs/AI_COST_POLICY.md.
