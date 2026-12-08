# 스마트 문서 뷰어 (smart-document-viewer)

인터넷 없이 휴대폰 안에서만 문서를 여는 안드로이드 뷰어 앱입니다.

| 형식 | 표시 방식 |
|---|---|
| PDF | 원본 그대로 (pdf.js) · 한글 글꼴 맵 내장 |
| HWP · HWPX (한글) | 쪽 모양 그대로 (rhwp, Rust+WebAssembly) · 표·그림·머리말/꼬리말·다단 |
| PPTX | 슬라이드 모양 그대로 (도형·이미지·표·차트) · 슬라이드쇼 |
| DOCX | 페이지 모양 그대로 (표·이미지·머리글/바닥글) |
| XLSX · XLS · CSV · ODS | 표 + 시트 탭 · 병합 셀 · 한글 XLS(cp949) |
| DOC · PPT (예전 형식) | 글자만 추출해서 표시 |
| TXT | UTF-8 / EUC-KR 자동 인식 |

## 기능
- **화면 테마**: 자동 / 밝게 / 어둡게, ⋯ 메뉴의 「문서도 어둡게 보기」
- **소리 내어 읽기**: 휴대폰 한국어 음성(오프라인), 읽는 문장 형광펜, 문장 길게 눌러 거기부터, 파일별 이어 읽기, 속도 0.8–2.0×
- **화면 끄고 듣기**: 전원 버튼으로 꺼도 계속 읽기, 잠금화면·알림 버튼, 검은 화면 듣기 모드, 끄기 예약(15/30/60분)
- **검토 의견**: 문서 위에 네모를 그려 글이나 받아쓰기(말하면 글자로)로 의견 달기, 번호 표시, 의견 목록
  - 「내보내기」→ `문서이름_검토의견.txt`. 각 의견에 쪽, 위치(%), 그 영역의 원문을 적어서
    사람도, AI(LLM)도 문서와 함께 보면 어디에 대한 의견인지 알 수 있음
  - 같은 앱에서 이 txt를 열면 의견을 가져와 같은 문서(내용 지문 SHA-256 기준, 이름이 달라도 됨)의 같은 위치에 표시

## 설치 / 업데이트
1. 휴대폰에서 **Releases → latest** 페이지를 열고 `smart-document-viewer-1.0.N.apk`를 누릅니다.
2. 처음 한 번만 「출처를 알 수 없는 앱 설치」를 허용합니다.
3. 새 버전도 같은 방법으로 설치하면 지우지 않고 업데이트됩니다 (서명 키 고정, versionCode 자동 증가).

> v0.4 이하에서 올라올 때는 서명 키가 달라서 **한 번만** 기존 앱을 지우고 설치해야 합니다.

## 구조
- `MainActivity.java` – 파일 받기(열기/공유/연결 프로그램), 최근 문서, 홈·뒤로가기, 취소.
  파일을 앱 전용 캐시로 복사한 뒤 WebView 안의 렌더링 엔진에 넘깁니다.
  앱에는 **INTERNET 권한이 없고**, WebView의 외부 요청은 모두 차단됩니다.
- `assets/viewer/` – 오프라인 렌더링 엔진 (index.html · viewer.js · viewer.css)
  - `lib/pdfjs` pdf.js 3.11.174 (Apache-2.0)
  - `lib/pptx-preview.umd.js` pptx-preview 1.0.7 (ISC)
  - `lib/docx-preview.min.js` docx-preview 0.3.6 + `lib/jszip.min.js` 3.10.1 (Apache-2.0 / MIT)
  - `lib/rhwp` @rhwp/core 0.9.2 (MIT) – HWP 5.0 / HWPX / HWP 3 파서·렌더러
  - `lib/xlsx.full.min.js` SheetJS CE 0.18.5 (Apache-2.0) – XLS/XLSX/CSV, DOC·PPT용 OLE 읽기
  - `reader.js` 소리 내어 읽기 · `notes.js` 검토 의견
- `ReadAloudService.java` – 화면이 꺼져도 읽기를 이어가는 미디어 알림 서비스
- 확대/축소는 엔진이 직접 다시 그리기 때문에 크게 키워도 글자가 선명합니다 (두 손가락, 두 번 탭, +/− 버튼).

## 빌드
GitHub Actions(`.github/workflows/build.yml`)가 푸시할 때마다 APK를 만들고 에뮬레이터 테스트를 돌립니다.
`main` 브랜치에 푸시되면 APK가 Releases의 `latest`에 올라갑니다.

### 서명 키
`app/signing/viewer.keystore`(비밀번호 `smartviewer`)가 저장소에 들어 있어 누구나 같은 키로 서명할 수 있습니다.
개인용으로는 문제없지만, 더 안전하게 하려면 비공개 키를 만들어 저장소 Secrets에
`SIGNING_KEYSTORE_BASE64`, `SIGNING_PASSWORD`로 넣으면 그 키가 대신 쓰입니다 (키를 바꾸면 한 번 재설치 필요).
