# FP-09A 운동 기록 영속 저장 기반
Room 2.8.5 / KSP 2.3.12, debug variant only. 공통 demo_records 테이블의 UID(namespace fixture-), 종류, ID, revision 및 JSON snapshot. 단일 SQL CAS로 세션 상태와 완료 세트를 함께 저장; 앱 DB 닫기·재열기, 다른 owner 차단, stale revision 거절, boot 변경 복구, 종료 세션 tombstone 계측 테스트. IO dispatcher 필요, destructive migration 및 main thread query 허용 없음. schema export는 build/room-schemas 및 CI artifact; CI 결과 확인 후 migration 기준 등록.
합성 데이터 전용 저장소이며 암호화된 운영 건강 데이터베이스·실제 인증·Room UI 연결·정규화된 세트 이력·동기화/outbox는 FP-09B 이후. release 소스/런타임 의존성에는 debug DB 미포함. 실제 사용자 정보/운영 서버/배포 없음.
참고: https://developer.android.com/jetpack/androidx/releases/room
