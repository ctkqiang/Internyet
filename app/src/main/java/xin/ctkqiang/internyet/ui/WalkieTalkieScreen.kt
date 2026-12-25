package xin.ctkqiang.internyet.ui

import android.content.res.Configuration
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import xin.ctkqiang.internyet.R
import xin.ctkqiang.internyet.crypto.ChannelKeyDerivation
import xin.ctkqiang.internyet.ptt.PttState
import xin.ctkqiang.internyet.ptt.RadioUiSnapshot
import xin.ctkqiang.internyet.transport.TransportError
import xin.ctkqiang.internyet.transport.TransportMode
import xin.ctkqiang.internyet.transport.TransportState
import xin.ctkqiang.internyet.ui.theme.InterNyetColors
import java.util.Locale

enum class AppLanguage(val tag: String?, val shortLabel: String) {
    SYSTEM(null, "AUTO"),
    ENGLISH("en", "EN"),
    CHINESE("zh", "中文"),
    RUSSIAN("ru", "RU");

    fun next(): AppLanguage = entries[(ordinal + 1) % entries.size]
}

@Composable
fun LocalizedContextWrapper(
    language: AppLanguage,
    content: @Composable () -> Unit
) {
    val baseContext = LocalContext.current
    val localizedContext = remember(baseContext, language) {
        val tag = language.tag
        if (tag == null) {
            baseContext
        } else {
            val config = Configuration(baseContext.resources.configuration)
            config.setLocale(Locale.forLanguageTag(tag))
            baseContext.createConfigurationContext(config)
        }
    }
    CompositionLocalProvider(
        LocalContext provides localizedContext,
        LocalConfiguration provides localizedContext.resources.configuration
    ) {
        content()
    }
}

@Composable
fun WalkieTalkieScreen(
    snapshot: RadioUiSnapshot,
    language: AppLanguage,
    missingPermissions: List<String>,
    hasMicPermission: Boolean,
    onCycleLanguage: () -> Unit,
    onSelectTransport: (TransportMode) -> Unit,
    onSelectChannel: (Int) -> Unit,
    onApplyPin: (String) -> Unit,
    onPttPressed: () -> Unit,
    onPttReleased: () -> Unit,
    onVolumeChange: (Float) -> Unit,
    onSquelchChange: (Float) -> Unit,
    onToggleMicMute: () -> Unit,
    onRequestPermissions: () -> Unit,
    onOpenBluetoothSettings: () -> Unit,
    onOpenWifiSettings: () -> Unit,
    onRetryTransport: () -> Unit,
    onWipeAndExit: () -> Unit
) {
    var pinInput by remember { mutableStateOf("") }
    var showPin by remember { mutableStateOf(false) }
    val focusManager = LocalFocusManager.current
    val haptics = LocalHapticFeedback.current
    val channelListState = rememberLazyListState()

    LaunchedEffect(snapshot.channelId) {
        channelListState.animateScrollToItem((snapshot.channelId - 1).coerceAtLeast(0))
    }

    LaunchedEffect(snapshot.isWiped) {
        if (snapshot.isWiped) {
            pinInput = ""
        }
    }

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = InterNyetColors.Obsidian
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            // 1. TOP BAR: Title, language toggle, transport toggle, WIPE & EXIT
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                TopHeaderBar(
                    transportMode = snapshot.transportMode,
                    isNearbySupported = snapshot.isNearbySupported,
                    language = language,
                    onCycleLanguage = onCycleLanguage,
                    onSelectTransport = onSelectTransport,
                    onWipeAndExit = {
                        pinInput = ""
                        onWipeAndExit()
                    }
                )

                // 2. CHANNEL SELECTOR (CH 01 - CH 16) + OPTIONAL PIN
                ChannelAndPinPanel(
                    activeChannel = snapshot.channelId,
                    hasPin = snapshot.hasPin,
                    pinInput = pinInput,
                    showPin = showPin,
                    channelListState = channelListState,
                    onSelectChannel = onSelectChannel,
                    onPinInputChange = { pinInput = it },
                    onToggleShowPin = { showPin = !showPin },
                    onApplyPin = {
                        focusManager.clearFocus()
                        onApplyPin(pinInput)
                    }
                )

                // 3. STATUS STRIP: Peer count, ephemeral callsign, live radio state
                StatusStrip(snapshot = snapshot)

                // Contextual alerts (permissions / radios disabled / no local Wi-Fi)
                AlertBannerIfNeeded(
                    missingPermissions = missingPermissions,
                    transportState = snapshot.transportState,
                    onRequestPermissions = onRequestPermissions,
                    onOpenBluetoothSettings = onOpenBluetoothSettings,
                    onOpenWifiSettings = onOpenWifiSettings,
                    onRetryTransport = onRetryTransport
                )
            }

            // 4. CENTER: Large circular Push-to-Talk button
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                contentAlignment = Alignment.Center
            ) {
                PttHeroButton(
                    pttState = snapshot.pttState,
                    micMuted = snapshot.micMuted,
                    hasMicPermission = hasMicPermission,
                    onPressed = {
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        if (hasMicPermission) {
                            onPttPressed()
                        } else {
                            onRequestPermissions()
                        }
                    },
                    onReleased = {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        if (hasMicPermission) {
                            onPttReleased()
                        }
                    }
                )
            }

            // 5. BOTTOM: Squelch, Volume, and Mic Mute toggle
            BottomAudioControls(
                squelch = snapshot.squelch,
                volume = snapshot.volume,
                micMuted = snapshot.micMuted,
                onSquelchChange = onSquelchChange,
                onVolumeChange = onVolumeChange,
                onToggleMicMute = onToggleMicMute
            )
        }
    }
}

