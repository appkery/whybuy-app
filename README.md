# 왜샀지

국내 증권사 8곳과 업비트, 빗썸 계좌를 조회하고, 종목과 거래마다 산 이유를 적어두는 데스크탑 앱입니다.
Kotlin Multiplatform과 Compose Multiplatform으로 만들었고, 조회만 하며 주문 기능은 없습니다.

## 설치

[릴리스 페이지](https://github.com/appkery/whybuy-app/releases/latest)에서 컴퓨터에 맞는 파일을 받습니다.

| 컴퓨터 | 받을 파일 |
| --- | --- |
| Windows 10, 11 | `WhyBuy-버전-windows-x64.msi` |
| Mac (Apple Silicon, M1 이후) | `WhyBuy-버전-mac-apple-silicon.dmg` |
| Mac (Intel) | `WhyBuy-버전-mac-intel.dmg` |

아직 코드 서명을 하지 않아 처음 열 때 경고가 뜹니다. 이 저장소에서 받은 파일일 때만 아래처럼 여세요.

- Windows: "Windows의 PC 보호" 창에서 "추가 정보"를 누르고 "실행"을 누릅니다.
- Mac: 앱을 응용 프로그램 폴더로 옮겨 한 번 열고 경고를 닫습니다. 시스템 설정의 "개인정보 보호 및 보안"에서 "그래도 열기"를 누릅니다. 새 버전을 설치하면 키체인 접근을 다시 물을 수 있습니다.

### 새 버전 알림

새 버전이 공개되면 화면 맨 위에 알림이 나옵니다. "다운로드 페이지 열기"를 누르면 브라우저에서 릴리스 페이지가 열리고, 파일을 받아 다시 설치합니다. 자동으로 받거나 설치하지는 않습니다.

- 앱을 켤 때와 켜 둔 동안 6시간마다 GitHub에 가장 새 릴리스를 묻습니다. 계좌, 키, 메모는 보내지 않습니다.
- "나중에"를 누르면 앱을 다시 켤 때까지 그 버전을 알리지 않습니다.
- 확인하지 못하면 아무것도 표시하지 않습니다. 개발 실행은 확인하지 않습니다.

## 준비

1. JDK 21이 필요합니다.
2. 연결할 증권사나 거래소에서 API 사용을 신청하고 키를 발급받습니다.

| 증권사·거래소 | 신청 | 입력하는 것 | 모의투자 |
| --- | --- | --- | --- |
| 키움증권 | [키움 REST API](https://openapi.kiwoom.com) | App Key, Secret Key | 지원 |
| 한국투자증권 | [KIS Developers](https://apiportal.koreainvestment.com) | 계좌번호 10자리(8자리 + 상품 코드 2자리), App Key, App Secret | 지원 |
| LS증권 | [LS OPEN API](https://openapi.ls-sec.co.kr) | App Key, App Secret Key | 지원 |
| DB증권 | [DB증권 Open API](https://openapi.dbsec.co.kr) | 계좌번호, App Key, App Secret | 지원 |
| NH투자증권 | [PLUG](https://www.nhplug.com) | 계좌번호 11자리, App Key, App Secret | 지원 |
| 토스증권 | [토스증권 Open API](https://developers.tossinvest.com) | Client ID, Client Secret | 없음 |
| 메리츠증권 | [메리츠 Open API](https://openapi.imeritz.com) | 계좌번호, App Key, App Secret | 없음 |
| KB증권 | [KB증권 Open API](https://openapi.kbsec.com) | 계좌번호, App Key, App Secret | 없음 |
| 업비트 | [Open API 관리](https://upbit.com/mypage/open_api_management) | Access Key, Secret Key | 없음 |
| 빗썸 | [API 관리](https://www.bithumb.com/react/api-support/management-api) | Access Key, Secret Key | 없음 |

- 키움증권은 이 컴퓨터의 IP를 등록해야 합니다. 키는 계좌마다, 그리고 실전투자와 모의투자마다 서로 다릅니다.
- 한국투자증권은 계좌별로 신청합니다. 퇴직연금(29)과 선물옵션(03, 08) 계좌는 지원하지 않습니다.
- DB, 메리츠, KB는 키가 어느 계좌의 것인지 알려주지 않습니다. 적은 번호는 확인되지 않고 계좌를 구분하는 데만 쓰므로, 키를 발급받은 계좌의 번호를 적습니다.
- 토스증권은 이 컴퓨터의 공인 IP를 등록해야 합니다. 토큰을 하나만 쓸 수 있어, 같은 키를 쓰는 다른 프로그램은 연결이 끊깁니다.
- 메리츠증권은 모든 요청에 이 컴퓨터의 MAC 주소를 요구해 함께 보냅니다.
- NH투자증권의 N2(엔투) 키는 지원하지 않습니다.
- 업비트와 빗썸은 권한을 **자산조회**와 **주문조회**만 켜고, 이 컴퓨터의 공인 IP를 등록합니다. 주문이나 출금 권한은 필요 없습니다.

## 실행

```bash
./gradlew :composeApp:run
```

키가 없어도 첫 화면의 "샘플 데이터로 둘러보기"로 화면을 볼 수 있습니다.

## 여러 계좌

화면 위쪽의 계좌 이름을 눌러 계좌를 추가하거나 바꿉니다. 같은 계좌를 다시 추가하면 키만 새것으로 바뀝니다.
"연결 해제"는 보고 있는 계좌의 키만 지웁니다. 종목 메모는 모든 계좌가 함께 쓰고, 거래 메모는 계좌별로 남습니다.

업비트와 빗썸은 계좌를 구분할 번호를 주지 않아 거래소마다 하나만 연결할 수 있습니다. 다시 연결하면 키만 바뀝니다.

실전투자 계좌(업비트, 빗썸, IRP 포함)가 둘 이상이면 앱을 켤 때 "모든 계좌"로 합쳐서 보여줍니다. 계좌 하나만 보려면 같은 메뉴에서 고릅니다.

- 평가금액과 예수금을 더하고, 같은 종목은 수량을 더해 한 줄로 보여줍니다. 평균 단가는 수량으로 가중한 값입니다.
- 국내 주식, 미국 주식, 코인은 제목을 눌러 접거나 펼칩니다. 보유 종목이나 거래가 없거나 불러오지 못한 시장은 접힌 채로 보여줍니다. 직접 접거나 펼친 상태는 앱을 다시 켜면 사라집니다.
- 키움증권 계좌의 국내 상장 종목 가운데 이름에 "미국", "S&P", "나스닥", "다우존스"가 있는 ETF 등은 보유 종목과 거래 내역 모두 미국 주식에 보여줍니다. 금액은 원화 그대로입니다.
- 보유 종목은 열 제목을 눌러 정렬합니다. 다시 누르면 순서가 뒤집히고, 한 번 더 누르면 원래 순서로 돌아갑니다.
- 모의투자 계좌는 합치지 않습니다.
- 불러오지 못한 계좌가 있으면 나머지만 더하고, 빠진 계좌와 이유를 표시합니다.
- 거래 메모는 합친 화면에서 적어도 그 거래를 한 계좌에 남습니다.

## IRP 직접 입력

우리은행이나 신한은행 IRP처럼 앱이 조회할 수 없는 퇴직연금은 계좌 추가에서 "IRP 직접 입력"을 골라 적습니다.
상품마다 이름, 매입금액, 평가금액을 적고, 금액을 확인한 날을 기준일로 남깁니다. 금융회사마다 하나씩 추가할 수 있습니다.

상품은 국내 주식이나 미국 주식 목록에 함께 나옵니다. 이름에 "미국", "S&P", "나스닥" 등이 있으면 미국 주식으로, 나머지는 국내 주식으로 짐작하고, 상품마다 "보여줄 곳"에서 바꿀 수 있습니다. 미국 주식에 나와도 금액은 적은 대로 원화입니다.

"스크린샷에서 채우기"를 누르고 은행 앱의 보유 상품 화면을 고르면 상품명과 금액을 읽어 칸을 채웁니다. macOS 13 이상에서만 되고 Windows에서는 버튼이 나오지 않습니다.

- macOS에 들어 있는 글자 인식을 씁니다. 이미지는 이 컴퓨터 밖으로 보내지 않고 저장하지도 않습니다.
- 바로 저장하지 않습니다. 잘못 읽을 수 있으니 금액을 확인하고 저장하세요. 은행 이름은 직접 적습니다.
- 매입금액이 없으면 평가금액과 손익으로 계산합니다. 어느 금액인지 알 수 없으면 비워 둡니다.
- 이미 적은 상품과 이름이 같으면 금액만 바꾸고, 스크린샷에 없는 상품은 그대로 둡니다.
- 은행마다 화면이 달라 상품명이나 금액을 찾지 못할 수 있습니다. 규칙은 `PensionScreenshot.kt`에 있습니다.

그 밖에 알아 둘 점입니다.

- 금액은 자동으로 갱신되지 않습니다. IRP 계좌를 고르고 "수정"에서 은행 이름, 상품, 금액을 고칩니다.
- 금액을 고치면 기준일이 오늘로 바뀌고, 이름만 고치면 그대로입니다. 기준일은 직접 적을 수도 있습니다.
- "모든 계좌"에 합산되고 기준일이 함께 표시됩니다. 거래 내역은 없습니다.
- 상품명이나 은행 이름을 고쳐도 산 이유는 이어집니다. 상품을 빼거나 IRP를 삭제한 뒤 다시 적으면 이어지지 않습니다.

## 웹에 일지 쓰기

거래 내역에서 매수 거래를 고르고 "웹에 일지 쓰기"를 누르면, 거래와 이유를 채운 [왜샀지 웹](https://www.whybuy.today)의 일지 쓰기 화면이 브라우저에서 열립니다.
매도 거래에서는 "웹 일지에 매도 넣기"를 누르고, 웹에서 같은 종목의 보유 중인 일지를 고릅니다. 일지마다 산 이유가 따로 있어 어느 일지에 넣을지는 직접 고릅니다. 매도에 적은 메모는 보내지 않습니다.

로그인과 저장은 웹에서 합니다. 매수 거래에 메모가 없으면 종목 메모를 채웁니다. 모의투자와 샘플 거래, BTC나 USDT로 거래한 코인 거래에는 버튼이 나오지 않습니다. 웹은 코인 가격을 원화로만 적습니다.

- 보내는 것: 종목, 체결일, 체결가, 수량, 수수료·세금, 이유. 계좌번호, 키, 잔고는 보내지 않습니다.
- 주소의 `#` 뒤에 담아서 웹에서 저장하기 전까지 서버로 가지 않습니다. 다만 브라우저 방문 기록에는 남을 수 있습니다.
- 앱은 웹에 저장했는지 알 수 없어, 같은 거래를 두 번 쓰는 것을 막지 못합니다.

로컬 웹으로 확인하려면 주소를 바꿔 실행합니다.

```bash
WHYBUY_WEB_URL=http://localhost:3000 ./gradlew :composeApp:run
```

## 메모 백업과 복원

위쪽 메뉴의 "백업"에서 메모와 직접 적은 IRP를 파일 하나(`.whybuy`)로 저장합니다. 컴퓨터를 바꾸거나 고장 났을 때 이 파일로 되살립니다.
새 컴퓨터에서는 계좌를 연결하기 전에도 첫 화면의 "백업에서 메모 복원"으로 복원할 수 있습니다. Mac과 Windows 사이에서도 옮길 수 있습니다.

- 백업할 때 정한 암호로 암호화합니다. 앱은 암호를 저장하지 않아, **잊으면 백업을 열 수 없습니다.**
- 증권사와 거래소의 키, 잔고, 거래 내역은 담지 않습니다. 새 컴퓨터에서 계좌를 다시 연결합니다.
- 거래 메모는 같은 계좌를 연결하면 그 거래에 다시 나타납니다.
- 복원은 이 컴퓨터에 없는 메모와 IRP를 더합니다. 양쪽의 내용이 다르면 어느 쪽을 남길지 묻고, 이 컴퓨터에만 있는 것은 지우지 않습니다.
- 자동으로 백업하지 않습니다. 파일을 만든 뒤에 적은 메모는 들어 있지 않습니다.

## 앱 잠금

위쪽 메뉴의 "앱 잠금"에서 켭니다. 기본은 꺼져 있습니다.
켜 두면 앱을 켤 때와 5분 동안 쓰지 않았을 때 잠기고, Touch ID나 Mac 로그인 암호로 엽니다. Windows에서는 Windows Hello(얼굴, 지문, PIN)로 엽니다. PIN이 없으면 켤 수 없습니다.

옆 사람이 화면을 보지 못하게 막는 기능입니다. 잠금을 켜거나 끄는 것은 메모와 IRP 파일의 암호화와 관계없으며, 설정 파일을 고칠 수 있는 사람은 잠금을 끌 수 있습니다.

## 테스트와 빌드

```bash
./gradlew :composeApp:jvmTest
```

서명하지 않은 설치 파일 (본인 확인용). macOS에서는 DMG를, Windows에서는 MSI를 만듭니다.

```bash
./gradlew :composeApp:packageDmg
```

```bash
./gradlew :composeApp:packageMsi
```

설치 파일은 만드는 컴퓨터의 운영체제와 JDK의 칩에 맞춰 나오므로 Mac에서 Windows용을 만들 수 없습니다.
GitHub Actions의 `빌드`가 PR과 `main`마다 Windows, Intel Mac, Apple Silicon Mac에서 테스트하고 서명하지 않은 설치 파일을 남깁니다. 문서만 바뀐 PR은 건너뛰고, 같은 PR에 새 커밋이 올라오면 이전 실행을 취소합니다.

화면 테스트는 `composeApp/build/screens`에 PNG를 남깁니다.

## 데이터가 저장되는 곳

| 데이터 | 위치 |
| --- | --- |
| 계좌별 App Key, Secret Key(App Secret), 계좌번호 | macOS 키체인. 배포한 앱은 `app.whybuy.desktop.credentials`, 개발 실행은 끝에 `.dev`가 붙음. Windows에서는 아래 폴더의 `credentials.bin`(개발 실행은 `credentials.dev.bin`)에 암호화해 저장. 다른 운영체제에서는 저장하지 않음 |
| 조회한 잔고와 거래 내역, 접근토큰 | 메모리에만 두고 앱을 닫으면 사라짐 |
| 메모 | `~/Library/Application Support/WhyBuy/memos.json`에 암호화해 저장 |
| 직접 적은 IRP 상품과 금액 | `~/Library/Application Support/WhyBuy/pensions.json`에 암호화해 저장 |
| 메모와 IRP 파일을 푸는 키 | macOS 키체인의 `app.whybuy.desktop.data-key`(개발 실행은 끝에 `.dev`가 붙음). Windows에서는 운영체제가 관리 |
| 앱 잠금을 켰는지 | `~/Library/Application Support/WhyBuy/settings.json` |

Windows에서는 `~/Library/Application Support/WhyBuy` 대신 `%APPDATA%\WhyBuy`에 저장합니다.
개발 실행은 배포한 앱의 파일을 건드리지 않도록 `memos.dev.json`과 `pensions.dev.json`을 씁니다.

### 메모와 IRP 파일의 암호화

macOS에서는 AES-256-GCM으로, Windows에서는 데이터 보호 기능(DPAPI)으로 암호화합니다. 다른 운영체제에서는 암호화하지 않습니다.
암호화하지 않던 버전이 만든 파일은 앱이 처음 읽을 때 암호화한 파일로 바꿉니다. 그 전에 만든 백업에는 암호화하지 않은 파일이 남아 있을 수 있습니다.

- 키체인에서 `data-key` 항목을 지우면 두 파일을 다시 열 수 없습니다. 파일만 다른 컴퓨터로 복사해도 열 수 없으므로, 옮길 때는 [백업](#메모-백업과-복원)을 씁니다.
- 백업 파일은 이 키 대신 사용자가 정한 암호로 암호화합니다(PBKDF2-HMAC-SHA256 60만 회, AES-256-GCM). 형식은 `BackupFiles.kt`에 있습니다.
- 파일을 풀지 못하면 앱은 이유를 보여주고 파일을 덮어쓰지 않습니다. 새로 시작하려면 그 파일을 직접 지웁니다.
- 바꾼 뒤에는 암호화를 모르는 이전 버전의 앱으로 열 수 없습니다.

### 키 보호 범위

macOS의 키체인 항목은 왜샀지 앱만 묻지 않고 읽을 수 있습니다. 다른 프로그램이 읽으려 하면 macOS가 사용자에게 허용 여부를 묻습니다.

- 개발 실행(`run`)은 공용 `java`로 돌아가므로 같은 `java`를 쓰는 다른 프로그램도 읽을 수 있습니다. 배포한 앱과 항목을 나눈 이유입니다.
- 이미 이 Mac 계정에서 실행 중인 악성 프로그램까지 막지는 못합니다. `JAVA_TOOL_OPTIONS`로 앱 안에 코드를 넣거나 입력을 가로챌 수 있습니다.

Windows에서는 데이터 보호 기능(DPAPI)으로 암호화합니다. 다른 Windows 계정이나 다른 PC에서는 풀 수 없습니다.
macOS와 달리 같은 계정으로 실행한 다른 프로그램은 묻지 않고 풀 수 있습니다.

## 배포

### GitHub 릴리스

`composeApp/build.gradle.kts`의 `packageVersion`을 올려 `main`에 병합한 뒤, 같은 버전의 태그를 올립니다.

```bash
git fetch origin && git tag v1.0.0 origin/main && git push origin v1.0.0
```

GitHub Actions가 세 환경에서 테스트하고 빌드한 뒤 서명하지 않은 설치 파일을 릴리스로 공개합니다. 하나라도 실패하거나 태그가 `packageVersion`과 다르면 공개하지 않습니다.
공개하면 앱이 [새 버전 알림](#새-버전-알림)을 띄웁니다. 앱은 태그의 `v1.2.0` 같은 숫자를 비교하므로 태그 형식을 바꾸지 않습니다.
설치 안내는 `.github/release-notes.md`에서 고칩니다.

### 서명한 Mac 앱

서명과 공증을 마친 DMG를 만들려면 Apple Developer Program 가입이 필요합니다. 처음 한 번만 준비합니다.

1. [인증서 페이지](https://developer.apple.com/account/resources/certificates/list)에서 **Developer ID Application** 인증서를 만들어 이 Mac의 키체인에 추가합니다.
2. [Apple 계정](https://account.apple.com)에서 앱 암호를 만듭니다.
3. 공증 정보를 키체인에 저장합니다. Apple ID, 팀 ID, 앱 암호를 차례로 묻습니다.

```bash
xcrun notarytool store-credentials whybuy-notary
```

그다음부터는 배포할 때마다 이 명령만 실행합니다. 테스트, 빌드, 서명, 공증, 확인을 차례로 하고 하나라도 실패하면 멈춥니다.

```bash
./scripts/release-mac.sh
```

DMG는 `composeApp/build/compose/binaries/main/release`에 칩 이름을 붙여 생깁니다. 버전은 `composeApp/build.gradle.kts`의 `packageVersion`에서 바꿉니다.

Apple Silicon용 DMG는 Intel Mac에서 열리지 않으므로 Intel용을 따로 만듭니다. Apple Silicon Mac에서도 Rosetta와 [Intel(x64)용 JDK 21](https://adoptium.net/temurin/releases/?version=21&os=mac&arch=x64)을 설치하면 만들 수 있습니다.

```bash
./scripts/release-mac.sh x86_64
```

### Windows

Windows PC에서 `packageMsi`로 만들거나 GitHub Actions의 `빌드` 결과에서 MSI를 받습니다.
코드 서명은 아직 하지 않아, 받은 사람이 설치할 때 Windows가 "알 수 없는 게시자" 경고를 띄웁니다.

## 사용하는 API

| 증권사·거래소 | 국내 예수금, 잔고, 거래 내역 | 미국 잔고, 예수금, 거래 내역 | 목록 |
| --- | --- | --- | --- |
| [키움](https://github.com/Kiwoom-Securities/Kiwoom-REST-API) | kt00001, kt00018, kt00015 | ust21070, ust21120, ust21100 | `ReadApi` |
| [한국투자](https://github.com/koreainvestment/open-trading-api) | TTTC8908R(주문 가능 금액), TTTC8434R, TTTC0081R(최근 3개월), CTSC9215R(그 이전) | CTRP6504R(잔고), TTTS3035R(거래 내역) | `KisReadApi` |
| LS | CSPAQ12200, t0424, CDPCQ04700 | COSOQ00201, CDPCQ04700 | `LsReadApi` |
| DB | CDPCQ00100, CSPAQ03420, CDPCQ04700 | CAZCQ00400, CAZCQ00200 | `DbReadApi` |
| NH | `/krstock/inquiry/v1/balance`, `/common/inquiry/v1/totalTransaction` | `/gbstock/inquiry/v1/balance`, `/gbstock/inquiry/v1/dailyTransaction` | `NhReadApi` |
| 토스 | `/api/v1/holdings`, `/api/v1/buying-power`, `/api/v1/orders` | 왼쪽과 같음, `/api/v1/exchange-rate` | `TossReadApi` |
| 메리츠 | `/accounts/v1/me/deposit`, `/holdings`, `/transactions` | `/accounts/v1/me/overseas/holdings`, `/currencies`, `/trading/v1/overseas/orders/history` | `MeritzReadApi` |
| KB | SSQM0004, SSQM2952, SWQA2301 | SPQM2226, SKQM3350, SPQM2204 | `KbReadApi` |
| [업비트](https://docs.upbit.com/kr) | 코인 잔고 `/v1/accounts`, 이름과 현재가 `/v1/market/all`, `/v1/ticker/all`, 끝난 주문과 체결 내역 `/v1/orders/closed`, `/v1/order` | 없음 | `UpbitReadApi` |
| [빗썸](https://apidocs.bithumb.com) | 코인 잔고 `/v1/accounts`, 이름과 현재가 `/v1/market/all`, `/v1/ticker`, 끝난 주문과 체결 시각 `/v2/orders/history`, `/v1/order` | 없음 | `BithumbReadApi` |

호출 가능한 API는 "목록"에 적은 곳에 모아두었습니다. 각 증권사와 거래소의 공식 명세를 기준으로 했습니다.
LS, DB, NH, 토스, 메리츠, KB, 빗썸은 **실제 계좌로는 아직 확인하지 못했고**, 명세대로 지어낸 응답으로만 테스트했습니다.

- 키움증권은 계좌번호를 ka00001로 조회합니다. 미국 조회에서 508540 오류가 오면 표시하지 않고 미국 주식이 없는 것으로 봅니다.
- 한국투자증권의 거래 ID는 실전투자 기준입니다. 거래별 수수료와 세금은 제공되지 않아 "—"로 표시하고, 모의투자는 미국 주식 잔고 조회를 지원하지 않습니다.
- 한국투자증권의 접근토큰은 1분에 한 번만 발급되고, 발급할 때마다 알림톡이 옵니다. 앱을 켠 동안에는 받은 토큰을 다시 씁니다.
- DB, 메리츠, KB의 국내 거래 내역은 계좌 원장에서 읽어 날짜가 체결일이 아니라 결제일일 수 있습니다. LS와 NH는 주문일이나 실거래일을 함께 주면 그 날짜를 씁니다.
- 토스증권은 예수금을 알려주지 않습니다. 원화는 "주문 가능"만 표시하고, "USD 예수금" 자리에는 달러로 살 수 있는 금액을 표시합니다.
- 토스증권의 거래 내역에는 시간외 종가처럼 Open API가 지원하지 않는 주문과 아직 끝나지 않은 주문이 나오지 않습니다. 기간은 주문한 날이 기준입니다.
- DB증권은 "주문 가능" 금액을 표시하지 않습니다. "모든 계좌"의 예수금과 주문 가능 금액은 알려주는 증권사만 더한 값입니다.
- 메리츠와 KB의 미국 거래, 국내 수수료가 붙은 NH의 미국 거래는 수수료를 "—"로 표시합니다.
- LS와 DB는 실전투자로 고른 키가 모의투자용이면 연결을 막습니다. 응답 메시지로 구분하므로 놓칠 수 있습니다.
- 업비트와 빗썸 거래 내역의 기간은 주문한 날이 기준이고, 화면에는 마지막으로 체결된 날을 표시합니다. 아직 끝나지 않은 주문은 나오지 않습니다.
- 업비트는 체결 금액을, 빗썸은 체결 시각을 주문마다 따로 조회하므로 거래소마다 최근 300건까지만 표시합니다. 입금과 출금은 나오지 않습니다.
- 업비트 원화 마켓에 없는 코인은 BTC나 USDT 가격을 원화로 바꿔 평가합니다. 빗썸은 BTC 가격만 씁니다. 거래되는 시장이 없으면 평가금액에서 뺍니다.
- 입금받아 산 가격을 모르는 코인은 손익에 넣지 않습니다.

## 구조

- `composeApp/src/commonMain`: 증권사 연동, 상태, 화면
- `composeApp/src/jvmMain`: 앱 시작점, 키 저장과 본인 확인(`Mac*`, `Windows*`), 메모 파일
- 다른 증권사는 `Broker`에 넣고 `AccountSource`를 구현해 추가합니다. 토큰과 호출 간격은 `broker/BrokerHttp.kt`의 `BrokerClient`가 맡습니다.

## 디자인

[whybuy-web](../whybuy-web)과 같은 색, 글꼴, 부품 모양을 씁니다. 기준은 웹의 `src/app/globals.css`와 `src/components`입니다.

- `ui/Theme.kt`: 색과 글자 크기. 웹에서 색을 바꾸면 `Palette`도 맞춥니다.
- `ui/Components.kt`: 버튼, 입력칸, 탭
- 고운바탕(`thesisFamily`)은 큰 제목과 사용자가 적은 이유에만 씁니다.
- 글꼴은 `jvmMain/resources/fonts`에 있으며 라이선스는 SIL OFL 1.1입니다.
