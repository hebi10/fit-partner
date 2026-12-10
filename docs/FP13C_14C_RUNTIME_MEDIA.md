# FP-13C / FP-14C 운영 연결 후보 — 미디어 및 공개 권한
2026-12-10. 실제 운영 배포·클라우드 리소스 생성·실제 사진 수집은 제외.
- 서버 측 PNG 제한 검증 및 메타데이터 제거: Android 기존 sanitized PNG 경로에 맞춰 RGB/RGBA 8-bit 비인터레이스, 1600px/8MiB 상한, CRC/압축 해제 길이 검증, 부가 chunk 미복사, APNG/미지원 포맷 거절. 실제 입력은 아직 테스트 데이터만.
- 서버 Firebase Admin/Storage bucket 주입 adapter, private object generation 검증 및 immutable upload. Firestore 사전 staging/owner capacity, 완료 전 비노출, 삭제 시 먼저 논리 접근 차단 후 generation 고정 삭제 및 quota 반환. 실패/불명 업로드는 접근 차단·수동 reconciliation 유지. 계정별 100장/200MiB는 잠정 상한으로 실서비스 정책 승인 필요. 원본/공개 URL 생성 없음. 운영 bucket public access prevention, soft delete/backup/retention, reconciliation worker 및 실제 Storage emulator/실기기 검증은 후속.
- 명시적 사진 저장 동의와 커뮤니티 공개 동의를 분리. 공개 grant는 소유자 사진의 특정 revision/generation에 연결하고 관리자가 검토하기 전 비노출. 사진 원본을 공개 bucket에 복사하지 않고 인증 서버를 통해 제한적으로 제공하는 설계 선택: 즉시 공개 철회 및 orphan 복제 방지 목적. 공개 승인/신고 숨김/차단/철회, 양방향 block 및 owner consent epoch 검증. 실제 UI·feed pagination/관리자 업무·UGC 심사/탈퇴 보존/차단 해제는 후속.
- 운영 인증, 삭제 이력 보존, 실제 클라우드 및 미디어 AI 호출은 승인·비용·보안 검증 전 기본 비활성. 기존 Storage/Firestore client deny-all 정책 유지.