@Composable
private fun TopHeaderBar(
    transportMode: TransportMode,
    isNearbySupported: Boolean,
    language: AppLanguage,
    onCycleLanguage: () -> Unit,
    onSelectTransport: (TransportMode) -> Unit,
    onWipeAndExit: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = stringResource(R.string.app_title_header),
                color = InterNyetColors.TextPrimary,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Black,
                fontSize = 18.sp,
                letterSpacing = 1.5.sp
            )
            Spacer(modifier = Modifier.width(6.dp))
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .background(InterNyetColors.SurfaceRaised)
                    .border(1.dp, InterNyetColors.Border, RoundedCornerShape(6.dp))
                    .clickable(onClick = onCycleLanguage)
                    .padding(horizontal = 6.dp, vertical = 3.dp)
            ) {
                Text(
                    text = language.shortLabel,
                    color = InterNyetColors.TextMuted,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            // Transport segmented toggle
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(InterNyetColors.Surface)
                    .border(1.dp, InterNyetColors.Border, RoundedCornerShape(8.dp))
                    .padding(2.dp)
            ) {
                TransportPill(
                    label = stringResource(R.string.transport_hotspot_udp),
                    selected = transportMode == TransportMode.HOTSPOT_UDP,
                    enabled = true,
                    onClick = { onSelectTransport(TransportMode.HOTSPOT_UDP) }
                )
                TransportPill(
                    label = stringResource(R.string.transport_nearby),
                    selected = transportMode == TransportMode.NEARBY,
                    enabled = isNearbySupported,
                    onClick = { onSelectTransport(TransportMode.NEARBY) }
                )
            }

            // WIPE & EXIT icon button
            IconButton(
                onClick = onWipeAndExit,
                modifier = Modifier
                    .size(36.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(InterNyetColors.TransmitRed.copy(alpha = 0.16f))
                    .border(1.dp, InterNyetColors.TransmitRed.copy(alpha = 0.55f), RoundedCornerShape(8.dp))
            ) {
                Icon(
                    imageVector = Icons.Default.PowerSettingsNew,
                    contentDescription = stringResource(R.string.action_wipe_exit),
                    tint = InterNyetColors.TransmitRed,
                    modifier = Modifier.size(19.dp)
                )
            }
        }
    }
}

