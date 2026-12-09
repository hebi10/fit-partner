# FP-08B 개발용 음성 및 운동 화면
FP-08A 상태 엔진과 실제 Android TextToSpeech 연결. debug 운동 탭에 합성 세션만 제공. 네트워크 음성 제외, 한국어 오프라인 음성 미설치 시 텍스트 유지, 오디오 포커스 손실 및 화면 이탈 시 정지/일시정지. 타이머·세트·위험 신호 버튼, 명시적 안전 체크, UI 계측 테스트. 실제 음성 출력 청취와 Bluetooth/잠금/foreground service·프로세스 재시작 및 Room 연동은 후속. release에서는 화면/음성 구현 없음. 미검수 운동, 실제 사용자 데이터, 마이크, 외부 AI 및 결제·배포 없음.
공식 TTS: https://developer.android.com/reference/android/speech/tts/TextToSpeech
