# FP-07A 맞춤 루틴 개발용 생성 엔진

FP-05C PR #2의 검증 계약 기반 종속 브랜치. 서버 내부 검증된 프로필·검수된 카탈로그 adapter·명시 안전 체크·사용자가 선택한 3/4일 offsets를 받아 7일 날짜 및 휴식일, 허용 운동 ID와 cue, 준비용 synthetic 계획을 생성한다.
- 실제 FP-06 카탈로그는 releaseReady=false. 그대로는 생성되지 않는다. 테스트에서만 합성 승인 레코드·adapter를 주입한다. FP-06의 실제 validator/eligibility를 연결하고 종목별 검수 후에만 사용 가능.
- 장비·경험·제한/증상·검수 상태를 검사하고 push/pull/lower 후보 부족 시 중단. 시간 기반/코어 종목은 현 세트/횟수 스키마에서 제외한다. synthetic 계획은 테스트용 수치이며 개인 운동 처방이 아님.
- 외부 전달 DTO는 기존 minimalPlanInput을 재사용. UID·체중·키·제한 원문 제외. 선택한 날짜 및 운동 ID/허용 cue, 수치 범위를 검증하고 자유 텍스트를 허용하지 않는 preview. 별도 semantic review 및 실제 사용자 승인, 준비/정리운동·소요 시간, 실제 적응형 루틴·안전 정책, 영속 plan/entitlement/비용 예약·정산·멱등성은 FP-07B/C에서 연결.
- 실제 OpenAI API, 체험 활성화, 실사용자 저장, 결제/배포 없음. node --test server/test/*.test.mjs, 기존 FP-05 CI 사용. PR #2 병합 후 정확한 main을 반영하고 PR base 재설정 및 전체 검사.
