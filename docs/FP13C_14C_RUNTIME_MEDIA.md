# FP-13C / FP-14C 운영 연결 후보 — 미디어 및 공개 권한
2026-12-10. 실제 운영 배포·클라우드 리소스 생성·실제 사진 수집은 제외.
- 서버 측 PNG 제한 검증 및 메타데이터 제거: Android 기존 sanitized PNG 경로에 맞춰 RGB/RGBA 8-bit 비인터레이스, 1600px/8MiB 상한, CRC/압축 해제 길이 검증, 부가 chunk 미복사, APNG/미지원 포맷 거절. 실제 입력은 아직 테스트 데이터만.
- 서버 Firebase Admin/Storage bucket 주입 adapter, private object generation 검증 및 immutable upload. Firestore 사전 staging/owner capacity, 완료 전 비노출, 삭제 시 먼저 논리 접근 차단 후 generation 고정 삭제 및 quota 반환. 실패/불명 업로드는 접근 차단·수동 reconciliation 유지. 계정별 100장/200MiB는 잠정 상한으로 실서비스 정책 승인 필요. 원본/공개 URL 생성 없음. 운영 bucket public access prevention, soft delete/backup/retention, reconciliation worker 및 실제 Storage emulator/실기기 검증은 후속.
- 명시적 사진 저장 동의와 커뮤니티 공개 동의를 분리. 공개 grant는 소유자 사진의 특정 revision/generation에 연결하고 관리자가 검토하기 전 비노출. 사진 원본을 공개 bucket에 복사하지 않고 인증 서버를 통해 제한적으로 제공하는 설계 선택: 즉시 공개 철회 및 orphan 복제 방지 목적. 공개 승인/신고 숨김/차단/철회, 양방향 block 및 owner consent epoch 검증. 실제 UI·feed pagination/관리자 업무·UGC 심사/탈퇴 보존/차단 해제는 후속.
- 운영 인증, 삭제 이력 보존, 실제 클라우드 및 미디어 AI 호출은 승인·비용·보안 검증 전 기본 비활성. 기존 Storage/Firestore client deny-all 정책 유지.

## AI·서버 연결
- createRuntime 명시적 privateMedia / mediaPublication / mealPhoto feature flag, 기존 Auth/App Check와 UID rate limit 재사용. Bucket 및 관리자 검증 adapter 주입. 기본 비활성, 실제 운영 listener/설정/리소스 변경 없음. 관리자 사진 열람 별도 권한 검증, 공개 피드와 검수 대기 pagination 및 비공개 사진 상태 목록. Firestore index 정의 추가(배포 미실행). 기존 사진/커뮤니티 동의 철회 epoch는 재동의 후 기존 공개가 자동 재등장하지 않도록 함.
- 식단 AI는 paid 권한 및 별도 AI 사진 전송 동의, food-only 확인, photo revision/generation, health/AI/photo consent 검증. 실제 Responses API의 input_image base64/data URL, store=false/strict structured output, low detail. 모델 및 가격은 서버 승인 설정, token 상한 측정 전 활성화 금지. 기존 보고서와 owner lock, 요청 키, 사용자/전역 비용 원장 공유; 월 20장 잠정 한도, 비용 미확인 예약 유지, 초과 시 전역 halt, 동의 철회 후 응답 미반환. 영양 범위 추정 및 정보 부족 상태만 반환; 수동 입력·수정과 실제 UI, 공급자 이미지 처리/원가·국외이전 동의 검증은 후속. 참고 https://developers.openai.com/api/docs/guides/images-vision , https://docs.cloud.google.com/storage/docs/samples/storage-upload-file .

- 추가 안전 보완: 사진 로드·동의 재검증에서 실패해 provider 호출이 확실히 시작되지 않은 경우에만 원자적으로 예약·사진 사용량·동시 실행 잠금을 반환한다. 이미 전송되었거나 불명인 요청은 unknown 유지; 동일 키는 released 재생만 하고 재전송하지 않는다. 실제 Firestore emulator 회귀에서 pre-send 실패 및 새 키 재시도 검증.
