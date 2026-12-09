# FP-06A — 운동 카탈로그 초안 및 검증 엔진

원본 JSON: assets/exercises.v1.json (schemaVersion 1, 66개 후보). 장비/부위/운동 패턴/난이도, 한국어 검색 및 영어 별칭, 독자 작성 안내·호흡·주의, 제한 태그, 동일 운동 패턴의 대체 후보 ID, 출처 참조, 검수 상태를 제공. 영문 ID는 안정적으로 유지하며 변경 시 버전 및 마이그레이션을 기록.
실행: `node --test catalog/catalog.test.mjs` (Node 24, 외부 패키지 없음).

현재 모든 종목 pending이고 releaseReady=false. 실제 사용자 루틴의 추천, 개인 부상·질환에 대한 안전성 판정, 전문가 검수 완료를 의미하지 않는다. 참조한 ACE 운동 라이브러리 및 Mayo Clinic 일반 안전 자료를 기반으로 작성한 초안이며 66개 개별 종목 출처/자세/금기 매핑을 검증했다는 뜻이 아니다. 원문·사진·동영상 재사용 없음. 공개 전 개별 종목 출처와 자세·호흡·난이도·제한/기구·대체를 자격 있는 검토자가 점검하고 검토자·일자·개별 출처·권리 근거 기록 필수.
검색은 초안 확인용, 실제 계획 추천은 승인된 release와 종목에서만 동작. 미등록 ID, 불명확한 제한/증상, 장비 불충분, 난이도 초과, 제한 태그 충돌을 차단. 운동 중 통증·위험 신호는 대체 추천 없이 중단. 제한 태그는 보수적 제외 조건일 뿐 의료적 적합 판정 아님. 대체 후보도 등가 부하 또는 효과 보장 아님.
FP-06B: FP-03 main 통합 후 Android 자산/Repository·S12/S13 UI/선택 검증, 서버/AI와 동일 버전·ID 계약, 개별 근거/검수, 전체 테스트. FP-03 기존 정책의 단일 workflow 제한은 검증 전용 allowlist로 명시적으로 보완 후 통합, 기존 보안 게이트 유지. 운영/배포 변경 없음.
참조: https://www.acefitness.org/resources/everyone/exercise-library/ ; https://www.mayoclinic.org/healthy-lifestyle/fitness/in-depth/weight-training/art-20045842 .

## FP-06B Android 연동
Gradle assets에 동일 원본 디렉터리를 연결했습니다. Android repository는 버전, 참조, 검수 증빙, 교차 참조를 검증하고 조회용 메타데이터를 제공합니다. 실제 추천/자세 안내는 releaseReady 및 검수 조건을 통과해야만 가능. 모든 현재 데이터는 draft이며 상세 UI/전문 검수·서버 연동 검증은 남았습니다. 테스트용 승인 fixture는 실제 데이터에 반영하지 않습니다.
