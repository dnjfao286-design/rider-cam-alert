# 📷 라이더 단속카메라 알림 (rider-cam-alert) — MVP v0.1.0

배달 라이더용 **후면·전체 단속카메라 음성 알림** 안드로이드 앱(순수 Kotlin, AndroidX 없음).
플레이스토어 등록 없이 GitHub Actions에서 APK를 만들어 바로 설치합니다.

## 다운로드 (최신 APK)
- GitHub Release: `https://github.com/dnjfao286-design/rider-cam-alert/releases/latest/download/rider-cam-alert-debug.apk`
- Actions 빌드 Artifact: `Build APK` 워크플로 실행 결과의 `rider-cam-alert-debug-apk`

## 폰 설치 3단계
1. APK 다운로드 → **출처를 알 수 없는 앱 설치 허용** (파일 앱/브라우저에 "이 출처 허용")
2. 앱 실행 → **위치 "항상 허용"** + 알림 허용 (앱 안의 `📍 위치·알림 권한 허용` 버튼)
3. **배터리 제한 해제** (앱 안의 `🔋 배터리 제한 해제` 버튼 → "제한 없음")

## 기능
- **백그라운드 GPS + 한국어 TTS (Foreground Service, `foregroundServiceType=location`)**
  - 배민/쿠팡/티맵 등 다른 앱을 켜 두고 화면을 내려놔도 동작
  - 상단바 고정 알림에 **⏸ 일시중지 / ▶ 재개 / ■ 종료** 버튼
  - 안내 멘트 예: `전방 200미터 후면 단속 카메라입니다.` / `전방 200미터 신호 과속 단속 카메라입니다.` / `전방 200미터 과속 단속 카메라입니다. 제한속도 50킬로미터입니다.`
- **정차 중 중복 알림 방지**: 시속 10km 미만(정차/저속)에는 안내하지 않음. 알림한 카메라(+60m 이내 같은 교차로 카메라)는 "알림됨" 처리하고, 알림 거리+80m 밖으로 벗어나면 다시 알림 가능. 같은 카메라 최소 재알림 간격 15초.
- **진행 방향(heading)**: 달리는 중 GPS bearing이 카메라 쪽과 맞을 때만(±100°) 안내하고, heading이 없으면 거리 기반으로 판단.
- **알림 대상 ON/OFF**: `후면 단속 카메라`(기본 ON) / `신호·과속 일반 카메라`(기본 ON)
- **알림 거리**: 150m / 200m / 300m (기본 200m)
- **음성 볼륨**: 0~100% (TTS 발화별 볼륨, 시스템 음악 볼륨은 안 건드림) + **🔊 테스트 알림** 버튼
- **주변 카메라 지도**: WebView + Leaflet/OSM. 내 위치 반경 4km, 후면=빨강 / 일반=파랑 핀, 탭하면 이름·종류·제한속도 팝업

## 내장 카메라 데이터
- 출처: 공공데이터포털 **전국무인교통단속카메라표준데이터** (data.go.kr 데이터셋 `15028200`, 수정일 2026-12-09, 소관 경찰청·지자체, 이용허락범위 제한 없음)
- 원본 44,933행 중 **불법주정차 단속 카메라 11,567행을 제외한 33,366대**를 `app/src/main/assets/cameras.tsv`에 내장 (오프라인 동작)
  - 과속 12,232 · 신호 19,048 · 신호+과속 342 · 구간단속 1,181 · 통행위반 116 · 기타 447
  - **후면 표기 88대**: 공공데이터에는 촬영 방향(전면/후면) 항목이 없어, 설치장소/주소에 `후면`이라고 적힌 카메라만 "후면"으로 분류. 나머지 33,278대는 "일반"으로 분류.
- TSV 형식: `위도,경도,종류,제한속도,후면(0/1),이름` (종류 1 과속 · 2 신호 · 3 신호+과속 · 4 통행위반 · 5 구간 · 6 기타)

## 빌드
- GitHub Actions `.github/workflows/build-apk.yml` — JDK 17 + Gradle 8.9 + AGP 8.7.2 + Kotlin 2.0.21, `gradle assembleDebug`
- 결과: Artifact `rider-cam-alert-debug-apk` + Release `v0.1.0` 자산 `rider-cam-alert-debug.apk`
- 로컬 빌드: `gradle assembleDebug` → `app/build/outputs/apk/debug/app-debug.apk`

## 구조
- `MainActivity.kt` — 설정 화면(스위치·거리·볼륨·테스트·권한·배터리)
- `AlertService.kt` — Foreground Service(GPS + TTS + 상단바 일시중지/종료)
- `AlertEngine.kt` — 알림 판정(거리·방향·정차 필터·쿨다운·군집) + 멘트
- `CameraStore.kt` — 내장 TSV 로드 + 0.01° 그리드 인덱스
- `MapActivity.kt` + `assets/map.html` — Leaflet 지도
