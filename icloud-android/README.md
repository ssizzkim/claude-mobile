# iCloud 파일 (Android)

안드로이드 폰에서 iCloud Drive 파일을 열고, 내려받고, 올릴 수 있는 앱입니다.

## 동작 방식

Apple은 안드로이드용 iCloud Drive 공식 API/SDK를 제공하지 않습니다.
그래서 이 앱은 Apple이 직접 운영하는 웹 앱 `https://www.icloud.com/iclouddrive/`를
앱 안에서 띄우고, 일반 WebView로는 안 되는 기능을 안드로이드 기능으로 채워 넣었습니다.

| 기능 | 처리 방식 |
| --- | --- |
| 로그인 / 2단계 인증 | Apple 로그인 페이지에서 직접 입력. 앱은 비밀번호를 보거나 저장하지 않음 |
| 로그인 유지 | 쿠키를 기기에 저장 → 다음 실행 때 바로 열림 |
| 파일 다운로드 | 안드로이드 `다운로드` 폴더에 저장, 끝나면 **열기** 버튼. 한글 파일명 유지. 큰 파일도 조각으로 나눠 저장 |
| 파일 업로드 | iCloud 업로드 버튼 → 안드로이드 파일 선택창 (여러 개 선택 가능) |
| 다른 앱에서 올리기 | 갤러리·파일 앱에서 **공유 → iCloud 파일** → 올릴 폴더에서 업로드 버튼을 누르면 선택창 없이 바로 올라감 |
| 미리보기 | 사진, PDF 등은 iCloud 웹의 미리보기 그대로. 동영상은 전체 화면 재생 지원 |
| 연결 끊김 | 오류 화면과 **다시 시도** 버튼 |
| 뒤로가기 | 폴더 단위로 뒤로 이동 |

오른쪽 위 메뉴: iCloud Drive 홈 · 새로고침 · 데스크톱 화면으로 보기 · 받은 파일 열기 · 로그아웃

Apple 도메인(icloud.com, apple.com 등) 밖의 링크는 기본 브라우저로 열립니다.
다운로드를 넘겨받는 앱 내부 통로는 icloud.com 페이지에서만 쓸 수 있게 제한되어 있습니다.

## 설치 (APK 받기)

폰 브라우저에서 아래 주소를 열면 바로 받아집니다 (로그인 필요 없음):

**https://github.com/ssizzkim/claude-mobile/releases/latest/download/iCloud-files.apk**

받은 파일을 열어 설치합니다 (처음이면 "출처를 알 수 없는 앱 설치" 허용 필요).
새 버전이 빌드되면 같은 주소로 최신 APK 가 올라옵니다.

안드로이드 10 이상에서 동작합니다.

## 직접 빌드

Android SDK가 설치된 PC에서:

```bash
cd icloud-android
./gradlew assembleRelease
```

결과: `app/build/outputs/apk/release/app-release.apk`
(개인 사이드로드용이라 디버그 키로 서명됩니다. Play 스토어 배포용이 아님)

## 한계

- iCloud 웹이 지원하는 것만 됩니다 (iCloud Drive 웹에 있는 기능 = 이 앱의 기능).
- 웹 앱이 브라우저 메모리 안에서 만들어 주는 파일(blob)은 웹 페이지 쪽 메모리 한도의 영향을 받습니다.
- Apple이 iCloud 웹을 바꾸면 일부 동작이 달라질 수 있습니다.
