package ru.ponos.music.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import ru.ponos.music.data.peers.Pairing
import ru.ponos.music.i18n.tr
import ru.ponos.music.ui.components.PIcon
import ru.ponos.music.ui.library.PonosButton
import ru.ponos.music.ui.theme.Accent
import ru.ponos.music.ui.theme.Border
import ru.ponos.music.ui.theme.Danger
import ru.ponos.music.ui.theme.Elevated
import ru.ponos.music.ui.theme.MonoFont
import ru.ponos.music.ui.theme.OnAccent
import ru.ponos.music.ui.theme.Overlay1
import ru.ponos.music.ui.theme.Surface1
import ru.ponos.music.ui.theme.TextFaint
import ru.ponos.music.ui.theme.TextPrimary

fun permissionLabel(permission: String): String = when (permission) {
    "listen" -> tr("Слушать")
    "download" -> tr("Скачивать")
    "upload" -> tr("Добавлять")
    "delete" -> tr("Удалять")
    else -> permission
}

fun permissionIcon(permission: String): String = when (permission) {
    "listen" -> "headphones"
    "download" -> "download"
    "upload" -> "upload"
    "delete" -> "trash"
    else -> "check"
}

@Composable
fun PonosSwitch(checked: Boolean, onChange: (Boolean) -> Unit) {
    Switch(
        checked = checked,
        onCheckedChange = onChange,
        colors = SwitchDefaults.colors(
            checkedTrackColor = Accent,
            checkedThumbColor = OnAccent,
            uncheckedTrackColor = Surface1,
        ),
    )
}

/** Круглая «аватарка» устройства; у живого устройства — расходящееся кольцо. */
@Composable
fun DeviceAvatar(size: Dp, icon: String, live: Boolean) {
    val transition = rememberInfiniteTransition(label = "avatar")
    val phase by transition.animateFloat(0f, 1f, infiniteRepeatable(tween(2400, easing = FastOutSlowInEasing)), label = "ring")
    val fill by animateColorAsState(if (live) Accent.copy(alpha = 0.16f) else Surface1, label = "avatar-fill")
    val tint by animateColorAsState(if (live) Accent else TextFaint, label = "avatar-tint")
    Box(
        Modifier
            .size(size)
            .drawBehind {
                if (live) {
                    val radius = this.size.minDimension / 2f * (1f + 0.45f * phase)
                    drawCircle(Accent.copy(alpha = 0.5f * (1f - phase)), radius, style = Stroke(1.5.dp.toPx()))
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.size(size).clip(CircleShape).background(fill), contentAlignment = Alignment.Center) {
            PIcon(icon, size * 0.48f, tint)
        }
    }
}

/** Бегущие круги «радара» на время поиска. */
@Composable
fun Radar(size: Dp) {
    val transition = rememberInfiniteTransition(label = "radar")
    val phase by transition.animateFloat(0f, 1f, infiniteRepeatable(tween(1800, easing = LinearEasing)), label = "radar-phase")
    Box(
        Modifier.size(size).drawBehind {
            for (index in 0 until 3) {
                val local = (phase + index / 3f) % 1f
                drawCircle(Accent.copy(alpha = 0.8f * (1f - local)), this.size.minDimension / 2f * local, style = Stroke(1.5.dp.toPx()))
            }
            drawCircle(Accent, 3.dp.toPx(), Offset(this.size.width / 2f, this.size.height / 2f))
        },
    )
}

/** Плитки прав с иконками; показываются только права из [available]. */
@Composable
fun PermissionTiles(available: List<String>, selected: List<String>, onChange: (List<String>) -> Unit) {
    val shown = Pairing.PERMISSIONS.filter { it in available }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (permission in shown) {
            val on = permission in selected
            val fill by animateColorAsState(if (on) Accent.copy(alpha = 0.16f) else Surface1.copy(alpha = 0.5f), label = "tile-fill")
            val stroke by animateColorAsState(if (on) Accent.copy(alpha = 0.55f) else Border, label = "tile-stroke")
            val tint by animateColorAsState(if (on) Accent else TextFaint, label = "tile-tint")
            val lift by animateFloatAsState(if (on) -3f else 0f, spring(dampingRatio = Spring.DampingRatioMediumBouncy), label = "tile-lift")
            Box(
                Modifier
                    .weight(1f)
                    .height(84.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(fill)
                    .border(1.dp, stroke, RoundedCornerShape(14.dp))
                    .clickable { onChange(Pairing.clean(if (on) selected - permission else selected + permission)) },
            ) {
                Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(Modifier.offset(y = lift.dp)) { PIcon(permissionIcon(permission), 24.dp, tint) }
                    Spacer(Modifier.height(8.dp))
                    Text(permissionLabel(permission), color = if (on) TextPrimary else TextFaint, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, fontFamily = MonoFont, maxLines = 1)
                }
                androidx.compose.animation.AnimatedVisibility(
                    visible = on,
                    enter = scaleIn(spring(dampingRatio = Spring.DampingRatioMediumBouncy)) + fadeIn(),
                    exit = scaleOut() + fadeOut(),
                    modifier = Modifier.align(Alignment.TopEnd).padding(7.dp),
                ) {
                    Box(Modifier.size(16.dp).clip(CircleShape).background(Accent), contentAlignment = Alignment.Center) {
                        PIcon("check", 11.dp, OnAccent)
                    }
                }
            }
        }
    }
}

