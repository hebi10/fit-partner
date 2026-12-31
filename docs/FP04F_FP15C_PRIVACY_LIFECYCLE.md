# FP-04F · FP-15C 데이터 관리 1차
기준: main 2d3985fe5964c068a8ee441adedfbdb738e1b8a6 (#46 병합), 2026-12-15 KST. FEAT-01/06~14 인수 조건 중 데이터 내보내기·삭제/보관 정리. 전체 개인정보 기능 완료 또는 출시 승인 아님.

## 구현 및 범위
- 설정의 기기 기록 내보내기: 현재 확인된 계정의 암호화 Room에서 상태/식단/수동·가이드 운동(진행 중 포함)/보고서 선택·아카이브를 JSON schema 1로 생성. 캐시된 계획, 동기화 내부 metadata, 원시 인증정보, 계정 hash/암호키 제외. 구독·AI 호출 없음. 기존 건강정보 읽기 동의 및 현재 UID 확인을 유지하며 미동의/계정 전환 시 금지. SAF에서 사용자가 지정한 URI로만 저장, 평문 및 앱 외부 복사본의 위험을 선택 전 안내. 앱 내부 평문 캐시 없음. 저장 후 길이·SHA-256 readback 검증 성공 때만 성공 표시. 실패/취소 때 새 문서 삭제 시도, 제공자 제약으로 실패할 수 있어 알림 표시. 실기기에서 실제 파일 열기·클라우드 제공자/중도 프로세스 종료 및 다른 기기 복사본은 추가 검증.
- 서버: 독립 기본 off privacyExport, profile+recordSync 의존. POST profile/backup manifest/page만 명시 허용. Firebase ID token의 auth_time 5분 이내 및 App Check/취소 토큰 검증, UID 기반 rate limit, 계정/backup revision·epoch 고정. 별도 읽기 export는 사용자가 요청한 정보 접근이므로 동기화 동의 철회 후에도 저장된 기존 백업을 읽되 복원/동기화/AI 권한을 변경하지 않는다. 사진/커뮤니티/외부 AI·결제 데이터 및 Android 서버 내보내기 통합은 후속. 기본 host·demo config에 기능 활성화하지 않음.
- 만료된 분할 동기화 draft 정리: 내부 함수만 제공, 1회 최대 50개/각 32 parts, expiry 및 owner/id/index를 tx에서 재검증; 갱신/commit 중 경쟁과 타 계정/확정 backup 보존. 불일치 데이터는 삭제하지 않고 카운트로 보고. 주기적 실행·오류 격리/작업 관측은 배포 전 개발 및 승인 필요.
- 계정 삭제: 본인 명시 확인·구독 별도 관리 인지·계정 revision과 idempotency key 기반 internal intake 준비. 이 단계는 삭제 요청 서비스 공개 아님. intake는 계정을 잠그거나 삭제하지 않는다. 미래 오케스트레이터가 검증된 계정을 fence하고 기존 처리 drain한 뒤 processing으로 전환했을 때만 프로필과 확정/임시 기록 및 하위 parts를 한 tx에서 삭제할 수 있는 별도 phase; 다른 소유자/불일치 조건에서는 실패. records_removed는 전체 삭제가 아니며 deleted=false. 외부 API·앱 삭제 버튼·유저 데이터 작업 및 운영 배포 없음.

## 2026-12-31 설정 및 삭제 요청 보호

- 설정에서 저장할 내용과 제외 항목을 먼저 확인한다. 내보낸 파일은 기기 기록 삭제 후에도 남으며 서버 백업, 사진, 계정과 구독은 별도로 관리한다. 계정 전환 시 이전 확인창과 처리 결과를 재사용하지 않는다.
- 내부 모듈에서만 준비된 요청을 취소할 수 있다. 활성 계정과 소유자, 요청 ID를 같은 트랜잭션에서 대조한다. 취소 재시도는 같은 결과를 반환하며 처리 중인 요청은 취소할 수 없다. 새로 요청할 때는 최신 계정 버전과 새 요청 ID가 필요하다.
- 프로필과 기록이 제거된 단계에서도 전체 삭제 완료를 표시하지 않는다. 공개 삭제·취소 API와 운영 작업은 제공하지 않는다. 중단 후 복귀와 이전 요청의 재전송은 합성 자료로 검사한다.

## 전체 계정 삭제/내보내기 후속 및 차단
1. 인증: 사용자 재로그인(토큰 단순 갱신은 불충분), 앱·외부 삭제 요청 경로, 취소 불가 단계/중복/진행/재시도, durable worker/lease, 모든 route/Firestore transaction과 외부 호출 fence, 토큰 폐기 및 Auth 삭제 마지막 단계. 기존 앱/다른 기기 로컬 키·캐시 제거 검증.
2. Firestore: owner 필드 또는 결정적 ID가 있는 accounts/profiles/recordBackups/drafts/parts, photos/photoQuota, publications/reactions/blocks/reports/audit, attendance/attempts, activePlans/plans/reports/AI requests. owner 없는 hash 기반 runtimeAiUsage/periods/days·communityPostDays·attendanceShares의 소유관계/역색인/기존 문서 마이그레이션 확정. 공유 게시글 반응 수 및 신고/감사 기록의 안전한 최소 보유/비식별 정책, 다른 사람의 데이터 보존.
3. Storage: owner prefix만, generation 검증, staging/deleting/soft-delete/versioning/보관 및 in-flight upload 정리 후 실제 삭제 확인. 사용자가 내려받은 파일은 따로 삭제해야 함.
4. 결제/AI: 대기 중 비용 예약/정산·global aggregate 보존, purchase binding/RTDN 및 법정·회계 보관 기준/최소화 검토. 계정 삭제는 Play 구독 해지를 자동 수행하지 않음. 외부 처리자 보관/요청 경로와 실제 정책 확인.
5. 서버 export UI: 재인증·명시 동의·저장 위치 선택 후 서버+기기 데이터 범위를 정확히 구분, 사진 바이트/커뮤니티 본인 활동의 제한 및 페이지 consistency, 중단/회복·file readback. 성능/Android 29,35,36/실기기·TalkBack·폴더블/디자인 전체 QA. 
6. worker 운영 enable/scheduler, 서버·Google Play 배포는 별도 승인. 전체 FEAT/개인정보/정책 및 삭제 실제 동작이 검증되기 전 완료 처리 금지.

## 검증 기준
- 단위: 최근 인증/iat 우회·미래/누락/폐기 토큰·다른 App ID 거절, 기본 off, 삭제 route 없음.
- Firestore emulator: 2계정/동기화 v1→v2, 만료 draft만 삭제, 확정 backup/다른 계정 draft 보존, 동의 철회 뒤 export 전용 읽기, stale revision/재인증/UID injection 거절, intake idempotency, fence 없거나 손상된 owner child 거절, locked phase 재시도 및 타 계정 보존, deleted=false.
- Android: 현재 UID/건강 동의, 다른 계정/삭제 후 보존, JSON 정확성, 경고/취소 UI. 실제 SAF 파일 저장·강제종료/큰 데이터 및 다른 device는 별도.
