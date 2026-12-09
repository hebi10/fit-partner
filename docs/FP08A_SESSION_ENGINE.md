# FP-08A 음성 트레이닝 상태 코어

독립 Kotlin 도메인, 합성 plan fixture. 명시적 안전 체크 → 준비운동 → 운동 소개 → 세트 시작/사용자 완료 → 휴식 → 다음 세트/종목 → 정리운동/완료. 중단·건너뛰기·일시정지·복귀. 완료 ID와 revision 확인, timer는 자동 세트 시작/기록을 하지 않음. elapsed monotonic clock + boot ID, 재부팅 및 process recovery는 명시 안전 재확인. active set 중단은 다시 시작 필요. 위험 신호는 stale UI에서도 stop, 세션 재개 금지. 
SessionStore 원자 compare-and-set 및 persist-before-cue 계약만 구현(실제 Room 영속화 FP-09). Cue enum은 TTS 연결점이며 실제 음성 출력·Foreground Service·알림·오디오 포커스·Bluetooth·STT·프로세스 재시작의 플랫폼 계측은 FP-08B 이후. 안전 신호 발생 시 UI/음성은 저장 성공 여부와 무관하게 즉시 정지해야 하며 이 코어가 임상적 안전 판정을 하는 것은 아님. 
단위 테스트 10개 작성. 실제 검수된 FP-07 계획과 연결 전 실사용 운동 안내 금지. 실제 사용자 기록·마이크·운영·배포 변경 없음.
