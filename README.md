# WhyBuy

키움증권 계좌를 조회하고, 종목과 거래마다 산 이유를 적어두는 데스크탑 앱입니다.
Kotlin Multiplatform과 Compose Multiplatform으로 만들었고, 조회만 하며 주문 기능은 없습니다.

## 준비

1. [키움 REST API](https://openapi.kiwoom.com)에서 사용 신청을 하고 이 컴퓨터의 IP를 등록합니다.
2. App Key와 Secret Key를 발급받습니다. 실전투자와 모의투자는 키가 서로 다릅니다.
3. JDK 21이 필요합니다.

## 실행

```bash
./gradlew :composeApp:run
```

키가 없어도 첫 화면의 "샘플 데이터로 둘러보기"로 화면을 볼 수 있습니다.

## 테스트와 배포

```bash
./gradlew :composeApp:jvmTest
```

```bash
./gradlew :composeApp:packageDmg
```

화면 테스트는 `composeApp/build/screens`에 PNG를 남깁니다.

## 데이터가 저장되는 곳

| 데이터 | 위치 |
| --- | --- |
| App Key, Secret Key | macOS 키체인 (`app.whybuy.desktop.kiwoom`). 다른 운영체제에서는 저장하지 않음 |
| 접근토큰, 잔고, 거래 내역 | 메모리에만 두고 앱을 닫으면 사라짐 |
| 메모 | `~/Library/Application Support/WhyBuy/memos.json` (암호화하지 않음) |

## 사용하는 키움 API

| 용도 | API |
| --- | --- |
| 계좌번호 | ka00001 |
| 국내 예수금, 잔고, 거래 내역 | kt00001, kt00018, kt00015 |
| 미국 잔고, 예수금, 거래 내역 | ust21070, ust21120, ust21100 |

호출 가능한 API는 `ReadApi`에 모아두었습니다. 명세는
[키움 공식 저장소](https://github.com/Kiwoom-Securities/Kiwoom-REST-API)를 기준으로 했습니다.

## 구조

- `composeApp/src/commonMain`: 키움 연동, 상태, 화면
- `composeApp/src/jvmMain`: 앱 시작점, 키체인, 메모 파일
- 다른 증권사는 `AccountSource`를 구현해 추가합니다.
