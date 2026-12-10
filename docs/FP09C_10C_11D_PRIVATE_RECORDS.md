# FP-09C · FP-10C · FP-11D 계정별 실제 로컬 기록
2026-12-10. PR #32 병합 기준. 개발용 평문 DemoRecordDb 및 합성 세션은 그대로 유지, 실제 계정과 섞지 않음.
- 새 Room DB private_records: hashed UID namespace, random slot, revision, ciphertext만 저장. 건강/식단/수행 운동/날짜/종류/논리 ID는 AES-256-GCM 암호화, Android Keystore 계정별 키, 랜덤 IV, owner/slot/revision AAD. 데이터 키가 사라진 기존 레코드는 복호화하지 않고 오류 처리. destructive migration 금지, 실제 schema baseline 검토 후 commit 별도. 기존 Room 2.8.5 재사용, 신규 외부 의존성 없음.
- 현재 검증된 계정 및 저장된 건강 동의로 접근 제한, 구독/AI 동의 불필요. 기존 HealthSnapshot codec/도메인 및 ReportAggregator 재사용. 수동 운동 기록은 실제 수행한 운동·계획/완료 세트 및 기록 결과, AI 추천/검수되지 않은 자세 안내 아님. 입력 열량 수치만 기록, 빈 값은 null. 기록 수정은 revision CAS, 삭제 후 재입력은 신규 수동 기록(원격 동기화 없음).
- 계정당 5,000개 기록 제한은 잠정 안전 상한, 현재 모든 레코드를 복호화하여 조회하므로 실데이터 규모별 성능 시험 후 구조/한도를 확정해야 함. 원격 동기화/백업·계정 삭제·내보내기 및 OS 캡처/메모리/실기기 Keystore·DB 손상 복구 검증은 별도. 개별 삭제는 SQL 삭제이며 물리적 덮어쓰기 보장 아님. 전체 로컬 삭제는 owner key 삭제 + row 삭제, 다른 계정/서버 자료는 보존. 앱 삭제/키 손실 시 로컬 자료 복구 불가. 실제 운영 활성화 및 과금 없음.
