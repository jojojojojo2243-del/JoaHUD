# 조아 HUD

안 쓰는 폰을 차 유리에 비춰 쓰는 운전 화면입니다. v103부터 새로 만든 앱입니다. (v102까지의 코드는 저장소 기록에 있습니다)

- 길안내: 카카오 길안내 SDK를 앱 안에서 씀
- 음성: 폰 안에서만 처리 (sherpa-onnx, SenseVoice, Silero VAD)
- 카카오 키는 앱 설정 화면에서 직접 넣음. 이 저장소에는 넣지 말 것
- main에 올리면 GitHub Actions가 설치 파일을 만들어 배포하고, 앱이 받아서 운전이 끝난 뒤 설치함
- 설치 파일: https://github.com/jojojojojo2243-del/JoaHUD/releases/latest
