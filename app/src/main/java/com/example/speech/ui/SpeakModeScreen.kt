package com.example.speech.ui

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CallEnd
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.example.character.RoleplayCharacterDraft
import com.example.data.local.DownloadedModelEntity
import com.example.inference.InferenceRuntimeState
import com.example.speech.core.TtsManagerState
import com.example.speech.core.VoiceConversationTtsState
import com.example.speech.voice.AndroidLiveSpeechListener
import com.example.ui.screens.CharacterAvatarThumb
import com.example.ui.theme.LocalRoleplayActionColor
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

enum class VoiceTurnPhase(val statusLabel: String) {
    PREPARING("Preparing"),
    PERMISSION_REQUIRED("Microphone Off"),
    NO_MODEL("No Model"),
    LISTENING("Listening"),
    THINKING("Thinking"),
    SPEAKING("Speaking"),
    PAUSED("Paused"),
    MUTED("Muted")
}

/**
 * Gemini-Live-inspired pure voice-to-voice Speak Mode & Character Call screen.
 *
 * Strictly zero visual text transcripts: user speaks, AI listens, thinks on-device, and replies
 * aloud sentence-by-sentence using the exact same LLM + TTS backend as chat & characters.
 */
@Composable
fun SpeakModeScreen(
    characterId: Long?,
    activeCharacter: RoleplayCharacterDraft?,
    inferenceState: InferenceRuntimeState,
    downloadedModels: List<DownloadedModelEntity>,
    ttsState: TtsManagerState,
    voiceConversationState: VoiceConversationTtsState,
    speechLanguageTag: String?,
    preferOfflineSpeech: Boolean,
    activeTtsModelName: String,
    onPrepareCallBackend: suspend (Long?) -> RoleplayCharacterDraft?,
    onPrepareTtsVoiceSession: suspend () -> Result<String>,
    onSubmitVoiceTurn: (
        spokenText: String,
        onStreamProgress: (String) -> Unit,
        onStreamComplete: (String) -> Unit,
        onTurnError: (String) -> Unit
    ) -> Unit,
    onVoiceStreamProgress: (cumulativeText: String, sessionId: String?) -> Unit,
    onVoiceStreamComplete: (sessionId: String?) -> Unit,
    onVoiceBargeIn: () -> Unit,
    onStopGeneration: () -> Unit,
    onEndVoiceSession: () -> Unit,
    onOpenTtsModelPicker: () -> Unit,
    onOpenSpeechSettings: () -> Unit,
    onGoToModels: () -> Unit,
    onClose: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var resolvedCharacter by remember(characterId) { mutableStateOf(activeCharacter) }
    LaunchedEffect(activeCharacter) {
        if (characterId != null && activeCharacter != null) {
            resolvedCharacter = activeCharacter
        } else if (characterId == null) {
            resolvedCharacter = null
        }
    }

    var hasMicPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED
        )
    }

    var phase by remember { mutableStateOf(VoiceTurnPhase.PREPARING) }
    var isPaused by remember { mutableStateOf(false) }
    var isMuted by remember { mutableStateOf(false) }
    var micLevel by remember { mutableFloatStateOf(0f) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var voiceSessionId by remember { mutableStateOf<String?>(null) }
    var backendPrepared by remember { mutableStateOf(false) }
    var turnInFlight by remember { mutableStateOf(false) }
    var llmTurnFinished by remember { mutableStateOf(false) }
    var relistenNonce by remember { mutableIntStateOf(0) }

    val micPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasMicPermission = granted
        if (!granted) {
            phase = VoiceTurnPhase.PERMISSION_REQUIRED
            errorMessage = "Microphone permission is needed to talk hands-free."
        } else {
            errorMessage = null
            relistenNonce++
        }
    }

    val currentPhaseState by rememberUpdatedState(phase)
    val currentPausedState by rememberUpdatedState(isPaused)
    val currentMutedState by rememberUpdatedState(isMuted)
    val currentInferenceReady by rememberUpdatedState(inferenceState.isReady)
    val currentSessionId by rememberUpdatedState(voiceSessionId)

    lateinit var speechListener: AndroidLiveSpeechListener
    speechListener = remember {
        AndroidLiveSpeechListener(
            context = context,
            onReady = {
                if (!currentPausedState && !currentMutedState) {
                    phase = VoiceTurnPhase.LISTENING
                    errorMessage = null
                }
            },
            onSpeechStart = {
                errorMessage = null
            },
            onRmsNormalized = { level ->
                micLevel = level
            },
            onTranscriptResult = { spoken ->
                micLevel = 0f
                if (currentPausedState || currentMutedState) return@AndroidLiveSpeechListener
                if (!currentInferenceReady) {
                    phase = VoiceTurnPhase.PREPARING
                    return@AndroidLiveSpeechListener
                }
                errorMessage = null
                turnInFlight = true
                llmTurnFinished = false
                phase = VoiceTurnPhase.THINKING

                val sid = currentSessionId
                onSubmitVoiceTurn(
                    spoken,
                    { cumulative ->
                        onVoiceStreamProgress(cumulative, sid)
                        if (currentPhaseState == VoiceTurnPhase.THINKING) {
                            phase = VoiceTurnPhase.SPEAKING
                        }
                    },
                    { _ ->
                        onVoiceStreamComplete(sid)
                        llmTurnFinished = true
                    },
                    { err ->
                        turnInFlight = false
                        llmTurnFinished = false
                        errorMessage = err
                        if (!currentPausedState && !currentMutedState && currentInferenceReady) {
                            relistenNonce++
                        }
                    }
                )
            },
            onSilenceOrRetryable = {
                micLevel = 0f
                if (!currentPausedState && !currentMutedState &&
                    currentPhaseState == VoiceTurnPhase.LISTENING && !turnInFlight
                ) {
                    relistenNonce++
                }
            },
            onPermissionDenied = {
                micLevel = 0f
                hasMicPermission = false
                phase = VoiceTurnPhase.PERMISSION_REQUIRED
            },
            onError = { err ->
                micLevel = 0f
                if (!turnInFlight) {
                    errorMessage = err
                    phase = VoiceTurnPhase.PAUSED
                }
            }
        )
    }

    fun shutdownAndClose() {
        speechListener.destroy()
        onStopGeneration()
        onEndVoiceSession()
        onClose()
    }

    BackHandler { shutdownAndClose() }

    DisposableEffect(Unit) {
        onDispose {
            speechListener.destroy()
            onStopGeneration()
            onEndVoiceSession()
        }
    }

    // Initial setup: prepare conversation/character backend + TTS voice session + request mic
    LaunchedEffect(characterId) {
        backendPrepared = false
        phase = VoiceTurnPhase.PREPARING
        val loadedChar = onPrepareCallBackend(characterId)
        if (loadedChar != null) {
            resolvedCharacter = loadedChar
        }
        onPrepareTtsVoiceSession().fold(
            onSuccess = { sid -> voiceSessionId = sid },
            onFailure = { err -> errorMessage = err.message ?: "TTS engine failed to start." }
        )
        backendPrepared = true
        if (!hasMicPermission) {
            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    // Sync SPEAKING phase automatically while TTS is actively speaking or queued
    val isTtsBusy = ttsState.isSpeaking ||
        ttsState.pendingQueueCount > 0 ||
        ttsState.activeUtteranceId != null ||
        voiceConversationState.isStreamingReply

    LaunchedEffect(isTtsBusy, turnInFlight) {
        if (turnInFlight && isTtsBusy && !isPaused) {
            phase = VoiceTurnPhase.SPEAKING
        }
    }

    // Start / resume listening when ready, unpaused, unmuted, and not generating/speaking
    LaunchedEffect(
        backendPrepared,
        hasMicPermission,
        inferenceState.isReady,
        inferenceState.isLoading,
        downloadedModels.size,
        isPaused,
        isMuted,
        turnInFlight,
        relistenNonce
    ) {
        if (!backendPrepared) return@LaunchedEffect
        when {
            !hasMicPermission -> {
                speechListener.cancelListening()
                phase = VoiceTurnPhase.PERMISSION_REQUIRED
            }
            downloadedModels.isEmpty() && !inferenceState.isReady && !inferenceState.isLoading -> {
                speechListener.cancelListening()
                phase = VoiceTurnPhase.NO_MODEL
            }
            !inferenceState.isReady -> {
                speechListener.cancelListening()
                phase = VoiceTurnPhase.PREPARING
            }
            isPaused -> {
                speechListener.cancelListening()
                phase = VoiceTurnPhase.PAUSED
            }
            isMuted -> {
                speechListener.cancelListening()
                phase = VoiceTurnPhase.MUTED
            }
            !turnInFlight -> {
                phase = VoiceTurnPhase.LISTENING
                delay(240)
                if (!isPaused && !isMuted && hasMicPermission && inferenceState.isReady && !turnInFlight) {
                    speechListener.startListening(
                        languageTag = speechLanguageTag,
                        preferOffline = preferOfflineSpeech
                    )
                }
            }
        }
    }

    // Turn completion detector: wait for LLM & TTS audio tail to finish, then auto-listen again
    LaunchedEffect(turnInFlight, llmTurnFinished, inferenceState.isGenerating, isTtsBusy, isPaused, isMuted) {
        if (turnInFlight && llmTurnFinished && !inferenceState.isGenerating && !isTtsBusy) {
            delay(420)
            if (turnInFlight && llmTurnFinished && !inferenceState.isGenerating && !isTtsBusy) {
                turnInFlight = false
                llmTurnFinished = false
                if (!isPaused && !isMuted && hasMicPermission && inferenceState.isReady) {
                    phase = VoiceTurnPhase.LISTENING
                    relistenNonce++
                } else if (isPaused) {
                    phase = VoiceTurnPhase.PAUSED
                } else if (isMuted) {
                    phase = VoiceTurnPhase.MUTED
                }
            }
        }
    }

    // Reactive visual animations
    val smoothMicLevel by animateFloatAsState(
        targetValue = if (phase == VoiceTurnPhase.LISTENING) micLevel else 0f,
        animationSpec = spring(stiffness = 210f, dampingRatio = 0.85f),
        label = "speak_mic_rms"
    )
    val infinite = rememberInfiniteTransition(label = "voice_globe_anim")
    val pulseProgress by infinite.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(2000, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "orb_pulse"
    )
    val orbitAngle by infinite.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(8000, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "orb_orbit"
    )
    val wavePhase by infinite.animateFloat(
        initialValue = 0f,
        targetValue = (2.0 * PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(1500, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "globe_wave_phase"
    )

    val activeChar = resolvedCharacter
    val isCharacterCall = characterId != null
    val colorScheme = MaterialTheme.colorScheme
    val roleplayAccent = LocalRoleplayActionColor.current
    val primaryAccent = if (isCharacterCall) roleplayAccent else colorScheme.primary

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(colorScheme.background)
            .testTag(if (isCharacterCall) "character_call_screen" else "speak_mode_screen")
    ) {
        // Subtle monochrome (or character-accented) ambient sheen matching LocalMindTheme
        Canvas(modifier = Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            val activityBoost = when (phase) {
                VoiceTurnPhase.SPEAKING -> 0.14f + 0.08f * pulseProgress
                VoiceTurnPhase.LISTENING -> 0.10f + smoothMicLevel * 0.12f
                VoiceTurnPhase.THINKING -> 0.11f + 0.05f * pulseProgress
                VoiceTurnPhase.PREPARING -> 0.07f
                else -> 0.04f
            }

            drawRect(
                brush = Brush.radialGradient(
                    colors = listOf(
                        primaryAccent.copy(alpha = activityBoost),
                        colorScheme.onSurface.copy(alpha = activityBoost * 0.35f),
                        Color.Transparent
                    ),
                    center = Offset(w * 0.5f, h * 0.96f),
                    radius = w * 1.1f
                )
            )

            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        primaryAccent.copy(alpha = activityBoost * 0.65f),
                        Color.Transparent
                    ),
                    center = Offset(w * 0.5f, h * 0.46f),
                    radius = w * (0.46f + smoothMicLevel * 0.14f + 0.05f * pulseProgress)
                ),
                radius = w * 0.62f,
                center = Offset(w * 0.5f, h * 0.46f)
            )
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 14.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            // Minimal Top Bar matching Chat & Characters header pills
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    color = colorScheme.surfaceContainer,
                    shape = RoundedCornerShape(50),
                    border = BorderStroke(1.dp, colorScheme.outline),
                    modifier = Modifier.weight(1f, fill = false)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.GraphicEq,
                            contentDescription = null,
                            tint = primaryAccent,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = if (isCharacterCall) {
                                activeChar?.displayName?.ifBlank { activeChar.effectiveCharName } ?: "Character Call"
                            } else {
                                "Speak Mode"
                            },
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "· ${inferenceState.activeModel?.displayName ?: activeTtsModelName}",
                            style = MaterialTheme.typography.labelSmall,
                            color = colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                    }
                }

                Spacer(Modifier.width(8.dp))

                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(
                        onClick = onOpenTtsModelPicker,
                        modifier = Modifier.testTag("speak_mode_tts_picker_btn")
                    ) {
                        Icon(
                            imageVector = Icons.Default.RecordVoiceOver,
                            contentDescription = "Choose voice model",
                            tint = colorScheme.onSurface
                        )
                    }
                    IconButton(
                        onClick = onOpenSpeechSettings,
                        modifier = Modifier.testTag("speak_mode_speech_settings_btn")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Tune,
                            contentDescription = "Voice settings",
                            tint = colorScheme.onSurface
                        )
                    }
                }
            }

            // Center Reactive Orb / Character Portrait (No Visual Transcript)
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(22.dp)
                ) {
                    Box(
                        modifier = Modifier.size(220.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        ReactiveVoiceGlobe(
                            phase = phase,
                            micLevel = smoothMicLevel,
                            pulseProgress = pulseProgress,
                            orbitAngle = orbitAngle,
                            wavePhase = wavePhase,
                            drawInnerGlobe = !isCharacterCall,
                            primaryColor = primaryAccent,
                            secondaryColor = colorScheme.onSurfaceVariant,
                            surfaceAccent = colorScheme.surfaceContainerHigh,
                            backgroundColor = colorScheme.background
                        )

                        if (isCharacterCall) {
                            CharacterAvatarThumb(
                                name = activeChar?.displayName?.ifBlank { activeChar.effectiveCharName } ?: "Character",
                                avatarPath = activeChar?.avatarPath,
                                modifier = Modifier.size(134.dp)
                            )
                        }
                    }

                    if (isCharacterCall && activeChar != null) {
                        Text(
                            text = activeChar.displayName.ifBlank { activeChar.effectiveCharName },
                            style = MaterialTheme.typography.headlineSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    // Minimal single-status pill (never displays spoken transcript text)
                    Surface(
                        color = colorScheme.surfaceContainer,
                        shape = RoundedCornerShape(50),
                        border = BorderStroke(1.dp, colorScheme.outline),
                        modifier = Modifier.testTag("speak_mode_status_pill")
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            if (phase == VoiceTurnPhase.PREPARING || phase == VoiceTurnPhase.THINKING) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(13.dp),
                                    strokeWidth = 2.dp,
                                    color = primaryAccent
                                )
                            } else {
                                val dotColor = when (phase) {
                                    VoiceTurnPhase.LISTENING,
                                    VoiceTurnPhase.SPEAKING -> primaryAccent
                                    VoiceTurnPhase.PERMISSION_REQUIRED,
                                    VoiceTurnPhase.NO_MODEL -> colorScheme.onSurface
                                    else -> colorScheme.onSurfaceVariant.copy(alpha = 0.55f)
                                }
                                Box(
                                    modifier = Modifier
                                        .size(8.dp)
                                        .clip(CircleShape)
                                        .background(dotColor)
                                )
                            }
                            Text(
                                text = when {
                                    phase == VoiceTurnPhase.PREPARING && inferenceState.isLoading ->
                                        "Loading ${inferenceState.activeModel?.displayName ?: "model"}…"
                                    else -> phase.statusLabel
                                },
                                style = MaterialTheme.typography.labelLarge,
                                color = colorScheme.onSurface
                            )
                        }
                    }

                    // Actionable setup cards only when blocked by mic permission / missing model / error
                    AnimatedVisibility(
                        visible = !hasMicPermission || phase == VoiceTurnPhase.NO_MODEL || errorMessage != null,
                        enter = fadeIn(tween(180)),
                        exit = fadeOut(tween(150))
                    ) {
                        Surface(
                            color = colorScheme.surfaceContainer,
                            shape = RoundedCornerShape(18.dp),
                            border = BorderStroke(1.dp, colorScheme.outline),
                            modifier = Modifier
                                .widthIn(max = 330.dp)
                                .fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(16.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Text(
                                    text = when {
                                        !hasMicPermission -> "Allow microphone access so you can speak naturally."
                                        phase == VoiceTurnPhase.NO_MODEL -> "Download a local model in Models to start voice chat."
                                        else -> errorMessage.orEmpty()
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colorScheme.onSurfaceVariant,
                                    textAlign = TextAlign.Center
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    when {
                                        !hasMicPermission -> {
                                            Button(
                                                onClick = { micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO) },
                                                modifier = Modifier.testTag("speak_mode_allow_mic_btn")
                                            ) {
                                                Text("Allow Mic")
                                            }
                                        }
                                        phase == VoiceTurnPhase.NO_MODEL -> {
                                            Button(
                                                onClick = {
                                                    shutdownAndClose()
                                                    onGoToModels()
                                                },
                                                modifier = Modifier.testTag("speak_mode_browse_models_btn")
                                            ) {
                                                Text("Browse Models")
                                            }
                                        }
                                        else -> {
                                            TextButton(onClick = { errorMessage = null }) {
                                                Text("Dismiss")
                                            }
                                            Button(
                                                onClick = {
                                                    errorMessage = null
                                                    isPaused = false
                                                    isMuted = false
                                                    relistenNonce++
                                                }
                                            ) {
                                                Text("Retry")
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Bottom Controls Dock matching LocalMind surface containers
            Surface(
                color = colorScheme.surfaceContainer,
                shape = RoundedCornerShape(40.dp),
                border = BorderStroke(1.dp, colorScheme.outline),
                modifier = Modifier
                    .padding(bottom = 10.dp)
                    .testTag("speak_mode_controls_dock")
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(24.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    // Pause / Hold
                    Surface(
                        onClick = {
                            val nextPaused = !isPaused
                            isPaused = nextPaused
                            if (nextPaused) {
                                speechListener.cancelListening()
                                onStopGeneration()
                                onVoiceBargeIn()
                                turnInFlight = false
                                llmTurnFinished = false
                                phase = VoiceTurnPhase.PAUSED
                            } else {
                                errorMessage = null
                                relistenNonce++
                            }
                        },
                        shape = CircleShape,
                        color = if (isPaused) colorScheme.primary else colorScheme.surfaceContainerHigh,
                        border = if (isPaused) null else BorderStroke(1.dp, colorScheme.outline),
                        modifier = Modifier
                            .size(56.dp)
                            .testTag("speak_mode_pause_btn")
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = if (isPaused) Icons.Default.PlayArrow else Icons.Default.Pause,
                                contentDescription = if (isPaused) "Resume live conversation" else "Hold live conversation",
                                tint = if (isPaused) colorScheme.onPrimary else colorScheme.onSurface,
                                modifier = Modifier.size(26.dp)
                            )
                        }
                    }

                    // Primary Mic / Mute / Barge-In Interrupt Button
                    val micActive = !(isMuted || !hasMicPermission)
                    Surface(
                        onClick = {
                            if (!hasMicPermission) {
                                micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                return@Surface
                            }
                            if (turnInFlight || phase == VoiceTurnPhase.SPEAKING || phase == VoiceTurnPhase.THINKING) {
                                // Barge-in: immediately interrupt AI reply and listen to user
                                onStopGeneration()
                                onVoiceBargeIn()
                                turnInFlight = false
                                llmTurnFinished = false
                                isPaused = false
                                isMuted = false
                                errorMessage = null
                                relistenNonce++
                            } else {
                                isPaused = false
                                isMuted = !isMuted
                                if (isMuted) {
                                    speechListener.cancelListening()
                                    phase = VoiceTurnPhase.MUTED
                                } else {
                                    errorMessage = null
                                    relistenNonce++
                                }
                            }
                        },
                        shape = CircleShape,
                        color = if (micActive) colorScheme.primary else colorScheme.surfaceContainerHigh,
                        border = BorderStroke(
                            width = if (phase == VoiceTurnPhase.LISTENING) 2.dp else 1.dp,
                            color = if (micActive) colorScheme.primary else colorScheme.outline
                        ),
                        modifier = Modifier
                            .size(68.dp)
                            .testTag("speak_mode_mic_btn")
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = if (!micActive) Icons.Default.MicOff else Icons.Default.Mic,
                                contentDescription = when {
                                    turnInFlight || phase == VoiceTurnPhase.SPEAKING -> "Interrupt AI and speak"
                                    isMuted -> "Unmute microphone"
                                    else -> "Mute microphone"
                                },
                                tint = if (micActive) colorScheme.onPrimary else colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(30.dp)
                            )
                        }
                    }

                    // Hang Up / Exit Speak Mode
                    Surface(
                        onClick = { shutdownAndClose() },
                        shape = CircleShape,
                        color = colorScheme.surfaceContainerHighest,
                        border = BorderStroke(1.dp, colorScheme.outline),
                        modifier = Modifier
                            .size(56.dp)
                            .testTag("speak_mode_end_btn")
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = if (isCharacterCall) Icons.Default.CallEnd else Icons.Default.Close,
                                contentDescription = if (isCharacterCall) "End character call" else "Exit speak mode",
                                tint = colorScheme.onSurface,
                                modifier = Modifier.size(26.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ReactiveVoiceGlobe(
    phase: VoiceTurnPhase,
    micLevel: Float,
    pulseProgress: Float,
    orbitAngle: Float,
    wavePhase: Float,
    drawInnerGlobe: Boolean,
    primaryColor: Color,
    secondaryColor: Color,
    surfaceAccent: Color,
    backgroundColor: Color
) {
    Canvas(modifier = Modifier.fillMaxSize()) {
        // Keep the globe centered and calm—never earthquake-shake
        val cx = size.width / 2f
        val cy = size.height / 2f
        val maxR = size.minDimension / 2f

        val ringTint = when (phase) {
            VoiceTurnPhase.LISTENING,
            VoiceTurnPhase.SPEAKING,
            VoiceTurnPhase.THINKING -> primaryColor
            else -> secondaryColor
        }

        val activeScale = when (phase) {
            VoiceTurnPhase.LISTENING -> 0.68f + micLevel * 0.14f + pulseProgress * 0.03f
            VoiceTurnPhase.SPEAKING -> 0.74f + pulseProgress * 0.16f
            VoiceTurnPhase.THINKING -> 0.68f + pulseProgress * 0.07f
            else -> 0.64f
        }

        // Hearing mode: smooth inward-drawing sound ripples (sound entering the AI)
        if (phase == VoiceTurnPhase.LISTENING) {
            val inward1 = (wavePhase / (2f * PI.toFloat())) % 1f
            val inward2 = (inward1 + 0.5f) % 1f
            val hearingStrength = 0.28f + micLevel * 0.72f
            listOf(inward1, inward2).forEach { p ->
                val radiusScale = 0.92f - p * 0.44f
                val fadeAlpha = kotlin.math.sin(p * PI.toFloat()) * (0.14f + 0.30f * hearingStrength)
                drawCircle(
                    color = ringTint.copy(alpha = fadeAlpha),
                    radius = maxR * radiusScale,
                    center = Offset(cx, cy),
                    style = Stroke(width = (1.4f + micLevel * 1.4f).dp.toPx())
                )
            }
        }

        // Speaking mode: expanding outer wave ripples radiating from the AI
        if (phase == VoiceTurnPhase.SPEAKING) {
            val rippleProgress1 = (wavePhase / (2f * PI.toFloat())) % 1f
            val rippleProgress2 = (rippleProgress1 + 0.5f) % 1f
            listOf(rippleProgress1, rippleProgress2).forEach { rp ->
                drawCircle(
                    color = ringTint.copy(alpha = (1f - rp) * 0.38f),
                    radius = maxR * (0.50f + rp * 0.44f),
                    center = Offset(cx, cy),
                    style = Stroke(width = (2.2f * (1f - rp * 0.5f)).dp.toPx())
                )
            }
        }

        // Outer soft halo ring
        drawCircle(
            brush = Brush.sweepGradient(
                colors = listOf(
                    ringTint.copy(alpha = if (phase == VoiceTurnPhase.SPEAKING || phase == VoiceTurnPhase.LISTENING) 0.72f else 0.38f),
                    secondaryColor.copy(alpha = 0.26f),
                    ringTint.copy(alpha = if (phase == VoiceTurnPhase.SPEAKING || phase == VoiceTurnPhase.LISTENING) 0.72f else 0.38f)
                ),
                center = Offset(cx, cy)
            ),
            radius = maxR * activeScale,
            center = Offset(cx, cy),
            style = Stroke(width = if (phase == VoiceTurnPhase.LISTENING) (2.0f + micLevel * 1.2f).dp.toPx() else 2.2.dp.toPx())
        )

        // Secondary harmonic orbit ring
        val angleRad = Math.toRadians(orbitAngle.toDouble())
        val offsetCenter = Offset(
            cx + (cos(angleRad) * 4.5f).toFloat(),
            cy + (sin(angleRad) * 4.5f).toFloat()
        )
        drawCircle(
            color = secondaryColor.copy(alpha = 0.28f),
            radius = maxR * (activeScale - 0.10f).coerceAtLeast(0.42f),
            center = offsetCenter,
            style = Stroke(width = 1.2.dp.toPx())
        )

        if (drawInnerGlobe) {
            val globeRadius = maxR * when (phase) {
                VoiceTurnPhase.SPEAKING -> 0.46f + pulseProgress * 0.03f
                VoiceTurnPhase.LISTENING -> 0.45f + micLevel * 0.035f
                else -> 0.44f
            }

            // Soft outer glow directly around the round globe
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        ringTint.copy(alpha = if (phase == VoiceTurnPhase.SPEAKING) 0.26f else 0.14f + micLevel * 0.22f),
                        Color.Transparent
                    ),
                    center = Offset(cx, cy),
                    radius = globeRadius * 1.42f
                ),
                radius = globeRadius * 1.42f,
                center = Offset(cx, cy)
            )

            // Spherical monochrome body gradient (3D orb feel matching LocalMindTheme)
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        surfaceAccent,
                        backgroundColor.copy(alpha = 0.94f),
                        surfaceAccent.copy(alpha = 0.85f)
                    ),
                    center = Offset(cx - globeRadius * 0.28f, cy - globeRadius * 0.28f),
                    radius = globeRadius * 1.4f
                ),
                radius = globeRadius,
                center = Offset(cx, cy)
            )

            // Animated waves clipped strictly inside the round globe
            val globePath = Path().apply {
                addOval(
                    androidx.compose.ui.geometry.Rect(
                        left = cx - globeRadius,
                        top = cy - globeRadius,
                        right = cx + globeRadius,
                        bottom = cy + globeRadius
                    )
                )
            }

            clipPath(globePath) {
                val isSpeaking = phase == VoiceTurnPhase.SPEAKING
                val isListening = phase == VoiceTurnPhase.LISTENING
                val waveAmp = when {
                    isSpeaking -> globeRadius * (0.20f + 0.08f * pulseProgress)
                    phase == VoiceTurnPhase.THINKING -> globeRadius * 0.10f
                    isListening -> globeRadius * (0.04f + micLevel * 0.09f)
                    else -> globeRadius * 0.04f
                }

                // Back subtle wave layer inside globe
                val backWavePath = Path().apply {
                    val left = cx - globeRadius
                    val right = cx + globeRadius
                    val baseY = cy + globeRadius * 0.06f
                    moveTo(left, cy + globeRadius)
                    val steps = 36
                    for (i in 0..steps) {
                        val t = i / steps.toFloat()
                        val x = left + t * (right - left)
                        val y = baseY + sin(t * 2.4f * PI.toFloat() - wavePhase * 0.85f) * (waveAmp * 0.85f)
                        lineTo(x, y)
                    }
                    lineTo(right, cy + globeRadius)
                    close()
                }
                drawPath(
                    path = backWavePath,
                    color = secondaryColor.copy(alpha = if (isSpeaking) 0.26f else 0.14f)
                )

                // Front primary glowing liquid wave layer inside globe
                val frontWavePath = Path().apply {
                    val left = cx - globeRadius
                    val right = cx + globeRadius
                    val baseY = cy + globeRadius * 0.12f
                    moveTo(left, cy + globeRadius)
                    val steps = 36
                    for (i in 0..steps) {
                        val t = i / steps.toFloat()
                        val x = left + t * (right - left)
                        val y = baseY + sin(t * 3.0f * PI.toFloat() + wavePhase) * waveAmp
                        lineTo(x, y)
                    }
                    lineTo(right, cy + globeRadius)
                    close()
                }
                drawPath(
                    path = frontWavePath,
                    brush = Brush.verticalGradient(
                        colors = listOf(
                            ringTint.copy(alpha = if (isSpeaking) 0.62f else 0.22f + micLevel * 0.18f),
                            ringTint.copy(alpha = 0.10f)
                        ),
                        startY = cy - globeRadius * 0.25f,
                        endY = cy + globeRadius
                    )
                )

                if (isListening) {
                    // Calm attentive AI-hearing acoustic pickup bars centered in the globe
                    val barCount = 7
                    val barSpacing = globeRadius * 0.18f
                    val barWidth = 3.2.dp.toPx()
                    val startX = cx - ((barCount - 1) * barSpacing) / 2f
                    for (i in 0 until barCount) {
                        val distFromCenter = kotlin.math.abs(i - (barCount - 1) / 2f) / ((barCount - 1) / 2f)
                        val centerWeight = 1f - distFromCenter * 0.45f
                        val idleBreath = 0.5f + 0.5f * sin(wavePhase * 1.3f + i * 0.85f)
                        val voiceMotion = 0.5f + 0.5f * sin(wavePhase * 2.2f + i * 1.1f)
                        val barHalfHeight = globeRadius * (
                            (0.08f + idleBreath * 0.08f) +
                                (micLevel * 0.34f * (0.45f + 0.55f * voiceMotion))
                            ) * centerWeight
                        val bx = startX + i * barSpacing
                        drawLine(
                            color = ringTint.copy(alpha = 0.55f + micLevel * 0.40f),
                            start = Offset(bx, cy - barHalfHeight),
                            end = Offset(bx, cy + barHalfHeight),
                            strokeWidth = barWidth,
                            cap = androidx.compose.ui.graphics.StrokeCap.Round
                        )
                    }
                } else {
                    // Speaking / thinking / idle flowing wave crests
                    val crestPath = Path().apply {
                        val left = cx - globeRadius
                        val right = cx + globeRadius
                        val baseY = cy - globeRadius * 0.04f
                        val steps = 40
                        for (i in 0..steps) {
                            val t = i / steps.toFloat()
                            val x = left + t * (right - left)
                            val envelope = sin(t * PI.toFloat())
                            val y = baseY + sin(t * 3.2f * PI.toFloat() + wavePhase * 1.25f) * waveAmp * 1.15f * envelope
                            if (i == 0) moveTo(x, y) else lineTo(x, y)
                        }
                    }
                    drawPath(
                        path = crestPath,
                        color = ringTint.copy(alpha = if (isSpeaking) 0.92f else 0.45f),
                        style = Stroke(width = if (isSpeaking) 2.4.dp.toPx() else 1.6.dp.toPx())
                    )

                    val harmonicCrestPath = Path().apply {
                        val left = cx - globeRadius
                        val right = cx + globeRadius
                        val baseY = cy + globeRadius * 0.08f
                        val steps = 40
                        for (i in 0..steps) {
                            val t = i / steps.toFloat()
                            val x = left + t * (right - left)
                            val envelope = sin(t * PI.toFloat())
                            val y = baseY + cos(t * 2.5f * PI.toFloat() - wavePhase) * waveAmp * 0.85f * envelope
                            if (i == 0) moveTo(x, y) else lineTo(x, y)
                        }
                    }
                    drawPath(
                        path = harmonicCrestPath,
                        color = secondaryColor.copy(alpha = if (isSpeaking) 0.68f else 0.32f),
                        style = Stroke(width = 1.4.dp.toPx())
                    )
                }
            }

            // Crisp round globe border rim
            drawCircle(
                brush = Brush.linearGradient(
                    colors = listOf(
                        ringTint.copy(alpha = 0.82f),
                        secondaryColor.copy(alpha = 0.42f),
                        ringTint.copy(alpha = 0.62f)
                    ),
                    start = Offset(cx - globeRadius, cy - globeRadius),
                    end = Offset(cx + globeRadius, cy + globeRadius)
                ),
                radius = globeRadius,
                center = Offset(cx, cy),
                style = Stroke(width = 1.8.dp.toPx())
            )
        }
    }
}
