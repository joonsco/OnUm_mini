# OnUm mini

iPhone과 Android에서 로컬 음원을 가져와 재생하는 음악 플레이어입니다. **현재 버전은 0.1.5**이며 두 플랫폼의 빌드 번호는 **6**입니다.

## 앱 언어

영어, 한국어, 일본어, 프랑스어를 지원합니다. iOS와 Android는 시스템의 언어 설정을 사용하며, 기기가 앱별 언어 설정을 지원하면 OnUm mini의 언어를 따로 지정할 수 있습니다.

## 개인정보 처리방침

- [iOS 개인정보 처리방침](https://joonsco.github.io/OnUm_mini/privacy-ios/)
- [Android 개인정보 처리방침](https://joonsco.github.io/OnUm_mini/privacy/)

Android 앱에서는 **Music options → Privacy Policy**에서도 확인할 수 있습니다.

## 홈 화면

**Recently Played** 옆 메뉴에서 커버 크기를 선택할 수 있습니다. 아래는 Android 에뮬레이터의 실제 화면입니다.

| 2 × 2 | 3 × 3 | 4 × 4 |
| --- | --- | --- |
| <img src="docs/screenshots/0.1.3/android-grid-2.png" alt="OnUm mini 최근 재생 2열" width="200"> | <img src="docs/screenshots/0.1.3/android-grid-3.png" alt="OnUm mini 최근 재생 3열" width="200"> | <img src="docs/screenshots/0.1.3/android-grid-4.png" alt="OnUm mini 최근 재생 4열" width="200"> |

## iPhone

- iOS 17 이상이 필요합니다. Xcode에서 `ios/OnUmMini.xcodeproj`를 열고 iPhone 시뮬레이터를 선택한 뒤 **Run**을 누릅니다.
- **Add music** 또는 **Music options → Add music from Files**에서 음원을 선택합니다. 시뮬레이터에서는 **Music options → Add test audio**로 동봉된 WAV를 가져올 수 있습니다.

## Android

- Android 8.0 이상이 필요합니다. Android Studio에서 `android/` 폴더를 열고 실행합니다. 명령줄 빌드에는 JDK 17 이상과 Android SDK 36이 필요합니다.

  ```bash
  cd android
  ./gradlew :app:assembleDebug
  ```

- APK는 `android/app/build/outputs/apk/debug/app-debug.apk`에 생성됩니다. **Music options → Add music from Files**에서 음원을 가져오며, 디버그 빌드에는 **Add test audio**가 있습니다.

## 즐겨찾기, 재생목록, 클라우드 가져오기

- 전체 재생 화면의 하트로 즐겨찾기를 추가하거나 제거합니다. 홈의 **Favorites**와 **Recently Played**에서 다시 재생할 수 있습니다.
- **Lists → New Playlist**에서 이름과 곡을 선택합니다. 목록 옆 **…** 메뉴에서 이름이나 포함된 곡을 수정하고 목록을 삭제할 수 있습니다.
- **Music options → Add music from Files or Cloud**에서 시스템 파일 선택기를 엽니다. iPhone은 파일 앱의 둘러보기에서 iCloud Drive와 활성화된 Google Drive·Dropbox 위치를 사용합니다. Android는 설치된 파일 제공자를 선택하거나 제공자 앱에서 음원 파일을 **공유 → OnUm mini**로 보냅니다. Android에서 iCloud Drive 파일은 웹에서 다운로드한 뒤 가져올 수 있습니다.
- 재생 중에는 미니 플레이어와 전체 재생 화면에서 앨범 커버가 회전합니다. 커버 이미지가 없는 곡은 바이닐이 회전합니다.
- Android의 **EQ** 탭에서 이퀄라이저를 켜고 주파수 대역별 게인을 조절하거나 초기화할 수 있습니다. 10개 대역을 각각 −12 dB부터 +12 dB까지 조절할 수 있습니다. 각 대역의 **…** 메뉴에서 중심 주파수와 Q(대역폭)를 바꿀 수 있습니다.
- 블루투스 출력 기기는 휴대전화에서 연결하고 시스템의 미디어 출력 메뉴에서 선택합니다.

[Android EQ 화면](docs/screenshots/playback/android-equalizer.png) · [Android 재생목록 펼치기 화면](docs/screenshots/playback/android-expanded-playlist.png)

## 변경 이력과 라이선스

[0.1.5 테스트 빌드 기록](docs/releases/0.1.5.md) · [0.1.4 릴리스 기록](docs/releases/0.1.4.md) · [0.1.3 릴리스 기록](docs/releases/0.1.3.md) · [0.1.2 릴리스 기록](docs/releases/0.1.2.md) · [0.1.1 릴리스 기록](docs/releases/0.1.1.md)

- 코드와 빌드 변경은 [CHANGELOG.md](CHANGELOG.md)에 기록합니다. 버전 관리 방식은 [AGENTS.md](AGENTS.md)에 있습니다.
- iOS는 [MIT 라이선스](LICENSE)를 따릅니다. [iPhone 고지](ios/NOTICE-OnUm.txt)
- Equalizer314 코드를 포함하는 Android 앱은 [GPL-3.0-only](android/LICENSE.md)로 배포합니다. [Android 오픈소스 고지](android/app/src/main/assets/licenses/THIRD-PARTY-NOTICES.txt)
