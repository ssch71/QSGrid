# QS Grid

One UI 9 태블릿 퀵패널 6열 복원 + 퀵패널 함께 보기 첫 화면 타일 수 지정 LSPosed 모듈.

- 스코프: `com.android.systemui`
- 지원: One UI 9.0, One UI 8.5 (태블릿 그리드 훅은 버전별로 따로 걸려요. `ro.build.version.oneui`가 80500~89999면 8.5 전용 훅(`Hook85`), 그 외엔 9.0 훅)
  - 8.5에서 되는 것: 열 수, 세로 4열 재패킹 → N열 정리, 타일 크기 조절 최대 폭, 함께 보기 타일 수, 패널 폭, Now Bar, 애니메이션
  - 8.5에서 안 거는 것: 9.0 전용 미디어 보정(End 핸들, 접힘, 대기 화면)과 넓은 라벨 보정
- 최신 libxposed API 101 모듈이에요 (`META-INF/xposed/`). 예전 Xposed API를 쓰지 않아 LSPosed에 legacy 경고가 뜨지 않아요. API 101을 지원하는 LSPosed가 필요해요.
- 설정은 LSPosed 원격 설정으로 SystemUI에 전달돼요. LSPosed에서 모듈을 켜 둬야 설정이 전달돼요.
- 기본값: 6열 / 첫 화면 8개
- 삼성 전용 리소스·메서드 이름은 디버그 로그(`adb logcat -s QSGrid`)로 찾아 설정 앱에 추가
- 설정은 바꾸는 즉시 저장되고 SystemUI가 바로 다시 읽어요. 고급의 리소스·메서드 덮어쓰기만 SystemUI 재시작이 필요해요.
- 설정 화면: 안드로이드 표준 설정 UI(AndroidX Preference, Material 3, 다이내믹 컬러)
- 언어: 영어, 한국어, 일본어, 중국어(간체·번체)
- 폰과 태블릿에서 설정 항목이 달라요. 폰은 애니메이션과 "한 번 내렸을 때 타일 8개" 스위치(끄면 순정 6개)만, 태블릿은 열 수·첫 화면 타일 수·패널 폭·재배치·Now Bar 같은 태블릿 전용 옵션까지 보여요. 기준은 훅과 같은 `smallestScreenWidthDp >= 600`이에요.

Author: ssch71

릴리스 APK는 [Releases](../../releases)에 있어요. 태그(`v*`)를 푸시하면 GitHub Actions가 릴리스 키로 서명해 릴리스를 만들어요.

## 퀵패널 애니메이션

설정 → **퀵패널 애니메이션**에서 프리셋을 고르거나 세부 값을 직접 조절해요.

- 프리셋: 기본(순정) / 클래식(표준 곡선, 약 115%) / 빠름(약 50%, 끝에서 바로 멈춤) / 부드러움(약 165~175%, 미끄러지듯 멈춤) / 커스텀
- 커스텀 세부 조절: 펼치기·접기·확장 전환·알림↔퀵패널 좌우 전환마다 길이(25~300%)와 곡선(순정, 표준, 감속, 강한 감속, 부드럽게, 튕김, 일정한 속도, 베지어 직접 입력), 팝오버 튕김(강도·감쇠·시작 크기·내려오는 거리)
- 커스텀 값 초기화 버튼: 모든 값을 순정(100%, 순정 곡선, 튕김 끔)으로 되돌림
- 팝오버 튕김은 태블릿에서만 작동해요. 폰에서는 숨기고 숨겨졌다는 안내를 보여줘요.
- 바꾸면 다음 동작부터 바로 적용 (저장 버튼 없음)

손을 떼며 던지는 플링은 손 속도에 맞춰 짧게(빠르게 던지면 100ms 안팎) 잡혀서, 길이에 배율만 곱하면 차이가 거의 안 느껴지고 곡선을 통째로 바꾸면 손 뗀 순간 속도가 튀어 어색해요. 그래서 플링은 이렇게 바꿔요.