@Composable
private fun TransportPill(
    label: String,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit
) {
    val bg = when {
        selected -> InterNyetColors.SignalGreen.copy(alpha = 0.22f)
        else -> Color.Transparent
    }
    val fg = when {
        !enabled -> InterNyetColors.IdleSteel.copy(alpha = 0.45f)
        selected -> InterNyetColors.SignalGreen
        else -> InterNyetColors.TextMuted
    }
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(bg)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 6.dp)
    ) {
        Text(
            text = label,
            color = fg,
            fontFamily = FontFamily.Monospace,
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1
        )
    }
}

@Composable
private fun ChannelAndPinPanel(
    activeChannel: Int,
    hasPin: Boolean,
    pinInput: String,
    showPin: Boolean,
    channelListState: androidx.compose.foundation.lazy.LazyListState,
    onSelectChannel: (Int) -> Unit,
    onPinInputChange: (String) -> Unit,
    onToggleShowPin: () -> Unit,
    onApplyPin: () -> Unit
) {
    val channels = remember { (ChannelKeyDerivation.MIN_CHANNEL..ChannelKeyDerivation.MAX_CHANNEL).toList() }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(InterNyetColors.Surface)
            .border(1.dp, InterNyetColors.Border, RoundedCornerShape(12.dp))
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        // Stepped dial header + horizontal channel chips
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            IconButton(
                onClick = {
                    val prev = if (activeChannel <= ChannelKeyDerivation.MIN_CHANNEL) {
                        ChannelKeyDerivation.MAX_CHANNEL
                    } else {
                        activeChannel - 1
                    }
                    onSelectChannel(prev)
                },
                modifier = Modifier
                    .size(32.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(InterNyetColors.SurfaceRaised)
            ) {
                Icon(
                    imageVector = Icons.Default.Remove,
                    contentDescription = "-",
                    tint = InterNyetColors.TextPrimary,
                    modifier = Modifier.size(16.dp)
                )
            }

            LazyRow(
                state = channelListState,
                modifier = Modifier.weight(1f),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                contentPadding = PaddingValues(horizontal = 2.dp)
            ) {
                items(channels) { ch ->
                    val selected = ch == activeChannel
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(
                                if (selected) InterNyetColors.SignalGreen.copy(alpha = 0.20f)
                                else InterNyetColors.SurfaceRaised
                            )
                            .border(
                                width = 1.dp,
                                color = if (selected) InterNyetColors.SignalGreen else InterNyetColors.Border,
                                shape = RoundedCornerShape(8.dp)
                            )
                            .clickable { onSelectChannel(ch) }
                            .padding(horizontal = 10.dp, vertical = 6.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.channel_format, ch),
                            color = if (selected) InterNyetColors.SignalGreen else InterNyetColors.TextMuted,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }

            IconButton(
                onClick = {
                    val next = if (activeChannel >= ChannelKeyDerivation.MAX_CHANNEL) {
                        ChannelKeyDerivation.MIN_CHANNEL
                    } else {
                        activeChannel + 1
                    }
                    onSelectChannel(next)
                },
                modifier = Modifier
                    .size(32.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(InterNyetColors.SurfaceRaised)
            ) {
                Icon(
                    imageVector = Icons.Default.Add,
                    contentDescription = "+",
                    tint = InterNyetColors.TextPrimary,
                    modifier = Modifier.size(16.dp)
                )
            }
        }

        // Optional PIN / Passphrase row
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedTextField(
                value = pinInput,
                onValueChange = onPinInputChange,
                modifier = Modifier.weight(1f),
                singleLine = true,
                placeholder = {
                    Text(
                        text = stringResource(R.string.pin_placeholder),
                        fontSize = 12.sp,
                        fontFamily = FontFamily.Monospace,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                },
                leadingIcon = {
                    Icon(
                        imageVector = if (hasPin) Icons.Default.Lock else Icons.Default.LockOpen,
                        contentDescription = null,
                        tint = if (hasPin) InterNyetColors.SignalGreen else InterNyetColors.IdleSteel,
                        modifier = Modifier.size(16.dp)
                    )
                },
                trailingIcon = {
                    IconButton(onClick = onToggleShowPin) {
                        Icon(
                            imageVector = if (showPin) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                            contentDescription = null,
                            tint = InterNyetColors.TextMuted,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                },
                visualTransformation = if (showPin) VisualTransformation.None else PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Password,
                    imeAction = ImeAction.Done
                ),
                keyboardActions = KeyboardActions(onDone = { onApplyPin() }),
                textStyle = androidx.compose.ui.text.TextStyle(
                    fontFamily = FontFamily.Monospace,
                    fontSize = 13.sp,
                    color = InterNyetColors.TextPrimary
                ),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = InterNyetColors.SignalGreen,
                    unfocusedBorderColor = InterNyetColors.Border,
                    focusedContainerColor = InterNyetColors.Obsidian,
                    unfocusedContainerColor = InterNyetColors.Obsidian
                )
            )

            Button(
                onClick = onApplyPin,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 14.dp),
                shape = RoundedCornerShape(8.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = InterNyetColors.SurfaceRaised,
                    contentColor = InterNyetColors.TextPrimary
                ),
                border = BorderStroke(1.dp, InterNyetColors.Border)
            ) {
                Text(
                    text = stringResource(R.string.pin_apply),
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }
    }
}

@Composable
private fun StatusStrip(snapshot: RadioUiSnapshot) {
    val (stateText, stateColor) = when (val st = snapshot.pttState) {
        PttState.Idle -> when (snapshot.transportState) {
            TransportState.Starting -> stringResource(R.string.transport_starting) to InterNyetColors.CautionAmber
            TransportState.Stopped -> stringResource(R.string.transport_stopped) to InterNyetColors.IdleSteel
            is TransportState.Error -> stringResource(R.string.transport_error) to InterNyetColors.TransmitRed
            TransportState.Active -> stringResource(R.string.status_idle) to InterNyetColors.TextMuted
        }
        is PttState.RequestingTx -> stringResource(R.string.status_requesting) to InterNyetColors.CautionAmber
        is PttState.Transmitting -> stringResource(R.string.status_tx_countdown_format, st.remainingSeconds) to InterNyetColors.TransmitRed
        is PttState.Receiving -> stringResource(R.string.status_rx_from_format, st.speakerCallsign) to InterNyetColors.SignalGreen
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(InterNyetColors.Surface)
            .border(1.dp, InterNyetColors.Border, RoundedCornerShape(10.dp))
            .padding(horizontal = 12.dp, vertical = 9.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = stringResource(R.string.status_peers_format, snapshot.peers.size),
            color = if (snapshot.peers.isNotEmpty()) InterNyetColors.SignalGreen else InterNyetColors.TextMuted,
            fontFamily = FontFamily.Monospace,
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold
        )

        Text(
            text = snapshot.callsign,
            color = InterNyetColors.TextPrimary,
            fontFamily = FontFamily.Monospace,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold
        )

        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(stateColor)
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = stateText,
                color = stateColor,
                fontFamily = FontFamily.Monospace,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1
            )
        }
    }
}

