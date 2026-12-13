# SpireAdvisor 도우미 (SpireAdvisor Companion for Android)

> **[최신 APK 다운로드 (Releases)](https://github.com/tasty-armystew/SpireAdvisorCompanion/releases/latest)** · **[빌드 상태 (Actions)](https://github.com/tasty-armystew/SpireAdvisorCompanion/actions/workflows/build.yml)** · **[MIT License](LICENSE)**

안드로이드 기기에서 **Termux 설치나 터미널 명령어 입력 없이**, 클릭만으로 *Slay the Spire 2*의 [SpireAdvisor](https://github.com/YuuLuo/spire-advisor) 로컬 AI 추론 서버(`127.0.0.1:47800`), AI 모델(`.pt`), 모드(`.zip`)를 관리할 수 있는 오픈소스 컴패니언 앱입니다.

> **100% 오픈소스 & 투명한 빌드**
> 이 저장소에는 미리 컴파일된 바이너리(`.tgz` / `.apk`)나 개인 서명 키가 포함되지 않습니다.
> 릴리스에 배포되는 모든 APK는 **GitHub Actions**가 순수 소스코드와 공식 업스트림 저장소([Termux](https://packages.termux.dev), [PyPI](https://pypi.org), [YuuLuo/spire-advisor](https://github.com/YuuLuo/spire-advisor))로부터 직접 조립하여 빌드합니다.

---

## 주요 기능

* **Termux 불필요 (자동 런타임 설치)**
  * 앱 첫 실행 시 ARM64 안드로이드용 Python 3.14 + NumPy + PyTorch 런타임(`py_runtime.tgz`)을 릴리즈에서 자동으로 1회 내려받아 설치합니다. (APK 본체 약 4.5MB 초경량 유지)
* **원터치 AI 서버 제어 (`ForegroundService`)**
  * 버튼 하나로 `127.0.0.1:47800` AI 추론 서버를 백그라운드에 띄우고 상단바 알림으로 상태를 유지합니다.
  * 실시간 서버 로그 뷰어를 통해 동작 상태를 바로 확인할 수 있습니다.
* **상시 서버 알림 (서버가 살아 있는지 한눈에)**
  * 서버가 실행되는 동안 알림이 항상 표시되며, 실행 시간과 모델 수를 보여 주고 알림의 **`서버 끄기`** 로 바로 종료할 수 있습니다. 알림을 밀어서 지워도 다시 나타납니다.
  * 앱을 최근 앱 목록에서 닫아도 서버는 계속 실행됩니다. 서버가 스스로 종료되면 알림이 **`AI 서버가 꺼졌습니다`** 로 바뀌고 **`다시 시작`** 버튼이 붙습니다.

  ![서버 실행 중 알림](docs/screenshots/server-notification.png)
* **게임 중 서버 우선순위 보호 (지원 런처 한정)**
  * 지원 런처가 게임 실행 중 이 앱에 연결해, 안드로이드가 메모리 부족 시 AI 서버를 다른 백그라운드 앱보다 먼저 종료하지 않도록 합니다. 현재 [StS2 Launcher Mod Manager](https://github.com/iunius612/StS2-Launcher_Mod_Manager) v0.4.3 이상이 지원합니다. 런처가 지원하지 않으면 아무 동작도 하지 않습니다.
* **업데이트 확인 및 원클릭 관리**
  * **SpireAdvisor 모델 (`.pt`)**: [YuuLuo/spirenet](https://github.com/YuuLuo/spirenet/releases) 릴리스 다운로드·업데이트 확인 및 `[버전 선택]`
    * **`모델 가져오기`**: 직접 받은 `.pt`(예: Dread 체크포인트)를 앱 전용 모델 폴더로 복사 (동일 종류/직업 충돌 시 `교체 / 유지 / 취소` 선택)
    * **`모델 관리`**: 설치된 모델 목록 확인, 개별 삭제 및 `기본 모델 다시 받기` 지원 (모델 업데이트 시 직접 추가한 모델은 보존)
  * **SpireAdvisor 리소스**: [YuuLuo/spire-advisor](https://github.com/YuuLuo/spire-advisor/releases) 릴리스 태그 기준으로 서버 코드(`server/`, `vocab/`) 설치·업데이트 및 `[버전 선택]`
    * **`모드 내보내기`**: 현재 리소스 버전에 맞는 `SpireAdvisor-*.zip` 모드를 스마트폰 `Download` 폴더로 저장
  * **앱 업데이트 확인**: 상단 **`앱 업데이트 확인`** 버튼으로 새 버전 알림 및 앱 내 업데이트 지원
* **STS2 런처 바로 실행 및 관리**: [Sts2MobileLauncher](https://github.com/ModinMobileSTS/Sts2MobileLauncher), [StS2 Launcher Mod Manager](https://github.com/iunius612/StS2-Launcher_Mod_Manager) 원클릭 실행
  * **`런처 관리`**: 런처가 2개 이상 설치된 경우 기본 런처를 선택·변경할 수 있으며, 기기에 설치된 다른 앱을 검색해 직접 런처 목록에 추가·삭제할 수 있습니다.

---

## 사용 방법

1. [Releases](../../releases) 페이지에서 최신 `SpireAdvisor-Companion-*.apk`를 다운로드해 설치합니다.
   * *사이드로딩 오픈소스 앱이며, 앱 내부 폴더(`filesDir`)에서 Python 바이너리를 실행하기 위해 `targetSdk = 28`을 사용하므로 설치 시 **'출처를 알 수 없는 앱 허용'** 또는 Play Protect 확인 안내가 뜰 수 있습니다.*
2. 앱을 처음 실행하면 상단 알림 권한 팝업이 뜨며(**허용** 권장), 백그라운드에서 Python + PyTorch 런타임을 자동으로 내려받아 준비합니다. (`런타임 준비됨` 표시)
3. **SpireAdvisor 모델** 카드에서 **`최신 모델 받기`**를 눌러 AI 모델을 받습니다.
4. **SpireAdvisor 리소스** 카드에서 **`최신 서버 받기`**를 누릅니다.
   * 런처에 모드를 새로 추가해야 한다면 **`모드 내보내기`**를 눌러 `Download` 폴더에 저장된 `SpireAdvisor-*.zip`을 런처의 모드 관리에 추가해 주세요.
5. 런타임 · 모델 · 서버 리소스가 **모두 준비되면** **`[AI 서버 켜기]`** 버튼이 파란색으로 활성화됩니다. (외부 런처에서 이미 모드를 설치했다면 모드 내보내기 없이 바로 서버를 켤 수 있습니다.)
6. **`[AI 서버 켜기]`** ➔ **`[STS2 런처 실행]`**을 누르면 게임 내에서 실시간 AI 추천이 작동합니다. (첫 서버 시작 시 배터리 최적화 예외 안내가 1회 표시됩니다.)

---

## 메모리 사용량과 주의 사항

램 12GB 기기(Galaxy Z Fold7, Android 17), 게임 v0.115.0, 모드 13개 구성에서 측정한 값입니다.

| 항목 | 메모리 |
|------|--------|
| 이 앱 본체 | 약 30~100MB |
| AI 서버 (Python + PyTorch, 모델 1개 로드) | 약 280~350MB |
| 게임 (런 진행 중) | 약 6~6.8GB |

* **AI 서버는 게임 도중 메모리 부족으로 꺼질 수 있습니다.** 서버 자체는 가볍지만 게임이 메모리를 한계까지 쓰면, 안드로이드는 화면에 떠 있는 게임보다 포그라운드 서비스인 이 앱을 먼저 종료합니다. 위 구성에서 하루에 3회(런 진입 직후) 발생했습니다.
* 앱이 통째로 종료되면 알림창의 **`AI 서버 실행 중`** 표시가 그대로 남을 수 있습니다(종료된 앱은 알림을 고칠 수 없음). 게임 안에서 추천이 멈췄다면 서버가 꺼진 것입니다. 원본 모드는 이때 HUD 에 `No .pt model weights found` 를 표시하는데, 모델이 사라진 것이 아니라 서버에 연결되지 않는다는 뜻입니다.
* 다시 켤 때: 런 도중 이 앱으로 전환하면 이번에는 뒤로 간 게임이 종료될 수 있습니다. **게임을 저장 후 종료 → AI 서버 켜기 → 게임 시작** 순서를 권장합니다.
* 램이 적은 기기에서는 다른 앱을 닫고 모드 수를 줄이는 것을 권장합니다.

---

## 직접 빌드하기 (Build from Source)

```bash
# 1. 공식 Termux ARM64 패키지 및 PyPI 의존성으로 py_runtime.tgz 조립
#    (PY_RUNTIME_OUT 미지정 시 app/src/main/assets/py_runtime.tgz 로 내장 빌드)
PY_RUNTIME_OUT=dist/py_runtime.tgz python3 scripts/build_runtime.py

# 2. Release APK 빌드
./gradlew assembleRelease
```

---

## 크레딧 (Open Source Credits)

* [YuuLuo/spire-advisor](https://github.com/YuuLuo/spire-advisor) — SpireAdvisor Mod & Inference Server
* [YuuLuo/spirenet](https://github.com/YuuLuo/spirenet) — SpireNet Reinforcement Learning Checkpoints
* [ModinMobileSTS/Sts2MobileLauncher](https://github.com/ModinMobileSTS/Sts2MobileLauncher) — Slay the Spire 2 Android Launcher
* [iunius612/StS2-Launcher_Mod_Manager](https://github.com/iunius612/StS2-Launcher_Mod_Manager) — StS2 Launcher Mod Manager & Companion Integration
* [Termux](https://termux.dev) — ARM64 Bionic Python & PyTorch Packages
* [THIRD_PARTY_LICENSES.md](THIRD_PARTY_LICENSES.md) — 오픈소스 라이선스 및 고지 전문 (Open Source Notices)
