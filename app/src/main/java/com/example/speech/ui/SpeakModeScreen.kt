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
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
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
        animationSpec = spring(stiffness = 380f),
        label = "speak_mic_rms"
    )
    val infinite = rememberInfiniteTransition(label = "gemini_aura")
    val pulseProgress by infinite.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(2200, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "orb_pulse"
    )
    val orbitAngle by infinite.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(9000, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "orb_orbit"
    )

    val activeChar = resolvedCharacter
    val isCharacterCall = characterId != null

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF03050B))
            .testTag(if (isCharacterCall) "character_call_screen" else "speak_mode_screen")
    ) {
        // Gemini Live bottom-up cosmic sapphire/violet/cyan atmospheric glow
        Canvas(modifier = Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            val activityBoost = when (phase) {
                VoiceTurnPhase.SPEAKING -> 0.42f + 0.18f * pulseProgress
                VoiceTurnPhase.LISTENING -> 0.28f + smoothMicLevel * 0.34f
                VoiceTurnPhase.THINKING -> 0.32f + 0.12f * pulseProgress
                VoiceTurnPhase.PREPARING -> 0.20f
                else -> 0.12f
            }

            drawRect(
                brush = Brush.radialGradient(
                    colors = listOf(
                        Color(0xFF2563EB).copy(alpha = activityBoost),
                        Color(0xFF1D4ED8).copy(alpha = activityBoost * 0.55f),
                        Color.Transparent
                    ),
                    center = Offset(w * 0.5f, h * 0.96f),
                    radius = w * 1.15f
                )
            )

            val centerGlowColor = when (phase) {
                VoiceTurnPhase.SPEAKING -> Color(0xFF60A5FA)
                VoiceTurnPhase.THINKING -> Color(0xFF818CF8)
                VoiceTurnPhase.LISTENING -> Color(0xFF38BDF8)
                else -> Color(0xFF475569)
            }
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        centerGlowColor.copy(alpha = activityBoost * 0.55f),
                        Color.Transparent
                    ),
                    center = Offset(w * 0.5f, h * 0.46f),
                    radius = w * (0.48f + smoothMicLevel * 0.16f + 0.06f * pulseProgress)
                ),
                radius = w * 0.65f,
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
            // Minimal Top Bar: session badge + TTS voice/model controls
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    color = Color(0xFF0E1424).copy(alpha = 0.86f),
                    shape = RoundedCornerShape(50),
                    border = BorderStroke(1.dp, Color.White.copy(alpha = 0.12f)),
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
                            tint = Color(0xFF60A5FA),
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = if (isCharacterCall) {
                                activeChar?.displayName?.ifBlank { activeChar.effectiveCharName } ?: "Character Call"
                            } else {
                                "Live"
                            },
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = Color.White,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "· ${inferenceState.activeModel?.displayName ?: activeTtsModelName}",
                            style = MaterialTheme.typography.labelSmall,
                            color = Color.White.copy(alpha = 0.62f),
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
                            tint = Color.White.copy(alpha = 0.85f)
                        )
                    }
                    IconButton(
                        onClick = onOpenSpeechSettings,
                        modifier = Modifier.testTag("speak_mode_speech_settings_btn")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Tune,
                            contentDescription = "Voice settings",
                            tint = Color.White.copy(alpha = 0.85f)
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
                        ReactiveVoiceAuraRings(
                            phase = phase,
                            micLevel = smoothMicLevel,
                            pulseProgress = pulseProgress,
                            orbitAngle = orbitAngle,
                            drawInnerSpark = !isCharacterCall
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
                            color = Color.White,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    // Minimal single-status pill (never displays spoken transcript text)
                    Surface(
                        color = Color(0xFF0E1424).copy(alpha = 0.82f),
                        shape = RoundedCornerShape(50),
                        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.14f)),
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
                                    color = Color(0xFF60A5FA)
                                )
                            } else {
                                val dotColor = when (phase) {
                                    VoiceTurnPhase.LISTENING -> Color(0xFF38BDF8)
                                    VoiceTurnPhase.SPEAKING -> Color(0xFF60A5FA)
                                    VoiceTurnPhase.PERMISSION_REQUIRED, VoiceTurnPhase.NO_MODEL -> Color(0xFFF59E0B)
                                    else -> Color.White.copy(alpha = 0.45f)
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
                                color = Color.White.copy(alpha = 0.92f)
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
                            color = Color(0xFF111827).copy(alpha = 0.94f),
                            shape = RoundedCornerShape(18.dp),
                            border = BorderStroke(1.dp, Color.White.copy(alpha = 0.14f)),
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
                                    color = Color.White.copy(alpha = 0.86f),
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
                                                Text("Dismiss", color = Color.White.copy(alpha = 0.78f))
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

            // Bottom Gemini Live Controls Dock
            Surface(
                color = Color(0xFF0E1424).copy(alpha = 0.88f),
                shape = RoundedCornerShape(40.dp),
                border = BorderStroke(1.dp, Color.White.copy(alpha = 0.12f)),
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
                        color = if (isPaused) Color(0xFF2563EB) else Color(0xFF1A2236),
                        modifier = Modifier
                            .size(56.dp)
                            .testTag("speak_mode_pause_btn")
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = if (isPaused) Icons.Default.PlayArrow else Icons.Default.Pause,
                                contentDescription = if (isPaused) "Resume live conversation" else "Hold live conversation",
                                tint = Color.White,
                                modifier = Modifier.size(26.dp)
                            )
                        }
                    }

                    // Primary Mic / Mute / Barge-In Interrupt Button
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
                        color = when {
                            turnInFlight || phase == VoiceTurnPhase.SPEAKING -> Color(0xFF2563EB)
                            isMuted || !hasMicPermission -> Color(0xFF2B2230)
                            else -> Color(0xFF1D4ED8)
                        },
                        border = BorderStroke(
                            width = 2.dp,
                            color = if (phase == VoiceTurnPhase.LISTENING) Color(0xFF7DD3FC) else Color.White.copy(alpha = 0.22f)
                        ),
                        modifier = Modifier
                            .size(68.dp)
                            .testTag("speak_mode_mic_btn")
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = if (isMuted || !hasMicPermission) Icons.Default.MicOff else Icons.Default.Mic,
                                contentDescription = when {
                                    turnInFlight || phase == VoiceTurnPhase.SPEAKING -> "Interrupt AI and speak"
                                    isMuted -> "Unmute microphone"
                                    else -> "Mute microphone"
                                },
                                tint = Color.White,
                                modifier = Modifier.size(30.dp)
                            )
                        }
                    }

                    // Hang Up / Exit Speak Mode
                    Surface(
                        onClick = { shutdownAndClose() },
                        shape = CircleShape,
                        color = Color(0xFFDC2626),
                        modifier = Modifier
                            .size(56.dp)
                            .testTag("speak_mode_end_btn")
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = if (isCharacterCall) Icons.Default.CallEnd else Icons.Default.Close,
                                contentDescription = if (isCharacterCall) "End character call" else "Exit speak mode",
                                tint = Color.White,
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
private fun ReactiveVoiceAuraRings(
    phase: VoiceTurnPhase,
    micLevel: Float,
    pulseProgress: Float,
    orbitAngle: Float,
    drawInnerSpark: Boolean
) {
    Canvas(modifier = Modifier.fillMaxSize()) {
        val cx = size.width / 2f
        val cy = size.height / 2f
        val maxR = size.minDimension / 2f

        val activeScale = when (phase) {
            VoiceTurnPhase.LISTENING -> 0.72f + micLevel * 0.24f + pulseProgress * 0.04f
            VoiceTurnPhase.SPEAKING -> 0.76f + pulseProgress * 0.16f
            VoiceTurnPhase.THINKING -> 0.68f + pulseProgress * 0.08f
            else -> 0.66f
        }

        val primaryColor = when (phase) {
            VoiceTurnPhase.LISTENING -> Color(0xFF38BDF8)
            VoiceTurnPhase.SPEAKING -> Color(0xFF60A5FA)
            VoiceTurnPhase.THINKING -> Color(0xFF818CF8)
            else -> Color(0xFF64748B)
        }
        val secondaryColor = when (phase) {
            VoiceTurnPhase.SPEAKING -> Color(0xFF34D399)
            VoiceTurnPhase.LISTENING -> Color(0xFF818CF8)
            else -> Color(0xFF3B82F6)
        }

        // Outer soft halo ring
        drawCircle(
            brush = Brush.sweepGradient(
                colors = listOf(
                    primaryColor.copy(alpha = 0.65f),
                    secondaryColor.copy(alpha = 0.45f),
                    primaryColor.copy(alpha = 0.65f)
                ),
                center = Offset(cx, cy)
            ),
            radius = maxR * activeScale,
            center = Offset(cx, cy),
            style = Stroke(width = 3.dp.toPx())
        )

        // Secondary harmonic ring
        val angleRad = Math.toRadians(orbitAngle.toDouble())
        val offsetCenter = Offset(
            cx + (cos(angleRad) * 6f).toFloat(),
            cy + (sin(angleRad) * 6f).toFloat()
        )
        drawCircle(
            color = secondaryColor.copy(alpha = 0.34f),
            radius = maxR * (activeScale - 0.10f).coerceAtLeast(0.4f),
            center = offsetCenter,
            style = Stroke(width = 1.5.dp.toPx())
        )

        if (drawInnerSpark) {
            // Core luminous orb
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        primaryColor.copy(alpha = 0.42f),
                        Color(0xFF1E3A8A).copy(alpha = 0.24f),
                        Color.Transparent
                    ),
                    center = Offset(cx, cy),
                    radius = maxR * 0.54f
                ),
                radius = maxR * 0.54f,
                center = Offset(cx, cy)
            )

            // 4-point Gemini-inspired star at center
            val starRadius = maxR * (0.28f + micLevel * 0.08f + if (phase == VoiceTurnPhase.SPEAKING) pulseProgress * 0.05f else 0f)
            val innerCurve = starRadius * 0.24f
            val starPath = Path().apply {
                moveTo(cx, cy - starRadius)
                quadraticTo(cx + innerCurve, cy - innerCurve, cx + starRadius, cy)
                quadraticTo(cx + innerCurve, cy + innerCurve, cx, cy + starRadius)
                quadraticTo(cx - innerCurve, cy + innerCurve, cx - starRadius, cy)
                quadraticTo(cx - innerCurve, cy - innerCurve, cx, cy - starRadius)
                close()
            }
            drawPath(
                path = starPath,
                brush = Brush.linearGradient(
                    colors = listOf(
                        Color(0xFF60A5FA),
                        Color(0xFF38BDF8),
                        Color(0xFF34D399)
                    ),
                    start = Offset(cx - starRadius, cy - starRadius),
                    end = Offset(cx + starRadius, cy + starRadius)
                )
            )
        }
    }
}
