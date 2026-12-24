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

## 플립 커버 화면 퀵패널

커버 화면 퀵패널은 메인 퀵패널(Compose)과 달리 View 기반(`com.android.systemui.qp.Subscreen*`)이에요. 폰 설정에 두 스위치가 있어요(둘 다 기본 켬).

- **커버 퀵패널 세로 스크롤**: 순정 `SubscreenPagedTileLayout`은 옆으로 넘기는 페이지인데, 페이지 수를 잘못 세서 넘치는 버튼을 버려요(`distributeTiles: no page available`). 버튼을 한 장에 모두 넣고 내부 화면 퀵패널처럼 위아래로 스크롤해요. 끝까지 굴렸으면 순정 동작(패널 닫기, 좌우로 알림 화면 전환)에 넘겨요.
- **커버 퀵패널 편집 버튼**: 순정엔 커버 퀵패널 편집 화면이 없어요(레이아웃 `subscreen_customize_panel_content`만 남고 클래스는 빠짐). 아래 줄 왼쪽(플립5/6 커버는 오른쪽 아래가 카메라)에 편집 버튼을 넣고, 누르면 내부 화면 편집(One UI 9)과 같은 모양의 편집 화면이 커버에 열려요. 내부 Compose 편집기는 메인 퀵패널과 상태를 같이 써서 커버에 띄울 수 없어 커버 크기로 다시 만들었어요.
  - [초기화] … [완료], "순서를 변경하려면 길게 누르세요."
  - 버튼마다 − 배지(누르면 빼기), 미디어·밝기는 넓은 오브젝트, 길게 눌러 끌면 순서(좌우 끝에 대면 페이지)
  - 내부 화면처럼 한 장에 세로 스크롤, 끄는 중 위/아래 끝에 대면 그쪽으로 스크롤
  - 크기 조절 (줄×칸, 내부 화면처럼): 오른쪽 아래 손잡이를 오른쪽·아래로 끌어요. 일반 버튼 1×1~1×4·2×2~2×4, 미디어 1×2~1×4·2×2~2×4 (2줄이면 순정 커버 알약 대신 내부 화면 플레이어 레이아웃 `oneui_90_sec_media_view`: `MediaType.COVER_QS`의 플레이어 레이아웃을 바꾸고 프레임을 다시 등록), 밝기는 가로 1×2~1×4 또는 아래로 끌면 세로 막대 2×1~4×1. 넓은 버튼은 연한 알약 위에 동그라미 아이콘 + 이름·상태(내부 화면과 같은 모양). 크기는 `Settings.Secure qsgrid_cover_spans`(`spec:칸x줄`)에 저장하고, 배치는 `layoutTileRecords`를 대신해 빈 칸부터 채워요. 세로 밝기는 순정 가로 막대를 -90도 돌려 넣은 거예요.
- **퀵패널 애니메이션 가볍게** (태블릿, 스위치): 팝오버는 폰과 달리 움직이는 동안 `PanelPopOverManager.setBlurArea`가 배경·그림자 뷰 3개에 `setLayoutParams`를 불러 창 전체를 다시 배치하고, `SecQSBlurShadowView.setAlpha`가 그림자 반경을 매번 바꿔 새로 흐리게 그려요. 세 뷰만 직접 배치하고 그림자 반경을 고정해서 프레임당 일을 줄여요. 구조가 다르면 순정 코드로 돌아가요.
- **커버 알림에 음악 플레이어** (스위치): 커버 알림은 `SubscreenNotificationController.shouldFilterOut`에서 미디어 알림을 빼서 플레이어가 안 나와요. 새로 그리지 않고 순정 커버 퀵패널 미디어 프레임(`SecMediaHost`의 `MediaType.COVER_QS`)을 빌려서 알림 목록(`notification_list_recyclerview`) 위 칸에 붙이고, 퀵패널 미디어 칸이 다시 보이면 돌려줘요. 목록 위 여백을 칸만큼 늘려 맨 위 알림과 같이 스크롤돼요.
  - 아래 "⊕ 항목 추가" → 추가할 수 있는 항목 목록, 누르면 끝에 추가하고 그 페이지로
  - 완료: 커버 호스트(`SubscreenQSHostAdapter#changeTilesByUser`)로 저장 후 패널을 다시 그림
- `adb logcat -s QSGrid`: `cover qs hooks: N`, `cover edit button added`, `cover pages A -> B`, `cover editor opened`, `cover tiles saved`, `cover panel refreshed`.

## 알림 배경 통일

설정 → **알림 배경 통일**(기본 켬). 모든 알림 카드를 같은 블러·투명도로 맞춰요.

- 접힌 "알림 더보기"(중요하지 않은 알림 묶음): 순정은 이것만 배경 투명도를 낮춰요(다크 56 / 라이트 102). `ActivatableNotificationView#updateInsignificantAlpha`에 항상 1을 넘겨 사용자 알림 투명도로 맞춰요.
- 앱이 직접 그린 커스텀 알림(예: KT 데이터 사용량): 순정은 `NotificationColorPicker.isCustom`이면 `isBlurBackground`에서 블러를, `isNeedToUpdated`에서 배경 투명도를 빼요. 이 두 곳 안에서만 커스텀이 아닌 것처럼 보이게 해서(글씨색 등 다른 판정은 그대로) 블러·투명도를 맞춰요. 앱이 색을 입힌(colorized) 알림은 그대로 둬요.
- 접힌 묶음 알림: 순정은 뒤에 겹친 카드(둘째 자식)의 배경색만 `clipTopAmount`로 자르고 블러(`BackgroundBlurDrawable`)는 앞 카드 밑까지 깔아서 묶음만 더 밝아요. 접혀 있는 동안 뒤 카드의 블러를 숨기고 아래로 나온 띠만 반투명 색으로 그려요. 펼치는 중, 잠금화면, 헤드업은 순정 그대로예요. 로그: `group card blur hooks: 5`, 묶음이 보이면 `group back card blur hidden`.

## 세로 화면 Now Bar 왼쪽 정렬

순정은 태블릿 가로에서만 Now Bar 카드를 왼쪽에 열고, 세로에선 가운데에 열어요. 설정 → **세로 화면에서 Now Bar 왼쪽 정렬**(기본 켬)을 켜면 세로에서도 가로와 같은 왼쪽 여백으로 열어요.

- 훅: `com.android.systemui.statusbar.phone.ongoingactivity.OngoingCardController`에서 `PointF`를 돌려주는 메서드. 가운데 위치일 때만 x를 `ongoing_activity_card_tablet_landscape_left_margin`으로 바꿔요.
- `adb logcat -s QSGrid`의 `now bar hook: N`이 0이면 이 버전에서 클래스나 메서드가 달라진 거예요.
