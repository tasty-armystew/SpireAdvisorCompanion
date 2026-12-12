### 주요 변경 사항
* **게임 중 AI 서버 메모리 종료 완화 (PR #3 반영)**
  * 지원 런처(`StS2 Launcher Mod Manager` v0.4.3+)가 게임 실행 중 연결해 AI 서버 프로세스 우선순위를 높여주는 `PriorityAnchorService` 추가 (`BIND_HELPER` 계약)
  * 기존 다른 런처 사용 시에도 별도 영향 없이 기존과 동일하게 동작
  * 메모리 부족 등으로 앱이 강제 종료된 뒤 재실행 시 남아있던 상시 알림 자동 정리
* **문서 보강**:
  * `README.md`에 기기 메모리 사용량 참고표 및 서버 강제 종료 시 증상(`No .pt model weights found`)·재시작 순서 안내 추가
