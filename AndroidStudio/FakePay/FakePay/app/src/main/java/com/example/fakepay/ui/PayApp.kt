@file:OptIn(ExperimentalMaterial3Api::class)

package com.example.fakepay.ui

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.fakepay.data.PgMethod
import com.example.fakepay.data.SheetChoice
import com.example.fakepay.domain.OrderStatus
import com.example.fakepay.domain.PayMode
import com.example.fakepay.domain.Product
import com.example.fakepay.domain.won
import org.orbitmvi.orbit.compose.collectAsState
import org.orbitmvi.orbit.compose.collectSideEffect

@Composable
fun PayApp(vm: PayViewModel = viewModel()) {
    val state by vm.collectAsState()
    val context = LocalContext.current

    vm.collectSideEffect { effect ->
        when (effect) {
            is PayEffect.Message -> Toast.makeText(context, effect.text, Toast.LENGTH_SHORT).show()
        }
    }

    BackHandler(enabled = state.screen != Screen.CATALOG && state.processing == null) {
        vm.back()
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        when (state.screen) {
                            Screen.CATALOG -> "FakePay 데모"
                            Screen.CHECKOUT -> "결제"
                            Screen.RESULT -> "결제 결과"
                            Screen.HISTORY -> "주문 내역"
                        },
                    )
                },
                navigationIcon = {
                    if (state.screen != Screen.CATALOG) {
                        TextButton(onClick = vm::back, enabled = state.processing == null) { Text("←") }
                    }
                },
                actions = {
                    if (state.screen == Screen.CATALOG) {
                        TextButton(onClick = vm::showHistory) { Text("내역") }
                    }
                },
            )
        },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            DemoBanner()
            when (state.screen) {
                Screen.CATALOG -> CatalogScreen(state, vm)
                Screen.CHECKOUT -> CheckoutScreen(state, vm)
                Screen.RESULT -> ResultScreen(state, vm)
                Screen.HISTORY -> HistoryScreen(state, vm)
            }
        }
    }
}

@Composable
private fun DemoBanner() {
    Surface(color = MaterialTheme.colorScheme.tertiaryContainer, modifier = Modifier.fillMaxWidth()) {
        Text(
            "데모 앱 · 실제 결제·청구가 일어나지 않는 가짜 결제입니다",
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
            style = MaterialTheme.typography.labelMedium,
        )
    }
}

// ───────────────────────── 카탈로그 ─────────────────────────

@Composable
private fun CatalogScreen(state: PayState, vm: PayViewModel) {
    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item { WalletCard(state) }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PayMode.entries.forEach { mode ->
                    FilterChip(
                        selected = state.mode == mode,
                        onClick = { vm.selectMode(mode) },
                        label = { Text(mode.label) },
                    )
                }
            }
        }
        item {
            Text(
                when (state.mode) {
                    PayMode.IN_APP -> "Google Play Billing 흐름: 구매 → 서버 영수증 검증 → consume/acknowledge"
                    PayMode.PG -> "PG 흐름: 주문 생성 → 카드 인증 → 서버 승인(금액 검증) → 지급"
                },
                style = MaterialTheme.typography.bodySmall,
            )
        }
        items(state.products, key = { it.id }) { product ->
            ProductCard(product, owned = product.id in state.owned) { vm.openCheckout(product) }
        }
        item { ScenarioCard(state, vm) }
    }
}

@Composable
private fun WalletCard(state: PayState) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("보유 코인 ${state.coins}", style = MaterialTheme.typography.titleMedium)
            Text("간편결제 포인트 ${state.points.won()}", style = MaterialTheme.typography.bodyMedium)
            val ownedNames = state.products.filter { it.id in state.owned }.joinToString { it.name }
            Text(
                "보유 상품: ${ownedNames.ifEmpty { "없음" }}",
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

@Composable
private fun ProductCard(product: Product, owned: Boolean, onClick: () -> Unit) {
    Card(onClick = onClick, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(product.name, style = MaterialTheme.typography.titleMedium)
                Text(product.description, style = MaterialTheme.typography.bodySmall)
            }
            Column(horizontalAlignment = Alignment.End) {
                Text(product.price.won(), style = MaterialTheme.typography.titleMedium)
                if (owned) Text("보유중", style = MaterialTheme.typography.labelSmall)
            }
        }
    }
}

@Composable
private fun ScenarioCard(state: PayState, vm: PayViewModel) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("장애 시나리오", style = MaterialTheme.typography.titleSmall)
            SwitchRow(
                label = "다음 서버 응답 유실 (서버는 처리됨)",
                checked = state.loseNextResponse,
                onChange = vm::setLoseNextResponse,
            )
            SwitchRow(
                label = "PG 결제 시 금액 위변조 시도",
                checked = state.tamperAmount,
                onChange = vm::setTamperAmount,
            )
        }
    }
}

@Composable
private fun SwitchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

// ───────────────────────── 체크아웃 ─────────────────────────

