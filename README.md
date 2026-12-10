# SpireAdvisor 도우미 (SpireAdvisor Companion for Android)

안드로이드 기기에서 **Termux 설치나 터미널 명령어 입력 없이**, 클릭만으로 *Slay the Spire 2*의 [SpireAdvisor](https://github.com/YuuLuo/spire-advisor) 로컬 AI 추론 서버(`127.0.0.1:47800`), AI 모델(`.pt`), 모드(`.zip`)를 관리할 수 있는 오픈소스 컴패니언 앱입니다.

> **100% 오픈소스 & 투명한 빌드**
> 이 저장소에는 미리 컴파일된 바이너리(`.tgz` / `.apk`)나 개인 서명 키가 포함되지 않습니다.
> 릴리스에 배포되는 모든 APK는 **GitHub Actions**가 순수 소스코드와 공식 업스트림 저장소([Termux](https://packages.termux.dev), [PyPI](https://pypi.org), [YuuLuo/spire-advisor](https://github.com/YuuLuo/spire-advisor))로부터 직접 조립하여 빌드합니다.

---

## 주요 기능

* **Termux 불필요 (완전 내장 런타임)**
  * ARM64 안드로이드용 Python 3.14 + NumPy + PyTorch 런타임을 내장하여 별도 터미널 세팅 없이 앱 하나로 실행됩니다.
* **원터치 AI 서버 제어 (`ForegroundService`)**
  * 버튼 하나로 `127.0.0.1:47800` AI 추론 서버를 백그라운드에 띄우고 상단바 알림으로 상태를 유지합니다.
  * 실시간 서버 로그 뷰어를 통해 동작 상태를 바로 확인할 수 있습니다.
* **업데이트 확인 및 원클릭 다운로드**
  * **AI 모델 (`.pt`)**: [YuuLuo/spirenet](https://github.com/YuuLuo/spirenet/releases) 최신 릴리스 체크 및 자동 다운로드/압축 해제
  * **모드 (`.zip`)**: [YuuLuo/spire-advisor](https://github.com/YuuLuo/spire-advisor/releases) 최신 모드 파일을 스마트폰 `Download` 폴더로 저장
  * **서버 리소스**: `server/` 및 `vocab/` 최신 커밋 체크 및 반영
* **STS2 런처 바로 실행**: [Sts2MobileLauncher](https://github.com/ModinMobileSTS/Sts2MobileLauncher) (또는 DroidDeck) 원클릭 실행

---

## 사용 방법

1. [Releases](../../releases) 페이지에서 최신 `SpireAdvisor-Companion-*.apk`를 다운로드해 설치합니다.
2. 앱 실행 후 **AI 모델 (.pt) 관리** 카드에서 `업데이트 여부 확인` ➔ `모델 다운로드`를 눌러 AI 모델을 받습니다.
3. **SpireAdvisor 모드 & 서버 리소스** 카드에서 `모드 업데이트 확인` ➔ `모드 받기`를 눌러 `Download/` 폴더에 모드 `.zip`을 받고, `Sts2MobileLauncher`의 MOD 관리에 추가합니다.
4. **`[AI 서버 켜기]`** ➔ **`[STS2 런처 실행]`**을 누르면 게임 내에서 실시간 AI 추천이 작동합니다.

---

## 직접 빌드하기 (Reproducible Build)

```bash
# 1. 공식 Termux ARM64 패키지, PyPI 의존성, SpireAdvisor 서버/단어장 조립
python3 scripts/build_runtime.py

# 2. Release APK 빌드
./gradlew assembleRelease
```

---

## 크레딧 (Open Source Credits)

* [YuuLuo/spire-advisor](https://github.com/YuuLuo/spire-advisor) — SpireAdvisor Mod & Inference Server
* [YuuLuo/spirenet](https://github.com/YuuLuo/spirenet) — SpireNet Reinforcement Learning Checkpoints
* [ModinMobileSTS/Sts2MobileLauncher](https://github.com/ModinMobileSTS/Sts2MobileLauncher) — Slay the Spire 2 Android Launcher
* [Termux](https://termux.dev) — ARM64 Bionic Python & PyTorch Packages
* [THIRD_PARTY_LICENSES.md](THIRD_PARTY_LICENSES.md) — 오픈소스 라이선스 및 고지 전문 (Open Source Notices)