@Composable
private fun AlertBannerIfNeeded(
    missingPermissions: List<String>,
    transportState: TransportState,
    onRequestPermissions: () -> Unit,
    onOpenBluetoothSettings: () -> Unit,
    onOpenWifiSettings: () -> Unit,
    onRetryTransport: () -> Unit
) {
    if (missingPermissions.isNotEmpty()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(InterNyetColors.CautionAmber.copy(alpha = 0.14f))
                .border(1.dp, InterNyetColors.CautionAmber.copy(alpha = 0.45f), RoundedCornerShape(10.dp))
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = stringResource(R.string.banner_permissions_missing),
                color = InterNyetColors.TextPrimary,
                fontSize = 11.sp,
                modifier = Modifier.weight(1f)
            )
            TextButton(onClick = onRequestPermissions) {
                Text(
                    text = stringResource(R.string.banner_grant_permissions),
                    color = InterNyetColors.CautionAmber,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    fontSize = 11.sp
                )
            }
        }
        return
    }

    if (transportState is TransportState.Error) {
        when (transportState.error) {
            TransportError.RADIOS_DISABLED -> {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(InterNyetColors.TransmitRed.copy(alpha = 0.14f))
                        .border(1.dp, InterNyetColors.TransmitRed.copy(alpha = 0.45f), RoundedCornerShape(10.dp))
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = stringResource(R.string.banner_radios_disabled),
                        color = InterNyetColors.TextPrimary,
                        fontSize = 11.sp
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (!transportState.radioStatus.bluetoothEnabled) {
                            TextButton(onClick = onOpenBluetoothSettings) {
                                Text(
                                    text = stringResource(R.string.banner_enable_bluetooth),
                                    color = InterNyetColors.CautionAmber,
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                        if (!transportState.radioStatus.wifiEnabled) {
                            TextButton(onClick = onOpenWifiSettings) {
                                Text(
                                    text = stringResource(R.string.banner_enable_wifi),
                                    color = InterNyetColors.CautionAmber,
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                        TextButton(onClick = onRetryTransport) {
                            Text(
                                text = stringResource(R.string.banner_retry),
                                color = InterNyetColors.SignalGreen,
                                fontFamily = FontFamily.Monospace,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }
            }

            TransportError.NO_LOCAL_NETWORK -> {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(InterNyetColors.CautionAmber.copy(alpha = 0.12f))
                        .border(1.dp, InterNyetColors.CautionAmber.copy(alpha = 0.4f), RoundedCornerShape(10.dp))
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = stringResource(R.string.banner_no_local_network),
                        color = InterNyetColors.TextPrimary,
                        fontSize = 11.sp,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(onClick = onRetryTransport) {
                        Text(
                            text = stringResource(R.string.banner_retry),
                            color = InterNyetColors.CautionAmber,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }

            else -> Unit
        }
    }
}

@Composable
private fun PttHeroButton(
    pttState: PttState,
    micMuted: Boolean,
    hasMicPermission: Boolean,
    onPressed: () -> Unit,
    onReleased: () -> Unit
) {
    val isReceiving = pttState is PttState.Receiving
    val isTransmitting = pttState is PttState.Transmitting
    val isRequesting = pttState is PttState.RequestingTx

    val ringColor = when {
        !hasMicPermission -> InterNyetColors.CautionAmber
        micMuted -> InterNyetColors.IdleSteel
        isTransmitting -> InterNyetColors.TransmitRed
        isRequesting -> InterNyetColors.CautionAmber
        isReceiving -> InterNyetColors.SignalGreen
        else -> InterNyetColors.Border
    }

    val fillColor = when {
        isTransmitting -> InterNyetColors.TransmitRed.copy(alpha = 0.22f)
        isRequesting -> InterNyetColors.CautionAmber.copy(alpha = 0.18f)
        isReceiving -> InterNyetColors.SignalGreen.copy(alpha = 0.14f)
        else -> InterNyetColors.Surface
    }

    val primaryLabel = when {
        !hasMicPermission -> stringResource(R.string.ptt_no_mic_permission)
        micMuted -> stringResource(R.string.ptt_muted)
        isTransmitting -> stringResource(R.string.ptt_transmitting)
        isRequesting -> stringResource(R.string.ptt_requesting)
        isReceiving -> stringResource(R.string.ptt_receiving)
        else -> stringResource(R.string.ptt_hold_to_talk)
    }

    val subLabel = when (pttState) {
        is PttState.Transmitting -> "${pttState.remainingSeconds}s"
        is PttState.Receiving -> pttState.speakerCallsign
        else -> stringResource(R.string.ptt_timeout_hint)
    }

    Box(
        modifier = Modifier
            .size(216.dp)
            .clip(CircleShape)
            .background(fillColor)
            .border(width = 4.dp, color = ringColor, shape = CircleShape)
            .pointerInput(hasMicPermission, micMuted, isReceiving) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    onPressed()
                    waitForUpOrCancellation()
                    onReleased()
                }
            },
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.padding(18.dp)
        ) {
            Icon(
                imageVector = if (micMuted) Icons.Default.MicOff else Icons.Default.Mic,
                contentDescription = primaryLabel,
                tint = ringColor,
                modifier = Modifier.size(44.dp)
            )
            Text(
                text = primaryLabel,
                color = InterNyetColors.TextPrimary,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Black,
                fontSize = 15.sp,
                textAlign = TextAlign.Center
            )
            Text(
                text = subLabel,
                color = if (isTransmitting) InterNyetColors.TransmitRed else InterNyetColors.TextMuted,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold,
                fontSize = 13.sp,
                textAlign = TextAlign.Center
            )
        }
    }
}

@Composable
private fun BottomAudioControls(
    squelch: Float,
    volume: Float,
    micMuted: Boolean,
    onSquelchChange: (Float) -> Unit,
    onVolumeChange: (Float) -> Unit,
    onToggleMicMute: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(InterNyetColors.Surface)
            .border(1.dp, InterNyetColors.Border, RoundedCornerShape(12.dp))
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = stringResource(R.string.control_squelch),
                    color = InterNyetColors.TextMuted,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "${(squelch * 100).toInt()}%",
                    color = InterNyetColors.TextPrimary,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 10.sp
                )
            }
            Slider(
                value = squelch,
                onValueChange = onSquelchChange,
                modifier = Modifier.height(28.dp),
                colors = SliderDefaults.colors(
                    thumbColor = InterNyetColors.TextPrimary,
                    activeTrackColor = InterNyetColors.SignalGreen,
                    inactiveTrackColor = InterNyetColors.Border
                )
            )

            Spacer(modifier = Modifier.height(4.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = stringResource(R.string.control_volume),
                    color = InterNyetColors.TextMuted,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "${(volume * 100).toInt()}%",
                    color = InterNyetColors.TextPrimary,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 10.sp
                )
            }
            Slider(
                value = volume,
                onValueChange = onVolumeChange,
                modifier = Modifier.height(28.dp),
                colors = SliderDefaults.colors(
                    thumbColor = InterNyetColors.TextPrimary,
                    activeTrackColor = InterNyetColors.SignalGreen,
                    inactiveTrackColor = InterNyetColors.Border
                )
            )
        }

        // Mic mute toggle button
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier
                .clip(RoundedCornerShape(10.dp))
                .background(
                    if (micMuted) InterNyetColors.TransmitRed.copy(alpha = 0.18f)
                    else InterNyetColors.SurfaceRaised
                )
                .border(
                    width = 1.dp,
                    color = if (micMuted) InterNyetColors.TransmitRed else InterNyetColors.Border,
                    shape = RoundedCornerShape(10.dp)
                )
                .clickable(onClick = onToggleMicMute)
                .padding(horizontal = 14.dp, vertical = 16.dp)
        ) {
            Icon(
                imageVector = if (micMuted) Icons.Default.MicOff else Icons.Default.Mic,
                contentDescription = null,
                tint = if (micMuted) InterNyetColors.TransmitRed else InterNyetColors.SignalGreen,
                modifier = Modifier.size(24.dp)
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = stringResource(if (micMuted) R.string.control_mic_muted else R.string.control_mic_on),
                color = if (micMuted) InterNyetColors.TransmitRed else InterNyetColors.TextPrimary,
                fontFamily = FontFamily.Monospace,
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold
            )
        }
    }
}