/** Компактные иконки общих прав в карточке устройства; ожидающие подтверждения пульсируют. */
@Composable
fun PermissionIcons(permissions: List<String>, pending: List<String>, onClick: (String) -> Unit) {
    val transition = rememberInfiniteTransition(label = "pending")
    val pulse by transition.animateFloat(0.3f, 0.9f, infiniteRepeatable(tween(900), RepeatMode.Reverse), label = "pending-pulse")
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        for (permission in Pairing.PERMISSIONS) {
            val on = permission in permissions
            val waiting = !on && permission in pending
            val fill by animateColorAsState(if (on) Accent.copy(alpha = 0.16f) else Surface1.copy(alpha = 0f), label = "icon-fill")
            val tint by animateColorAsState(if (on) Accent else Overlay1, label = "icon-tint")
            val scale by animateFloatAsState(if (on) 1f else 0.92f, spring(dampingRatio = Spring.DampingRatioMediumBouncy), label = "icon-scale")
            Box(
                Modifier
                    .size(36.dp)
                    .scale(scale)
                    .clip(CircleShape)
                    .background(fill)
                    .then(if (waiting) Modifier.border(1.dp, Accent.copy(alpha = pulse * 0.6f), CircleShape) else Modifier)
                    .clickable { onClick(permission) },
                contentAlignment = Alignment.Center,
            ) {
                PIcon(permissionIcon(permission), 18.dp, if (waiting) Accent.copy(alpha = pulse) else tint)
            }
        }
    }
}

/** Код сверки крупными цифрами в ячейках, цифры появляются по очереди. */
@Composable
fun CodeBlock(code: String) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(tr("Код должен совпасть на обоих устройствах"), color = TextFaint, fontSize = 13.sp, fontFamily = MonoFont)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            code.take(6).forEachIndexed { index, digit ->
                if (index == 3) {
                    Spacer(Modifier.width(8.dp))
                }
                val appear = remember(code) { Animatable(0f) }
                LaunchedEffect(code) {
                    delay(index * 70L)
                    appear.animateTo(1f, spring(dampingRatio = Spring.DampingRatioMediumBouncy))
                }
                Box(
                    Modifier
                        .size(width = 34.dp, height = 46.dp)
                        .graphicsLayer {
                            alpha = appear.value.coerceIn(0f, 1f)
                            translationY = (1f - appear.value) * 24f
                        }
                        .clip(RoundedCornerShape(10.dp))
                        .background(Accent.copy(alpha = 0.16f))
                        .border(1.dp, Accent.copy(alpha = 0.45f), RoundedCornerShape(10.dp)),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(digit.toString(), color = Accent, fontSize = 24.sp, fontWeight = FontWeight.Bold, fontFamily = MonoFont)
                }
            }
        }
    }
}

@Composable
fun WaitingDots(text: String) {
    val transition = rememberInfiniteTransition(label = "dots")
    val phase by transition.animateFloat(0f, 1f, infiniteRepeatable(tween(900, easing = LinearEasing)), label = "dots-phase")
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(text, color = TextFaint, fontSize = 14.sp, fontFamily = MonoFont)
        for (index in 0 until 3) {
            val local = ((phase - index * 0.2f) % 1f + 1f) % 1f
            val lift = kotlin.math.sin(local * Math.PI).toFloat().coerceAtLeast(0f)
            Box(
                Modifier
                    .offset(y = (-4 * lift).dp)
                    .size(5.dp)
                    .clip(CircleShape)
                    .background(Accent.copy(alpha = 0.4f + 0.6f * lift)),
            )
        }
    }
}

@Composable
fun DialogHeader(eyebrow: String, name: String, live: Boolean) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        DeviceAvatar(48.dp, "peer", live)
        Column {
            Text(eyebrow.uppercase(), color = Accent, fontSize = 12.sp, fontWeight = FontWeight.Bold, fontFamily = MonoFont, letterSpacing = 1.sp)
            Text(name, color = TextPrimary, fontSize = 19.sp, fontWeight = FontWeight.Bold, fontFamily = MonoFont, maxLines = 2)
        }
    }
}

@Composable
private fun PonosDialog(onDismiss: () -> Unit, content: @Composable () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Elevated,
        shape = RoundedCornerShape(26.dp),
        text = { Column(verticalArrangement = Arrangement.spacedBy(16.dp), modifier = Modifier.fillMaxWidth()) { content() } },
        confirmButton = {},
    )
}

