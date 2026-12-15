# QS Grid

One UI 9 태블릿 퀵패널 6열 복원 + 퀵패널 함께 보기 첫 화면 타일 수 지정 LSPosed 모듈.

- 스코프: `com.android.systemui`
- 최신 libxposed API 101 모듈이에요 (`META-INF/xposed/`). 예전 Xposed API를 쓰지 않아 LSPosed에 legacy 경고가 뜨지 않아요. API 101을 지원하는 LSPosed가 필요해요.
- 설정은 LSPosed 원격 설정으로 SystemUI에 전달돼요. LSPosed에서 모듈을 켜 둬야 설정이 전달돼요.
- 기본값: 6열 / 첫 화면 8개
- 삼성 전용 리소스·메서드 이름은 디버그 로그(`adb logcat -s QSGrid`)로 찾아 설정 앱에 추가
- 설정은 바꾸는 즉시 저장되고 SystemUI가 바로 다시 읽어요. 고급의 리소스·메서드 덮어쓰기만 SystemUI 재시작이 필요해요.
- 설정 화면: 안드로이드 표준 설정 UI(AndroidX Preference, Material 3, 다이내믹 컬러)
- 언어: 영어, 한국어, 일본어, 중국어(간체·번체)
- 폰과 태블릿에서 설정 항목이 달라요. 폰은 애니메이션과 "한 번 내렸을 때 타일 8개" 스위치(끄면 순정 6개)만, 태블릿은 열 수·첫 화면 타일 수·패널 폭·재배치·Now Bar 같은 태블릿 전용 옵션까지 보여요. 기준은 훅과 같은 `smallestScreenWidthDp >= 600`이에요.

Author: ssch71

## 퀵패널 애니메이션

설정 → **퀵패널 애니메이션**에서 프리셋을 고르거나 세부 값을 직접 조절해요.

- 프리셋: 기본(순정) / 클래식(튕김 없는 표준 곡선) / 빠름(약 60%) / 부드러움(조금 길게, 천천히 멈춤) / 커스텀
- 커스텀 세부 조절: 펼치기·접기·확장 전환마다 길이(25~300%)와 곡선(순정, 표준, 감속, 강한 감속, 부드럽게, 튕김, 일정한 속도, 베지어 직접 입력), 팝오버 튕김(강도·감쇠·시작 크기·내려오는 거리)
- 바꾸면 다음 동작부터 바로 적용 (저장 버튼 없음)

훅 지점 (삼성 SystemUI 디컴파일 기준):

| 구간 | 대상 |
| --- | --- |
| 펼치기 / 접기 | `com.android.wm.shell.animation.FlingAnimationUtils#apply` (호출자 `NotificationPanelViewController`) |
| 확장 전환 | 같은 `apply` (호출자 `QuickSettingsControllerImpl`) + `PanelPopOverManager#transitionBlurAnim` 안에서 시작하는 애니메이터 |
| 팝오버 튕김 | `PanelPopOverManager#setBlurArea` |

`adb logcat -s QSGrid`에서 `anim fling hook`, `anim transition hook` 개수가 0이면 One UI 버전에서 이름이 바뀐 것이고, 디버그 로그를 켜면 바뀐 길이가 `anim open: 350ms -> 210ms`처럼 찍혀요.

## 세로 화면 Now Bar 왼쪽 정렬

순정은 태블릿 가로에서만 Now Bar 카드를 왼쪽에 열고, 세로에선 가운데에 열어요. 설정 → **세로 화면에서 Now Bar 왼쪽 정렬**(기본 켬)을 켜면 세로에서도 가로와 같은 왼쪽 여백으로 열어요.

- 훅: `com.android.systemui.statusbar.phone.ongoingactivity.OngoingCardController`에서 `PointF`를 돌려주는 메서드. 가운데 위치일 때만 x를 `ongoing_activity_card_tablet_landscape_left_margin`으로 바꿔요.
- `adb logcat -s QSGrid`의 `now bar hook: N`이 0이면 이 버전에서 클래스나 메서드가 달라진 거예요.
