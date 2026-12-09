# FP-07B 카탈로그 및 루틴 연결
- FP-06C의 canonical catalog와 실제 validator/eligibility를 FP-07A 엔진에 연결. 사용자가 catalog/검수 상태/UID를 제공하는 경로는 없음. 실제 카탈로그 66종 pending, releaseReady=false라 계획 생성 차단. 전문 검수 전 releaseReady 변경 금지.
- 개발용 Firestore preview store는 demo/loopback 경계에서만 동작. 현재 실제 카탈로그 차단으로 저장되지 않으며, 권한·검수 확인 전 transaction에 진입하지 않는 테스트 포함. 저장 가능한 합성 fixture 검증은 실제 사용자 계획 저장/체험 활성화와 다름.
- 실제 AI provider, 운영용 검증된 profile read, idempotency/reservation/plan/entitlement 원자 거래, 운동 준비/정리 및 사용자 승인/UI는 후속. 운영 호출 및 배포 없음.
- FP-06C 선행 변경과 FP-07A 기준 브랜치를 함께 반영한 stacked PR. 두 선행 코드 main 병합 후 재검증 필요.