- 길이: 배율을 곱하고, 배율이 100%보다 크면 최소 240ms×배율, 작으면 최대 360ms×배율로 맞춰요.
- 곡선: 원래 곡선의 시작 기울기(손 뗀 순간 속도)를 새 길이에 맞춰 그대로 이어 붙이고, 끝 모양만 고른 곡선을 따라요.

훅 지점 (삼성 SystemUI 디컴파일 기준):

| 구간 | 대상 |
| --- | --- |
| 펼치기 / 접기 | `com.android.wm.shell.animation.FlingAnimationUtils#apply` (호출자 `NotificationPanelViewController`) |
| 확장 전환 | 같은 `apply` (호출자 `QuickSettingsControllerImpl`) + `PanelPopOverManager#transitionBlurAnim` 안에서 시작하는 애니메이터 |
| 알림 ↔ 퀵패널 좌우 전환 | 같은 `apply` (호출자 `PanelSlideEventHandler#createSlideAnimatorAndRun`) |
| 팝오버 튕김 | `PanelPopOverManager#setBlurArea` |

`adb logcat -s QSGrid`에서 `anim fling hook`, `anim transition hook` 개수가 0이면 One UI 버전에서 이름이 바뀐 것이고, 디버그 로그를 켜면 바뀐 길이가 `anim open: 350ms -> 210ms`처럼 찍혀요.

## 플립 커버 화면 퀵패널 페이지 넘기기

설정 → **커버 화면 퀵패널 페이지 넘기기**(기본 켬, 폰 설정에 있음). 커버 화면에서 타일이 보이는 칸을 넘으면 순정은 위아래로 스크롤하는데, 이걸 좌우로 넘기는 페이지로 바꿔요.

- 좌우로 스와이프하면 보이는 줄 수만큼 한 페이지씩 넘어가요. 위아래로 굴려도 손을 떼면 가장 가까운 페이지에 맞춰 멈춰요.
- 편집할 땐 타일을 끌어서 왼쪽이나 오른쪽 끝에 0.6초 대고 있으면 다음/이전 페이지로 넘어가요. 편집 중엔 타일 끌기와 헷갈리지 않게 빠르게 튕긴 스와이프만 페이지로 받아요.
- 아래쪽 줄 오른쪽에 **편집** 버튼(편집 중엔 **완료**)이 있어요. 누르면 순정 `EditModeViewModelImpl#toggleEditMode`를 불러요. 설정 → **커버 퀵패널 편집 버튼**으로 끌 수 있어요.
- 페이지 점은 아래쪽에 그리고, 디스플레이 컷아웃(플립5 커버 카메라 부분)과 겹치면 겹치지 않는 쪽 가운데로 옮겨요.
- 훅: `QuickSettingTilePanel`에서 `LocalDisplayType == COVER`일 때 그 안의 `rememberScrollState()`와 `LocalView`를 잡고, `AndroidComposeView#dispatchTouchEvent`에서 좌우 스와이프를 받아요. `adb logcat -s QSGrid`에 `cover pager hooks: N`, 커버 퀵패널을 처음 열면 `cover panel view attached`가 찍혀요.

## 세로 화면 Now Bar 왼쪽 정렬

순정은 태블릿 가로에서만 Now Bar 카드를 왼쪽에 열고, 세로에선 가운데에 열어요. 설정 → **세로 화면에서 Now Bar 왼쪽 정렬**(기본 켬)을 켜면 세로에서도 가로와 같은 왼쪽 여백으로 열어요.

- 훅: `com.android.systemui.statusbar.phone.ongoingactivity.OngoingCardController`에서 `PointF`를 돌려주는 메서드. 가운데 위치일 때만 x를 `ongoing_activity_card_tablet_landscape_left_margin`으로 바꿔요.
- `adb logcat -s QSGrid`의 `now bar hook: N`이 0이면 이 버전에서 클래스나 메서드가 달라진 거예요.