@Composable
private fun SectionLabel(title: String, hint: String) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(title, color = TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.Bold, fontFamily = MonoFont)
        Text(hint, color = TextFaint, fontSize = 12.sp, fontFamily = MonoFont)
    }
}

/** Окно входящего запроса на спаривание или предложения новых прав; показывается поверх любого экрана. */
@Composable
fun PairingRequestDialog() {
    Pairing.revision.intValue
    val request = Pairing.pending().firstOrNull()
    if (request != null) {
        var grant by remember(request.requestId) { mutableStateOf(request.offered) }
        PonosDialog(onDismiss = {}) {
            DialogHeader(tr("Запрос на спаривание"), request.name, true)
            CodeBlock(request.code)
            if (request.offered.isEmpty()) {
                Text(tr("Устройство не предлагает общих прав — останется только связь."), color = TextFaint, fontSize = 13.sp, fontFamily = MonoFont)
            } else {
                SectionLabel(tr("Общий доступ"), tr("Одинаков для обоих устройств — снимите лишнее"))
                PermissionTiles(request.offered, grant) { grant = it }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                PonosButton(tr("Спарить"), "check", accent = true) { Pairing.accept(request.requestId, grant) }
                PonosButton(tr("Отклонить"), "close") { Pairing.reject(request.requestId) }
            }
        }
        return
    }
    val offer = Pairing.offers().firstOrNull() ?: return
    val offered = offer.offered ?: return
    var grant by remember(offer.id, offered) { mutableStateOf(offered) }
    PonosDialog(onDismiss = {}) {
        DialogHeader(tr("Новые права"), offer.name, true)
        Text(tr("Устройство предлагает изменить общий доступ:"), color = TextFaint, fontSize = 14.sp, fontFamily = MonoFont)
        PermissionTiles(offered, grant) { grant = it }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            PonosButton(tr("Принять"), "check", accent = true) { Pairing.changePermissions(offer.id, grant) }
            PonosButton(tr("Отклонить"), "close") { Pairing.rejectOffer(offer.id) }
        }
    }
}

/** Диалог исходящего спаривания: выбор общих прав → код сверки → результат. */
@Composable
fun OutgoingPairingDialog(name: String, url: String, onClose: () -> Unit) {
    Pairing.revision.intValue
    val scope = rememberCoroutineScope()
    var grant by remember { mutableStateOf(listOf("listen", "download")) }
    var pairingId by remember { mutableStateOf<String?>(null) }
    var sending by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val state = pairingId?.let { Pairing.outgoing(it) }
    fun close() {
        pairingId?.let { Pairing.dismiss(it) }
        onClose()
    }
    PonosDialog(onDismiss = { close() }) {
        DialogHeader(tr("Подключение"), state?.name ?: name, state?.state == "waiting")
        when {
            error != null -> Result(error.orEmpty(), true) { close() }
            sending && state == null -> WaitingDots(tr("Связываюсь с устройством"))
            state == null -> {
                SectionLabel(tr("Общий доступ"), tr("Одинаков для обоих устройств"))
                PermissionTiles(Pairing.PERMISSIONS, grant) { grant = it }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    PonosButton(tr("Отправить запрос"), "link", accent = true) {
                        sending = true
                        scope.launch {
                            try {
                                pairingId = Pairing.start(url, grant).pairingId
                            } catch (e: Exception) {
                                error = e.message ?: tr("Не удалось подключиться")
                            }
                            sending = false
                        }
                    }
                    PonosButton(tr("Отмена"), "close") { close() }
                }
            }
            state.state == "waiting" -> {
                CodeBlock(state.code)
                WaitingDots(tr("Подтвердите на другом устройстве"))
                PonosButton(tr("Отмена"), "close") { close() }
            }
            else -> {
                val (text, failed) = when (state.state) {
                    "accepted" -> tr("Готово, устройства связаны") to false
                    "rejected" -> tr("Запрос отклонён") to true
                    "expired" -> tr("Время ожидания вышло") to true
                    else -> (state.error ?: tr("Не удалось подключиться")) to true
                }
                Result(text, failed) { close() }
            }
        }
    }
}

@Composable
private fun Result(text: String, failed: Boolean, onClose: () -> Unit) {
    val appear = remember { Animatable(0f) }
    LaunchedEffect(Unit) { appear.animateTo(1f, spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessLow)) }
    val color = if (failed) Danger else Accent
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(
            Modifier.size(64.dp).scale(appear.value).clip(CircleShape).background(color.copy(alpha = 0.18f)),
            contentAlignment = Alignment.Center,
        ) {
            PIcon(if (failed) "close" else "check", 30.dp, color)
        }
        Text(text, color = TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, fontFamily = MonoFont)
        PonosButton(tr("Закрыть"), "check", accent = true) { onClose() }
    }
}
