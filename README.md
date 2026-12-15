# QS Grid

One UI 9 태블릿 퀵패널 6열 복원 + 퀵패널 함께 보기 첫 화면 타일 수 지정 LSPosed 모듈.

- 스코프: `com.android.systemui`
- 기본값: 6열 / 첫 화면 8개
- 삼성 전용 리소스·메서드 이름은 디버그 로그(`adb logcat -s QSGrid`)로 찾아 설정 앱에 추가

Author: ssch71

## 퀵패널 애니메이션

설정 → **퀵패널 애니메이션 설정**에서 프리셋을 고르거나 세부 값을 직접 조절해요.

- 프리셋: 기본(순정) / 클래식(튕김 없는 표준 곡선) / 빠름(약 60%) / 부드러움(조금 길게, 천천히 멈춤) / 커스텀
- 커스텀 세부 조절: 펼치기·접기·확장 전환마다 길이(25~300%)와 곡선(순정, 표준, 감속, 강한 감속, 부드럽게, 튕김, 일정한 속도, 베지어 직접 입력), 팝오버 튕김(강도·감쇠·시작 크기·내려오는 거리)
- 저장하면 다음 동작부터 바로 적용 (안 되면 SystemUI 재시작)

훅 지점 (삼성 SystemUI 디컴파일 기준):

| 구간 | 대상 |
| --- | --- |
| 펼치기 / 접기 | `com.android.wm.shell.animation.FlingAnimationUtils#apply` (호출자 `NotificationPanelViewController`) |
| 확장 전환 | 같은 `apply` (호출자 `QuickSettingsControllerImpl`) + `PanelPopOverManager#transitionBlurAnim` 안에서 시작하는 애니메이터 |
| 팝오버 튕김 | `PanelPopOverManager#setBlurArea` |

`adb logcat -s QSGrid`에서 `anim fling hook`, `anim transition hook` 개수가 0이면 One UI 버전에서 이름이 바뀐 것이고, 디버그 로그를 켜면 바뀐 길이가 `anim open: 350ms -> 210ms`처럼 찍혀요.
