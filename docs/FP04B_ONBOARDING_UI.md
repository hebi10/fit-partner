# FP-04B 로그인·온보딩 개발 화면

- FP-04A 상태 모델 위에 S01~S06 입력 화면 연결. 실제 앱 첫 실행 안내, 연령/약관/개인정보 및 건강·AI 동의, 목표/측정치, 주 3·4일/장비/제한 확인, 검토·오류·로그아웃. 비밀번호는 화면 메모리만, 실제 건강정보 입력 금지 안내. 서버 저장·체험 시작·AI 연결은 아직 수행하지 않는다.
- FP-01 기획 및 FP-02 보드 정정 기준에 따른 개발용 UI이며 최종 픽셀/디자인 승인 아님. 최종 약관/개인정보 처리 안내 및 동의 저장 필요.
- Android Firebase Auth 24.2.0 (stable, Firebase Android BoM 34.19.0 대응) debugImplementation만 사용. debug named app, demo-fit-partner-fp05, 10.0.2.2:9099, 가상 example.invalid 계정만. 출시 빌드에는 SDK 의존성/INTERNET 권한/cleartext 예외/인증 구현 없음, fail closed. Google Credential Manager 및 실제 운영 Firebase/서버 ID 검증과 저장은 다음 단계.
- 독립 Android Auth emulator CI는 CLI pinned direct version + 별도 androidTest source set으로 실제 register/sign-in/잘못된 비밀번호 검증. 정상 Android CI에서는 일반 UI 테스트와 기존 5탭 smoke 실행. 5탭 preview는 debug만 제공하며 실제 권한이나 체험을 부여하지 않는다.
- 참고: https://firebase.google.com/docs/emulator-suite/connect_auth ; https://firebase.google.com/support/release-notes/android