@Composable
private fun CheckoutScreen(state: PayState, vm: PayViewModel) {
    val product = state.selected ?: return
    var showSheet by remember { mutableStateOf(false) }
    var card by remember { mutableStateOf("4242 4242 4242 4242") }
    var expiry by remember { mutableStateOf("12/30") }
    val busy = state.processing != null

    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp)) {
                    Text(product.name, style = MaterialTheme.typography.titleLarge)
                    Text(product.description, style = MaterialTheme.typography.bodyMedium)
                    Text(
                        "${product.price.won()} · ${state.mode.label}",
                        style = MaterialTheme.typography.titleMedium,
                    )
                }
            }
        }

        if (state.mode == PayMode.IN_APP) {
            item {
                Button(
                    onClick = { showSheet = true },
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("결제 시트 열기 (가짜 Google Play)") }
            }
        } else {
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PgMethod.entries.forEach { method ->
                        FilterChip(
                            selected = state.method == method,
                            onClick = { vm.selectMethod(method) },
                            label = { Text(method.label) },
                        )
                    }
                }
            }
            if (state.method == PgMethod.CARD) {
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = card,
                            onValueChange = { card = it },
                            label = { Text("카드 번호 (테스트 번호만)") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedTextField(
                            value = expiry,
                            onValueChange = { expiry = it },
                            label = { Text("유효기간 MM/YY") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Text(
                            "4242… 성공 · 4000 0000 0000 0002 거절 · …0069 만료 · …3220 추가 인증 · …9999 타임아웃",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            } else {
                item {
                    Text(
                        "포인트 잔액 ${state.points.won()} — 부족하면 거절됩니다",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
            item {
                Button(
                    onClick = { vm.payPg(card, expiry) },
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("${product.price.won()} 결제하기") }
            }
        }

        state.processing?.let { label ->
            item {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    Text(label, style = MaterialTheme.typography.bodySmall)
                }
            }
        }

        item { LogCard(state.log) }
    }

    if (showSheet) {
        FakePlaySheet(
            product = product,
            onChoice = { choice ->
                showSheet = false
                vm.buyInApp(choice)
            },
            onDismiss = { showSheet = false },
        )
    }

    state.pendingOtp?.let { pending ->
        OtpDialog(hint = pending.hint, onSubmit = vm::submitOtp, onCancel = vm::cancelOtp)
    }
}

@Composable
private fun FakePlaySheet(product: Product, onChoice: (SheetChoice) -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Google Play (가짜)") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("${product.name}\n${product.price.won()}")
                Text(
                    "실제 Google Play가 아니며 어떤 결제도 발생하지 않습니다.",
                    style = MaterialTheme.typography.bodySmall,
                )
                Button(onClick = { onChoice(SheetChoice.PAY) }, modifier = Modifier.fillMaxWidth()) {
                    Text("구매")
                }
                OutlinedButton(
                    onClick = { onChoice(SheetChoice.PAY_PENDING) },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("구매 (보류 결제: 잠시 후 승인)") }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = { onChoice(SheetChoice.CANCEL) }) { Text("취소") } },
    )
}

@Composable
private fun OtpDialog(hint: String, onSubmit: (String) -> Unit, onCancel: () -> Unit) {
    var otp by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = {},
        title = { Text("카드사 본인 인증 (가짜 3DS)") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(hint)
                OutlinedTextField(
                    value = otp,
                    onValueChange = { otp = it.filter(Char::isDigit).take(6) },
                    label = { Text("인증번호 6자리") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                )
            }
        },
        confirmButton = { TextButton(onClick = { onSubmit(otp) }) { Text("확인") } },
        dismissButton = { TextButton(onClick = onCancel) { Text("취소") } },
    )
}

// ───────────────────────── 결과 / 내역 ─────────────────────────

@Composable
private fun ResultScreen(state: PayState, vm: PayViewModel) {
    val result = state.result ?: return
    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        (if (result.success) "✅ " else "⚠️ ") + result.title,
                        style = MaterialTheme.typography.titleLarge,
                    )
                    Text(result.detail, style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
        state.processing?.let { label ->
            item {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    Text(label, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        if (result.retryPurchase != null) {
            item {
                Button(
                    onClick = vm::retryVerify,
                    enabled = state.processing == null,
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("서버에 다시 확인") }
            }
        }
        item { LogCard(state.log) }
        item {
            OutlinedButton(
                onClick = vm::back,
                enabled = state.processing == null,
                modifier = Modifier.fillMaxWidth(),
            ) { Text("상품 목록으로") }
        }
    }
}

@Composable
private fun HistoryScreen(state: PayState, vm: PayViewModel) {
    if (state.orders.isEmpty()) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("주문 내역이 없습니다")
        }
        return
    }
    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        items(state.orders, key = { it.orderId }) { order ->
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row {
                        Text(
                            order.productName,
                            Modifier.weight(1f),
                            style = MaterialTheme.typography.titleMedium,
                        )
                        Text(order.status.label, style = MaterialTheme.typography.labelLarge)
                    }
                    Text(
                        "${order.orderId} · ${order.mode.label} · ${order.amount.won()}",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    if (order.note.isNotEmpty()) {
                        Text(order.note, style = MaterialTheme.typography.bodySmall)
                    }
                    if (order.status == OrderStatus.APPROVED) {
                        TextButton(onClick = { vm.refund(order.orderId) }) { Text("환불 (가짜)") }
                    }
                }
            }
        }
    }
}

// ───────────────────────── 공통 ─────────────────────────

@Composable
private fun LogCard(log: List<String>) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text("결제 추적 로그", style = MaterialTheme.typography.titleSmall)
            if (log.isEmpty()) {
                Text("아직 호출이 없습니다", style = MaterialTheme.typography.bodySmall)
            }
            log.forEach { line ->
                Text(line, fontFamily = FontFamily.Monospace, fontSize = 11.sp)
            }
        }
    }
}
