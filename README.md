# claude-mobile

Static apps hosted via GitHub Pages. Each subfolder is an independent, self-contained app.

## Apps

- [`kpop-comeback-radar/`](./kpop-comeback-radar) — K-POP Comeback Radar demo. Clean-line, infographic-style dashboard with animated charts. Runs entirely client-side in demo mode (no API keys, no backend, no external network calls). Includes a "전체 데이터 초기화" control that clears all locally stored test data (selected artist, chat history).
- [`mercari-watch/`](./mercari-watch) — 메르카리(일본) 키워드 신착 알림. GitHub Actions가 10분마다 검색해 새 상품을 이메일로 보냅니다 (웹 앱이 아닌 예약 작업).
- [`icloud-android/`](./icloud-android) — 안드로이드에서 iCloud Drive 파일을 열고/받고/올리는 앱. Apple의 iCloud 웹을 앱 안에 띄우고 다운로드·업로드·로그인 유지를 네이티브로 처리합니다. APK는 GitHub Actions에서 빌드됩니다.
