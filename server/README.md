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

## FP-05B 개발용 Firebase 연동
- Admin SDK의 `verifyIdToken(idToken, true)` 및 App Check `verifyToken`에 연결되는 verifier. 테스트에서 실제 Auth emulator ID token을 검증하고 App Check만 fixture로 대체합니다.
- Firestore transaction에 FP-05A 정책 상태를 저장하는 개발 전용 bounded snapshot prototype. 단일 문서·512 KiB 상한, `demo-fit-partner-fp05` + loopback Auth/Firestore host 이외 거부. 실제 사용자 데이터, 서비스계정, 운영 연결 금지. production에서는 per-user/period ledger, durable reservations 및 reconciliation·계정 삭제·실제 plan 저장/체험 활성화의 원자적 계약이 별도 필요합니다. 이 구현은 배포 가능한 서버가 아닙니다.
- Firestore rules: 본인 entitlement 최소 projection get만 허용; 나머지 경로/쓰기/목록 거부. Storage deny-all. 개별 사용자·데이터 경로와 실제 Storage emulator 테스트는 후속 작업.
- 외부 provider 없이 synthetic preview만 허용하는 함수형 gateway. HTTP listener, 실제 API Key, 운영 모델, 실제 원가·부하·App Check 검증은 없음. `/v1/trial/start`는 실제 계획 저장 계약이 준비될 때까지 거부.
- 개발 에뮬레이터: Node24/JDK21, `cd server && npm install --ignore-scripts --no-audit --no-fund && npm run test:emulator`. `firebase-admin@14.5.1`, `firebase-tools@15.22.3` 정확한 직접 버전. CI에서 생성된 잠금 파일을 검토·확정해야 하며 아직 운영 의존성 lock/audit 완료 아님. CLI는 demo project로 emulators:exec만 실행. 실제 Firebase/Google Play 변경 및 AI 과금 없음.
- 공식: https://firebase.google.com/docs/auth/admin/verify-id-tokens ; https://firebase.google.com/docs/firestore/manage-data/transactions ; https://firebase.google.com/docs/firestore/security/test-rules-emulator ; https://firebase.google.com/support/release-notes/admin/node

## FP-05C API 계약 및 개발용 프로필 영속화
- 별도 모듈에서 사용자 인증 UID를 사용한 GET/POST /v1/profile 함수형 핸들러, 서버 검증 및 Firestore transaction 기반 revision 충돌/동의 철회 전체 필드 교체. 운영 배포나 HTTP listener, 실제 entitlement 설정과 연결하지 않음. 기존 client rules deny-all 유지.
- 7일·3/4일 플랜 JSON 스키마, 날짜·운동 ID·검수 카탈로그·장비/제한 필터 이후 허용 ID/정해진 cue·수치 범위 검증. AI 전달용 최소 plan 입력은 UID·신체 측정·제한 부위 원문·메일·토큰 제외. 모델 자유 문구는 독립 안전 검토가 필요하고, 위험/불명확 증상에서는 정상 운동 계속 응답 거부. 검수된 카탈로그 및 실제 안전 평가 전 호출/체험 활성화 금지. 실제 AI provider, 운영 ledger, server-side consent linkage, 체험 plan 원자 저장·정산, lock/audit 및 실제 원가 검증은 후속.
- 추가 오프라인 테스트 7건, 실제 Firestore 프로필 transaction 테스트 1건 작성. 모두 합성 fixture. 현재 PR의 CI 결과를 확인해야 한다.

## FP-15A CLI 보안 보완 (2026-12-10)
현재 개발용 CLI는 `server/package.json`의 firebase-tools 15.39.0 및 tar 8.1.2 override를 기준으로 한다. 이전 절의 15.22.3은 개발 이력이다. Android Auth CI도 같은 server package를 사용하며 실제 감사·계측 성공 확인 전 안전하다고 단정하지 않는다.

## Reproducible installation
Use `npm ci --ignore-scripts --no-audit --no-fund` in server/. The audited lock is tracked; dependency updates require a reviewed lock change and full server/Auth/audit regression. Do not regenerate the lock in CI.
