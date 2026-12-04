# OnUm mini

iPhone과 Android에서 로컬 음원을 가져와 재생하는 음악 플레이어입니다. **현재 버전은 0.1.2**이며 두 플랫폼의 빌드 번호는 **3**입니다.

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

## 변경 이력과 라이선스

[0.1.2 릴리스 기록](docs/releases/0.1.2.md) · [0.1.1 릴리스 기록](docs/releases/0.1.1.md)

- 코드와 빌드 변경은 [CHANGELOG.md](CHANGELOG.md)에 기록합니다. 버전 관리 방식은 [AGENTS.md](AGENTS.md)에 있습니다.
- 프로젝트 코드는 [MIT 라이선스](LICENSE)를 따릅니다. [iPhone 고지](ios/NOTICE-OnUm.txt)와 [Android 오픈소스 고지](android/app/src/main/assets/licenses/THIRD-PARTY-NOTICES.txt)를 함께 제공합니다.
