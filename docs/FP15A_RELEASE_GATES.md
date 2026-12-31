# FP-15A 출시 전 QA 게이트 및 증빙
2026-12-10 · 기준 main 9c8fa498b6669d3c787aea9b60a395082ec9aa9c (PR #26 병합). 현재는 개발 기능의 CI 성공 단계이지 출시 가능한 앱이 아니다.
## 실제 확인된 정적 차단
- release PlatformAuth는 available=false; release PreviewEntry 7개는 Unit stub. 운영 인증 및 주요 기능 화면이 연결되지 않음.
- main manifest INTERNET 미설정, debug만 에뮬레이터 연결. 운영 HTTPS/App Check와 실제 서비스 환경 없음.
- canonical 운동 66개는 pending 및 releaseReady=false. 전문 검수 전 추천 잠금 유지.
- 서버 package-lock 및 Gradle verification-metadata, 체크인 Room schema baseline 없음. 실제 dependency 감사 및 migration/암호화 필요.
- 운영 runtime composition은 별도 PR #27 후보. 실제 Firebase/AI/Billing/클라우드·UGC를 실행하지 않음.
## 코드 및 CI
- ci/release_readiness.py: 실제 소스·운동 데이터·잠금·스키마 파일을 검사, static blocker 및 FP-02/04~16/정책 manual evidence inventory를 JSON으로 출력. --report-only는 증빙 수집이며 통과/출시 승인 아님. 기본 strict 명령은 fail closed. 파일 존재만으로 안전성을 인증하지 않음.
- 테스트 3건: 누락/미검수/stub 및 정적 차단이 없는 경우에도 운영 승인 불가를 검증.
- 검증 전용 fp-015-release-audit.yml: 위 테스트와 현재 inventory, 서버 의존성 lock graph 생성 및 npm audit high/critical gate. 실패를 무시하거나 자동 수정하지 않음. lock/audit artifact를 검토 후 실제 repo lock을 확정. npm audit은 알려진 취약점 자료 범위의 검사로 전체 보안·Gradle 전이/라이선스 감사 대체 아님.
## 실제 출시 전 순서
1. 운영 Firebase project/HTTPS endpoint 및 Secret Manager/ADC 구성은 사용자 승인 범위에서 결정, 앱 release 실제 인증·프로필·기록 연동.
2. 서버 외부 AI 실제 계정·권한·모델/가격·동의·원가/회복 테스트, 운동 전문 검수 후 루틴 활성화. 실제 앱 데이터 및 전체 안전/개인정보 경계.
3. Play 실제 앱·상품 ID, 승인된 테스트 트랙과 구매/복원/RTDN/환불 검증. photo private storage·공개 철회 및 UGC 검토, 영양 추정.
4. FP-02 최종 시안·상태/다크·실제 캡처 대조, API29/35/36·실기기 및 foldable/큰 글자/TalkBack, 개인정보 내보내기/삭제 및 정책 검토.
5. 정확 main full regression/보안·license·비용 증빙 확인 후 FP-16 각 서명/배포 승인. 현재 서명·업로드·프로덕션 변경 금지.

## 2026-12-10 실제 감사 및 보완
- 최초 감사 #48449554560 artifact #16356460963의 npm-audit.json을 다운로드해 검토. high 6, moderate 14, critical 0. high package: basic-ftp, firebase-tools, get-uri, pac-proxy-agent, proxy-agent, tar. 다수는 같은 전이 경로의 영향 패키지이며 운영 앱이 공격받았다는 뜻 아님.
- 감사가 제안한 공식 Firebase CLI v15.39.0(2026-12-10 00:55 UTC 게시)으로 정확 버전 갱신. 공식 release note의 Docker tar override 보안 수정 기준 8.1.2를 npm overrides로 정확 적용. 공식 https://github.com/firebase/firebase-tools/releases/tag/v15.39.0 . 앱 Kotlin/Compose/Room 및 Firebase Admin SDK 버전은 유지. Android Auth CI도 별도 임시 CLI 대신 같은 server/package.json에서 설치해 버전/override 불일치 제거. 모든 emulator/Android 테스트 및 npm audit 재검증 필요. 실제 운영 runtime 설치는 별도 lock으로 확정 필요.
- audit summary는 패키지명·위험도·수정 후보·advisory URL만 기록하며 기존 audit exit code를 그대로 실패 조건으로 사용. lock 생성은 artifact이며 저장소 lock commit 미완료. Java 25 미만 지원이 차기 CLI v16에서 종료 예정이므로 향후 Firebase emulator Java runtime을 별도 검증 후 전환; 이번에는 Android JDK 17/서버 JDK 21 그대로 유지.

## 2026-12-10 audited lock stabilization
- PR #28 all checks passed on e1d4c056e8b0cc79edc9db574a71703566785e45. Audit run 48450090365 artifact 16356165893 yielded the exact package-lock.json (315649 bytes, lockfileVersion 3, SHA-256 594ce915ae2b9118fda2150e19d552b5842ea6032942977fe89b440e8ffe5450, 675 resolved dependencies; all registry URLs and integrity fields checked). High/critical 0; moderate 13 remain. Copy preserved in project Drive. No claim of full security clearance.
- Integrated verified main 00718b6bd480c19890ebb9622b2d2e374edd80b1 without conflicts. Track exact lock and use npm ci in server/Auth/audit jobs; verify unchanged lock and run audit on relevant main pushes. Re-run full affected checks before merge. Runtime deployment dependencies, Gradle verification and Room schema still separate gates.

## 최종 후보의 저장소 호환성과 승인 확인

- Android CI 수동 실행에서 `final_candidate`를 켜면 API 29와 36을 모두 검사합니다. 일반 PR은 API 36을 유지합니다. 두 기기에서 같은 합성 자료로 v1 테이블 재개방, 소유자별 삭제, 암호화 저장, 복원, 내보내기를 검증합니다. #47의 내보내기 검사가 아직 포함되지 않은 커밋은 후보 검증에서 차단됩니다.
- 현재 체크인된 Room 스키마는 v1뿐입니다. 이번 테스트는 v1 테이블 구조를 직접 만들고 현재 Room에서 다시 여는 호환성 검사입니다. v2를 도입할 때 실제 앱과 같은 마이그레이션 설정을 테스트에 적용하고 변경 전후의 건수와 삭제 결과를 다시 확인합니다.
- 후보 기기 결과물은 API, 커밋, 검증 건수와 기준 버전만 보존합니다. 실제 건강 기록이나 내보낸 본문을 로그와 보고서에 추가하지 않습니다.
- FP-015 보고 성공은 목록 생성 결과입니다. 향후 서명 작업은 신뢰할 수 있는 main 실행의 판정 파일을 받아 `commit`이 승인 SHA 및 최신 main과 일치하고 정적 차단이 0건인지 먼저 확인해야 합니다. 같은 SHA의 두 API 검증 결과와 수동 증빙 항목별 승인도 모두 필요합니다. 별도 서명 승인이 없거나 증빙이 누락되면 키를 복원하기 전에 중단합니다. 현재 워크플로는 어떠한 서명이나 게시도 승인하지 않습니다.
