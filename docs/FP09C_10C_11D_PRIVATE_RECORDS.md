# FP-09C · FP-10C · FP-11D 계정별 실제 로컬 기록
2026-12-10. PR #32 병합 기준. 개발용 평문 DemoRecordDb 및 합성 세션은 그대로 유지, 실제 계정과 섞지 않음.
- 새 Room DB private_records: hashed UID namespace, random slot, revision, ciphertext만 저장. 건강/식단/수행 운동/날짜/종류/논리 ID는 AES-256-GCM 암호화, Android Keystore 계정별 키, 랜덤 IV, owner/slot/revision AAD. 데이터 키가 사라진 기존 레코드는 복호화하지 않고 오류 처리. destructive migration 금지, 실제 schema baseline 검토 후 commit 별도. 기존 Room 2.8.5 재사용, 신규 외부 의존성 없음.
- 현재 검증된 계정 및 저장된 건강 동의로 접근 제한, 구독/AI 동의 불필요. 기존 HealthSnapshot codec/도메인 및 ReportAggregator 재사용. 수동 운동 기록은 실제 수행한 운동·계획/완료 세트 및 기록 결과, AI 추천/검수되지 않은 자세 안내 아님. 입력 열량 수치만 기록, 빈 값은 null. 기록 수정은 revision CAS, 삭제 후 재입력은 신규 수동 기록(원격 동기화 없음).
- 계정당 5,000개 기록 제한은 잠정 안전 상한, 현재 모든 레코드를 복호화하여 조회하므로 실데이터 규모별 성능 시험 후 구조/한도를 확정해야 함. 원격 동기화/백업·계정 삭제·내보내기 및 OS 캡처/메모리/실기기 Keystore·DB 손상 복구 검증은 별도. 개별 삭제는 SQL 삭제이며 물리적 덮어쓰기 보장 아님. 전체 로컬 삭제는 owner key 삭제 + row 삭제, 다른 계정/서버 자료는 보존. 앱 삭제/키 손실 시 로컬 자료 복구 불가. 실제 운영 활성화 및 과금 없음.

- 인증된 RuntimeHome의 나의 상태/운동 탭에 실제 로컬 신체·식단·수행 운동 목록 및 날짜별 입력/수정/삭제, 일·주·월 기록 기반 보고서 연결. 건강 동의 거절 시 입력/열람 금지, 설정에서 현재 계정 전체 로컬 기록 삭제 가능. 모달 보안 플래그, 개인정보 폼은 remember만 사용하며 saved state에 넣지 않음. 다른 계정 및 서버 데이터 삭제 없음. 기존 미리보기 화면과 분리. 실제 외부 AI/운동 추천/음성 실행·보고서 서버 archive 및 동기화는 미연결. 기기 내 보고서 재계산 결과를 AI 생성으로 표시하지 않음.

- 보완: revision 외에 무작위 storage slot을 편집 버전 토큰으로 사용해 삭제 후 재등록된 같은 날짜 기록에 이전 화면의 stale edit가 적용되지 않도록 한다. DB read 전에 owner row count 및 암호문 총량(8MiB)을 검사. 초기 제한이며 실데이터 성능 검증 필요. Android 계측에 실제 Room/Keystore, ciphertext AAD tamper, 계정 변경/동의 철회, purge 및 보고서 표본 테스트 추가.

- 2026-12-10 CI 후속: Android 48499745904에서 기존 PrivatePhotoPreviewUiTest가 Compose gap-buffer SlotWriter.moveSlotGapTo ArrayIndexOutOfBoundsException으로 13/26 시점에 앱 프로세스 종료. 기록 기능 전체 계측 미완료. 병합된 FP-15B main을 feature에 통합. 사진 목록/비교 composable의 ID·revision key, IO 조회 결과 단일 게시 및 삭제/선택/버전이 맞는 사본만 표시, 저장 중 선택 방지. 해당 테스트만 권장 Compose v2 rule과 명시적인 활성화/비교 상태 대기, 선택 토글 및 삭제 후 남은 실제 사본 확인을 추가. 테스트 제외/실패 무시·의존성 버전 변경 없음. 이 변경은 충돌 가능성을 줄이는 가설 기반 수정이며 Compose 내부 오류의 정확한 원인은 미확정. 정확한 새 HEAD 전체 Android/Auth/GitGuardian 검증 성공 전 병합 금지. Room 생성 schema baseline과 실기기 검증은 후속.
