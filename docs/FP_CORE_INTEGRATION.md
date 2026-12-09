# FP-07~12 개발 기반 통합 검증

기준 main: 924c6f8627a4cbeaef6e16a1af91f8e2abd4f9de. 기존 기능 PR을 매 병합마다 다시 동일 빌드하는 대신, 의존성 순서대로 검증된 소스와 새 개발 작업을 하나의 통합 후보로 구성. 기존 PR/브랜치는 통합 검증 전 닫거나 삭제하지 않는다.
- #6/9: d905cdba645f4fc6e169e73b70b92b22b9067922 (FP-07A/B/C, synthetic trial plan)
- #7/10/11/13: 6e4ca9ce0a4ff31eb68a5ac14600bdb8aa3c2f33 (세션, 로컬 TTS, Room 저장, 복구)
- #8/12: 65a418d70acb081fc7c3bb8d3ec4971ea76ce32e, 74958f2033e1b93ca7efec0de5b85c66a1860066 (신체/식단, 공통 DB)
- #14: ce19a5ca23f87ccca16639f925ff496317ca1e6f (보고서 통계)
- #15: ca60da64c1a554b24b856a3f7884c8e45979fa41 (구독 정책)
공통 Room 파일의 동일 blob 확인, 최신 Auth/카탈로그/Gradle 설정을 보존하고 상태 탭·운동 탭 개발용 진입점을 결합. 각 PR head의 합성 코드 및 관련 테스트를 포함하고, main의 기존 파일 삭제 없음. 실제 카탈로그 미검수로 추천 차단. release 인증 및 모든 개발용 UI/DB는 비활성. 운영 API·Firebase·Play/서명/과금 없음.
통합 PR은 Draft 상태에서 정확한 HEAD의 Android(디버그/릴리스 빌드, unit, Lint, policy, API36 전체 smoke), Firebase Auth·Firestore emulator, 서버, GitGuardian 등 필수 검사를 모두 실행. 이전 CI 실패를 우회하거나 숨기지 않는다. 최신 main 및 선행 관계 재확인 후 merge commit으로 통합하는 방식을 사용해 원본 PR 계보 보존; 기존 PR이 자동 닫혔는지 검증. 독립 CI와 실제 기기/운영 검증은 별도.
