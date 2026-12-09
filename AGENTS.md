# Fit Partner 개발 지침

기준: 2026-12-09, FP-01. [공통 신규 Android 표준](https://docs.google.com/document/d/1ZYG5oBcR7q2ZhCRbUfTNZSMuV6EaeWjvkBOWdJd3PYs/edit), [Drive](https://drive.google.com/drive/folders/18OwY-v3sFGBSuE_7CXWVHy6KFUseBaeF), [PRD](docs/PRODUCT_SPEC.md), [로드맵](docs/ROADMAP.md).
- 최신 사용자 승인 범위와 앱별 안전 기준을 우선한다. 작업 ID/선행/인수 조건을 먼저 확인하고 기능별 브랜치/PR을 사용한다. 기존 데이터, 동작, 네이밍을 보존한다.
- Kotlin/Compose/MVVM 기본선. FP-03에서 실제 패키지·SDK·안정 의존성·빌드 명령을 확정한다. 최소 권한, 한국어/접근성, 라이트·다크, 폴더블·태블릿·큰 글자 대응.
- PR: 빌드, 단위, Lint, 보안·라이선스·정책, 변경 기능 테스트. 인증·결제·개인정보·데이터 삭제/동기화·음성 권한은 추가 통합 계측. 정확한 HEAD의 필수 검사 미통과 시 병합 금지. 배치 동결된 main에서 전체 회귀 계측 1회; 실패/변경 시 재검증. 캡처와 시각검수/실기기를 분리한다.
- Actions 실행 URL, SHA, 결과, 누락 증빙을 기록하며 중복 실행·반복 조회를 피한다. 문서 등록은 앱 실행/CI/QA 성공이 아니다.
- 앱·저장소·Drive·로그·PR·아티팩트에 실제 API 키, 서비스계정 JSON, 결제토큰, 키스토어, 건강기록, 사진·원음 포함 금지. 서비스 계정 비밀은 서버 Secret Manager, 환경 분리, 최소 권한. 테스트에는 합성 데이터만 사용한다.
- AI는 일반 운동·영양 정보만 제공한다. 통증/위험 신호 우선 중단, 의학적 진단·처방·약 변경·극단적 감량·무리한 증량 금지. AI 결과를 스키마/안전 규칙으로 검증하고 실패 시 안전한 대체 또는 중단. 카메라/센서 없는 자세 판정 금지. 원음 저장 및 상시 마이크 금지.
- 사용자별 인증·동의·구독/체험 자격 및 서버 비용 예약 검증 없이는 외부 AI 호출 금지. 클라이언트 직접 키/권한 변경 금지. 삭제·기존 기록 열람과 로컬 세트/타이머는 구독 만료 시에도 보장한다.
- 실제 코드·CI는 FP-03부터. 모든 승인된 개발 및 QA가 끝나고 정확한 main SHA 확정 전 릴리스 금지. AAB 서명, internal, closed, production 각각 별도 사용자 승인. PR/main/tag/workflow_run/issue_comment에서 Play 변경 금지. Firebase/서버 운영 배포 역시 별도 승인.
- 서명·package/versionCode/SHA-256·AAB 일치·트랙을 fail-closed 검증; 다음 트랙에 같은 AAB/버전 재사용. Drive 빌드 파일 최대 10개, 삭제 별도 승인.
- 상태: 착수 대기/진행/실행 링크 제공/확인 필요/실패/완료/보류. 실제 검증하지 않은 결과를 완료 처리하지 않는다.

## FP-03 개발 기반
- `com.haebi.fitpartner` / debug `.debug`, minSdk 29, compile/target 36; JDK 17. Gradle wrapper와 버전 카탈로그를 사용한다. 실제 패키지 Play 등록 상태는 미확인.
- 검증: `./gradlew :app:assembleDebug :app:testDebugUnitTest :app:lintDebug`, 연결된 기기에서 `:app:connectedDebugAndroidTest`, `python3 ci/verify_foundation.py`. FP-03 정책 게이트는 이후 기능/권한 추가 시 명시된 승인 범위와 함께 갱신하되 보안 검사를 우회하지 않는다. 직접/전이 의존성·취약점 및 라이선스 출시 감사 별도.
- FP-02 디자인 초안과 확정된 문서가 충돌하면 PRD/화면목록(5탭, 자체 무료 체험, 월 9,900원)이 우선. 사용자 승인·Drive 원본 확인 후 상세 화면 반영. 임시 탭 화면은 기능 완료 아님.
