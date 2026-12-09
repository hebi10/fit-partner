# Fit Partner (핏파트너)

월 9,900원의 24시간 AI 퍼스널 트레이너. 한국어 Android 앱으로, 운동 계획·음성 코칭·운동 및 신체/식단 기록·AI 리포트·사진 기록과 커뮤니티를 제공합니다.

## 상태
FP-01 기획 기준선 수립(2026-12-09 KST). [STD-02 현황판](https://docs.google.com/spreadsheets/d/1nNIaBAsbEx0IuOauGdTgZZCk1pP6Wwup9nxw3eGfQp4/edit): FP-001~016 및 복수 선행관계 34건 등록·검증. 앱 코드, 빌드, CI, Firebase, 결제, Play Console은 아직 구성/검증되지 않았습니다. 기획 단계의 문서 등록만 수행합니다.

## 개발 기준
- Kotlin / Jetpack Compose / MVVM, Room, Firebase Auth/Firestore/Storage, 서버 중계 OpenAI API, Android TTS, Play Billing을 기본 설계로 채택. 상세 버전/패키지명은 FP-03에서 확인 후 확정합니다.
- 결제수단 미등록 7일 체험, 월 9,900원 구독. 이전 기록 열람은 구독과 무관하게 보장합니다.
- 24시간 이용 가능이라는 의미이며 상시 마이크나 실시간 음성 API 연결이 아닙니다. 의료 서비스가 아니며 실제 자세 인식은 초기 범위에서 제외합니다.
- [개발 지침](AGENTS.md) · [PRD](docs/PRODUCT_SPEC.md) · [아키텍처](docs/ARCHITECTURE.md) · [화면 목록](docs/SCREEN_LIST.md) · [AI 비용 정책](docs/AI_COST_POLICY.md) · [로드맵](docs/ROADMAP.md)
- [Drive 프로젝트 폴더](https://drive.google.com/drive/folders/18OwY-v3sFGBSuE_7CXWVHy6KFUseBaeF)

## 실행 및 검증 (FP-03)
개발용 Android 뼈대: Kotlin/Compose, JDK 17, Gradle 8.13, minSdk 29, target/compileSdk 36. Android Studio에서 루트 열기 또는 SDK 환경 설정 후:
```sh
./gradlew :app:assembleDebug :app:testDebugUnitTest :app:lintDebug
./gradlew :app:connectedDebugAndroidTest
```
Windows에서는 `gradlew.bat` 사용. 기본 앱은 운동 탭으로 시작하고 5탭을 탐색할 수 있습니다. 모든 실제 서비스 기능은 후속 단계이며 개발 화면은 결제·API·기록 저장을 하지 않습니다. debug 패키지 `com.haebi.fitpartner.debug`, 출시 후보 패키지 `com.haebi.fitpartner`(Play 등록 여부 미확인).
- [FP-03 검증 계약](docs/FP03_FOUNDATION.md)
- [직접 의존성 출처](docs/THIRD_PARTY_NOTICES.md)
- [CI](https://github.com/hebi10/fit-partner/actions)
CI 결과와 main 병합 여부는 PR/Actions에서 확인합니다. 별도 승인 전 Firebase 운영 변경, 서명 AAB, Play 배포 금지.
