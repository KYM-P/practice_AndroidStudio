# FakePay — 가짜 결제 시범 앱

실제 결제·청구가 전혀 일어나지 않는 **결제 흐름 학습/포트폴리오용 데모**입니다.
Kotlin + Jetpack Compose + Orbit MVI, 앱 하나 안에서 서버·PG·Play 결제까지 전부 Fake로 동작합니다.

## 열기
Android Studio(최신)에서 이 폴더를 열고 Sync → Run. (minSdk 26, compileSdk 35, JDK 17)

## 두 가지 결제 흐름

| | 인앱결제 시뮬레이션 | PG 카드·간편결제 시뮬레이션 |
|---|---|---|
| 흐름 | 가짜 Play 시트 → 구매 → 서버 영수증 검증 → consume/acknowledge | 주문 생성 → 카드 인증(3DS/OTP) → 서버 승인 → 지급 |
| 보여주는 개념 | 소모성/비소모성, ITEM_ALREADY_OWNED, PENDING, purchaseToken 멱등 | 서버 가격 기준 금액 검증, 망취소, paymentKey 멱등, 환불 |

### 테스트 카드 (PG 모드)
| 번호 | 결과 |
|---|---|
| 4242 4242 4242 4242 (그 외 16자리) | 성공 |
| 4000 0000 0000 0002 | 한도 초과/거절 |
| 4000 0000 0000 0069 | 만료 카드 |
| 4000 0000 0000 3220 | 추가 인증 필요 (OTP `123456`) |
| 4000 0000 0000 9999 | PG 타임아웃 → 자동 망취소 |

간편결제는 포인트 30,000P로 시작하며 잔액이 부족하면 거절됩니다.

### 장애 시나리오 스위치 (상품 목록 하단)
- **서버 응답 유실**: 서버는 지급까지 끝냈지만 앱이 응답을 못 받는 상황.
  인앱결제는 "서버에 다시 확인" 버튼으로, PG는 같은 paymentKey 자동 재시도로 **중복 지급 없이** 복구됩니다.
- **금액 위변조**: 클라이언트가 보낸 금액이 서버 주문 금액과 다르면 승인 거부.

## 구조
```
domain/   Product, Order, 예외, Trace
data/
  FakeBillingClient   Google Play Billing 흉내
  FakePgGateway       PG(ready → authenticate → approve → refund/netCancel)
  FakeServer          가맹점 서버(가격표, 영수증 검증, 멱등, 지급/회수)
  FakeNetwork         지연 + 응답 유실 주입
  PaymentRepository   위 셋을 조립하는 결제 오케스트레이션
ui/       PayViewModel(Orbit MVI) · PayState · PayApp(Compose)
```
나중에 실제 SDK/서버로 바꿀 때는 `FakeBillingClient`·`FakePgGateway`·`FakeServer`
자리에 같은 모양의 구현체를 끼우면 됩니다. (DI는 `AppContainer`에서 수동 구성 — Hilt로 옮겨도 됩니다.)

## 테스트
`app/src/test/.../PaymentRepositoryTest.kt` — 인앱/PG/환불/멱등/망취소/금액 위변조 등 15개 시나리오.

## 메모
- Orbit은 10.0.0으로 고정했습니다. 12.x는 컨테이너 호스트 API가 바뀌었으니(OrbitContainerHost 등),
  평소 KOIN에서 쓰는 버전이 있으면 `app/build.gradle.kts`의 `orbit` 값과 `PayViewModel`의 import를 그 버전에 맞추세요.
- 화면 상태는 메모리에만 저장됩니다(프로세스 종료 시 초기화).
