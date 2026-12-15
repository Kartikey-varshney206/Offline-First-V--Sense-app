package com.vsense.app

import android.content.Context
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.*

/** Single Main-thread voice state machine. I/O inference runs on IO; one wake restart job at a time. */
object Assistant {
    var transcript by mutableStateOf("")
    var reply by mutableStateOf("Say Hey Rubix or Hey V-Sense.")
    var mode by mutableStateOf("")
    var listening by mutableStateOf(false)
    var speechStatus by mutableStateOf("Wake listening is off")
    var pending by mutableStateOf<VoiceIntent?>(null)
    var wakeOn by mutableStateOf(false)
    var wakeArmed by mutableStateOf(false)
    var wakeChecking by mutableStateOf(false); private set
    var wakeDetections by mutableIntStateOf(0); private set
    private var checkTimer: Job? = null
    @Volatile private var awaitingWakeAck = false
    val voiceBusy get() = wakeChecking || awaitingWakeAck || listening || pending != null || inference?.isActive == true
    var sosCountdown by mutableIntStateOf(0)
    var sceneRequestRunning by mutableStateOf(false); private set
    var canReplayScene by mutableStateOf(false); private set
    private var lastSceneAnswer: String? = null
    var cameraFlipRequests by mutableIntStateOf(0)
    var settingsRequested by mutableStateOf(false)
    var radioSettingsRequested by mutableStateOf(false)
    var faceSettingsRequested by mutableStateOf(false)
    internal var faceCameraVisible = false
    internal var enrollingFace = false
    var checkingFace by mutableStateOf(false); private set
    private var stt: CommandSpeech? = null
    private var wakeListener: WakeListener? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var restart: Job? = null
    private var sos: Job? = null
    private var dictatingGuardian = false
    private var inference: Job? = null
    private var faceCheck: Job? = null
    private var radioResult: Job? = null
    private var pendingMailboxTargets: Set<String>? = null
    private var followUntil = 0L
    private var errors = 0
    private var epoch = 0L
    private var recognitionSession = 0L
    private fun parser() = IntentParser(Store.wakeWords)
    fun say(text: String) { reply = text; Tts.speak(text) }
    internal fun canAnnounceFace() = faceCameraVisible && !voiceBusy && !checkingFace && !dictatingGuardian &&
        sosCountdown == 0 && sos?.isActive != true && !Tts.isSpeaking()
    private fun recognizer(ctx: Context) = stt ?: Stt(ctx.applicationContext).also { stt = it }
    internal fun replaceCommandSpeechForTest(speech: CommandSpeech?) {
        recognitionSession++; stt?.stop(); stt = speech
    }
    fun reset(ctx: Context) {
        epoch++; setWake(ctx, false); sos?.cancel(); inference?.cancel(); faceCheck?.cancel(); radioResult?.cancel(); pending = null; dictatingGuardian = false
        pendingMailboxTargets = null
        sceneRequestRunning = false; canReplayScene = false; lastSceneAnswer = null
        sosCountdown = 0; transcript = ""; reply = "Say Hey Rubix or Hey V-Sense."; mode = ""; settingsRequested = false
        radioSettingsRequested = false
        faceSettingsRequested = false
        checkingFace = false
        Tts.stop()
    }
    fun tap(ctx: Context) {
        if (!Rbac.can(Store.currentUser?.role, Perm.USE_VOICE_ASSISTANT)) return
        if (wakeChecking) stopWakeCheck(ctx)
        recognitionSession++; restart?.cancel(); Tts.stop(); stt?.stop(); listening = false
        wakeArmed = false; wakeListener?.stop()
        followUntil = SystemClock.elapsedRealtime() + WakeFlow.COMMAND_WINDOW_MS
        restart = scope.launch { wakeListener?.stopAndAwait(); delay(700); listenOnce(ctx, false) }
    }
    fun setWake(ctx: Context, on: Boolean) {
        if (on && Store.currentUser?.role != Role.BLIND) return
        if (wakeOn == on && on) return
        recognitionSession++; wakeOn = on; restart?.cancel()
        if (on) { errors = 0; followUntil = 0; reply = "Say V-Sense or Rubix."; speechStatus = "Loading offline wake listener…"; wakeLoop(ctx) }
        else { checkTimer?.cancel(); wakeChecking = false; awaitingWakeAck = false; wakeListener?.stop(); wakeArmed = false; stt?.stop(); listening = false; speechStatus = "Wake listening is off" }
    }
    fun startWakeCheck(ctx: Context) {
        if (!wakeOn || Store.currentUser?.role != Role.BLIND) { reply = "Enable wake listening first."; return }
        if (pending != null || sosCountdown > 0 || inference?.isActive == true) { reply = "Finish or cancel the current action first."; return }
        recognitionSession++; restart?.cancel(); stt?.stop(); listening = false
        checkTimer?.cancel(); followUntil = 0; awaitingWakeAck = false
        wakeChecking = true; wakeDetections = 0; Tts.stop()
        reply = "Wake-only check: say V-Sense or Rubix ten times, pausing after each reply. No commands run."
        wakeLoop(ctx)
        checkTimer = scope.launch { delay(WakeFlow.TEST_WINDOW_MS); if (wakeChecking) stopWakeCheck(ctx) }
    }
    fun stopWakeCheck(ctx: Context) {
        if (!wakeChecking) return
        checkTimer?.cancel(); wakeChecking = false; recognitionSession++
        restart?.cancel(); wakeListener?.stop(); wakeArmed = false; Tts.stop(); followUntil = 0
        reply = "Wake check: $wakeDetections detections. Normal commands restored."
        if (wakeOn) wakeLoop(ctx)
    }
    private fun acknowledgeWake(ctx: Context) {
        recognitionSession++; stt?.stop(); listening = false; wakeArmed = false
        errors = 0; awaitingWakeAck = true
        followUntil = 0L
        speechStatus = "Acknowledging wake word…"
        android.util.Log.i("VSenseWake", "acknowledging wake; bounded command window opened")
        say(WakeFlow.ACKNOWLEDGEMENT)
        wakeLoop(ctx, 350)
    }
    private fun wakeLoop(ctx: Context, delayMs: Long = WakeFlow.REARM_MS) {
        restart?.cancel()
        if (!wakeOn || Store.currentUser?.role != Role.BLIND) return
        restart = scope.launch {
            wakeListener?.stopAndAwait(); wakeArmed = false
            delay(delayMs)
            val waitStart = SystemClock.elapsedRealtime()
            while (Tts.isSpeaking() || inference?.isActive == true) {
                if (awaitingWakeAck && SystemClock.elapsedRealtime() - waitStart >= WakeFlow.ACK_WAIT_MS) { Tts.stop(); break }
                delay(100)
            }
            if (awaitingWakeAck) followUntil = SystemClock.elapsedRealtime() + WakeFlow.COMMAND_WINDOW_MS
            awaitingWakeAck = false
            if (!wakeOn || Store.currentUser?.role != Role.BLIND || listening) return@launch
            val now = SystemClock.elapsedRealtime()
            if (pending != null && now > followUntil) { pending = null; say("Confirmation timed out. Nothing sent."); wakeLoop(ctx); return@launch }
            if (WakeFlow.commandWindow(now, followUntil, pending != null, sosCountdown > 0)) listenOnce(ctx, false)
            else armKeywords(ctx)
        }
    }
    private fun armKeywords(ctx: Context) {
        stt?.stop(); listening = false
        speechStatus = "Loading offline wake listener…"
        val detector = wakeListener ?: WakeListener(ctx.applicationContext).also { wakeListener = it }
        detector.start(onReady = {
            wakeArmed = true
            speechStatus = if (wakeChecking) "Wake-only check · continuously armed" else "Offline wake listener · continuously armed"
        }, onKeyword = {
            if (wakeChecking) {
                wakeDetections++
                speechStatus = "Wake-only check · continuously armed"
                say(WakeFlow.ACKNOWLEDGEMENT); Haptics.buzz(ctx, 60)
                android.util.Log.i("VSenseWake", "wake-only check detection=$wakeDetections")
            } else acknowledgeWake(ctx)
        }, onFailure = { error ->
            reply = error; setWake(ctx, false)
            ctx.stopService(android.content.Intent(ctx, VoiceService::class.java))
        }, repeatKeywords = wakeChecking)
    }
    private fun listenOnce(ctx: Context, requireWake: Boolean) {
        if (Store.currentUser?.role != Role.BLIND) return
        val session = ++recognitionSession
        val deadline = SystemClock.elapsedRealtime() + WakeFlow.recognitionLimit(SystemClock.elapsedRealtime(), followUntil)
        var readyAt = 0L
        var speechStarted = false
        listening = true
        speechStatus = "Starting phone speech…"
        recognizer(ctx).listen(onPartial = { text ->
            if (session == recognitionSession && listening) {
                if (text.isNotBlank()) speechStarted = true
                // A partial wake word can be the beginning of a complete command.
                // Wait for the final result before deciding whether to acknowledge it.
            }
        }, onResult = { text ->
            if (session != recognitionSession) return@listen
            listening = false; errors = 0
            speechStatus = "Command received"
            if (parser().hasWakeOnly(text)) {
                acknowledgeWake(ctx)
            } else { handle(ctx, text, requireWake); if (pending == null) followUntil = 0; if (wakeOn) wakeLoop(ctx) }
        }, onFail = { error ->
            if (session == recognitionSession) handleSpeechFailure(ctx, recognizer(ctx).lastFailure ?: SpeechFailure(SpeechFailureKind.TRANSIENT, error))
        }, onReady = {
            if (session != recognitionSession || !listening) return@listen
            readyAt = SystemClock.elapsedRealtime()
            speechStatus = "${recognizer(ctx).engineLabel} · Listening for your command"
            Haptics.buzz(ctx, 45)
        }, onSpeechStart = { speechStarted = true })
        val ticket = epoch
        // Enforce actual deadlines even when a vendor recognizer never completes.
        scope.launch {
            while (ticket == epoch && session == recognitionSession && listening) {
                val now = SystemClock.elapsedRealtime()
                if (now >= deadline || WakeFlow.idleExpired(readyAt, now, speechStarted)) {
                    recognitionSession++; stt?.stop(); listening = false
                    android.util.Log.i("VSenseWake", "command deadline released; speechStarted=$speechStarted")
                    handleSpeechFailure(ctx, SpeechFailure(SpeechFailureKind.SILENCE, "Command window ended. Tap or say the wake word again."))
                    break
                }
                delay(100)
            }
        }
    }
    private fun handleSpeechFailure(ctx: Context, failure: SpeechFailure) {
        listening = false
        if (!wakeOn) { speechStatus = "Phone speech stopped"; reply = failure.message; return }
        if (failure.kind == SpeechFailureKind.SILENCE) {
            errors = 0; followUntil = 0
            if (pending != null) { pending = null; say("Nothing sent. Say the wake word to try again.") }
            else reply = "No command heard. Say Rubix, wait for the listening vibration, then say your command."
            wakeLoop(ctx); return
        }
        val next = SpeechPolicy.recovery(failure, errors)
        errors = next.failures
        if (next.retry) {
            speechStatus = if (failure.kind == SpeechFailureKind.SILENCE) "Waiting for speech…" else "Phone speech reconnecting ($errors/3)…"
            // Silence is a normal idle wake session, not an error or a spoken warning.
            wakeLoop(ctx, next.delayMs)
        } else {
            reply = "${failure.message} Wake listening paused. Tap the microphone to retry."
            setWake(ctx, false)
            ctx.stopService(android.content.Intent(ctx, VoiceService::class.java))
        }
    }
    fun handle(ctx: Context, text: String, requireWake: Boolean) {
        if (wakeChecking) return // Explicit diagnostic mode cannot execute recognized actions.
        val clean = parser().stripWake(text, requireWake) ?: return
        transcript = text; val low = clean.trim().lowercase()
        if (low in listOf("cancel", "stop", "cancel emergency", "cancel sos")) {
            if (sosCountdown == 0 && sceneRequestRunning && (low == "cancel" || low == "stop")) {
                cancelScene(ctx)
                return
            }
            val cancellingMessage = pending != null || dictatingGuardian
            pending = null
            dictatingGuardian = false
            Tts.stop()
            if (sos?.isActive == true) cancelSos() else if (cancellingMessage) say("Cancelled.")
            if (wakeOn) wakeLoop(ctx)
            return
        }
        if (dictatingGuardian && SystemClock.elapsedRealtime() <= followUntil) {
            dictatingGuardian = false
            if (clean.isNotBlank()) confirmGuardian(ctx, NotifyGuardianIntent(clean))
            return
        }
        dictatingGuardian = false
        pending?.let { action ->
            when {
                Regex("^(no|cancel|stop|don't send|dont send)[.!]?$", RegexOption.IGNORE_CASE).matches(low) -> { pending = null; say("Cancelled.") }
                Regex("^(yes|yeah|send|confirm|ok|okay|yes send|yes please)[.!]?$", RegexOption.IGNORE_CASE).matches(low) -> { pending = null; execute(ctx, action) }
                else -> say("Say yes to send, or cancel.")
            }
            if (wakeOn) wakeLoop(ctx) else if (pending != null) waitForFollowUp(ctx)
            return
        }
        when (val intent = parser().parse(clean)) {
            is NotifyGuardianIntent -> confirmGuardian(ctx, intent)
            DictateGuardianIntent -> {
                dictatingGuardian = true
                say("What should I tell your guardian?")
                waitForFollowUp(ctx)
            }
            is WhatsAppIntent -> { pending = intent; say("Open WhatsApp for ${intent.contact}: ${intent.message}. Yes or cancel?"); waitForFollowUp(ctx) }
            SosIntent -> startSos(ctx)
            DescribeIntent -> describe(ctx, PromptPolicy.SCENE)
            RecognizeFaceIntent -> recognizeFace(ctx)
            FaceSettingsIntent -> { faceSettingsRequested = true; say("Known faces opened.") }
            ReplaySceneIntent -> if (canReplayScene) lastSceneAnswer?.let(::say) else say("There is no description to replay yet.")
            ReadIntent -> describe(ctx, PromptPolicy.OCR, slotOverride = "ocr")
            FlipCameraIntent -> { cameraFlipRequests++; say("Switching camera.") }
            SettingsIntent -> { settingsRequested = true; say("Settings opened.") }
            RadioSettingsIntent -> { radioSettingsRequested = true; say("Radio setup opened.") }
            PairIntent -> { settingsRequested = true; say("Guardian settings opened. Linking needs your explicit permission; no device is paired automatically.") }
            StopSharingIntent -> { ProfilePrefs.stopSharing(); say("Automatic guardian sharing stopped.") }
            is WhereIntent -> say(SpatialMemory.where(intent.obj))
            is AskIntent -> {
                val visual = Regex("^(what colou?r|what is this|what does this|how many .* (can you see|are visible))")
                    .containsMatchIn(intent.question)
                describe(ctx, intent.question, visual, if (visual) "vqa" else "general_chat")
            }
            is MapGoToIntent, is MapZoomIntent -> say("Map control is available in the guardian interface.")
            is UnknownIntent -> say("Try describe, read text, where is the chair, or notify my guardian.")
        }
    }

    private fun confirmGuardian(ctx: Context, intent: NotifyGuardianIntent) {
        val account = Mailbox.active?.takeIf { it.profile == Store.currentUser?.id }
        if (account == null) {
            say("Set up your Guardian mailbox once to send messages through nearby relays.")
            return
        }
        scope.launch {
            val available = Mailbox.linked(account)
            if (Store.currentUser?.id != account.profile || pending != null) return@launch
            if (available.isEmpty()) say("No guardians are linked. Open Guardian mailbox in settings.")
            else {
                pendingMailboxTargets = available.map { it.id }.toSet()
                pending = intent
                say("Send to ${available.joinToString { it.name }}: ${intent.message}. Yes or cancel?")
                waitForFollowUp(ctx)
            }
        }
    }

    private fun waitForFollowUp(ctx: Context) {
        restart?.cancel()
        followUntil = SystemClock.elapsedRealtime() + 20000
        restart = scope.launch { wakeListener?.stopAndAwait(); wakeArmed = false; delay(450); while (Tts.isSpeaking()) delay(150); if ((pending != null || dictatingGuardian) && !listening) listenOnce(ctx, false) }
    }
    fun confirmButton(ctx: Context, yes: Boolean) {
        val action = pending ?: return; pending = null
        stt?.stop(); listening = false
        if (yes) execute(ctx, action) else say("Cancelled.")
        if (wakeOn) wakeLoop(ctx)
    }
    private fun execute(ctx: Context, action: VoiceIntent) {
        when (action) {
            is NotifyGuardianIntent -> {
                val targets = pendingMailboxTargets
                pendingMailboxTargets = null
                val account = Mailbox.active?.takeIf { it.profile == Store.currentUser?.id }
                if (account == null || targets == null) say("Guardian mailbox is signed out. Message was not sent.")
                else scope.launch { queueGuardian(ctx, account, "MESSAGE", action.message, targets) }
            }
            is WhatsAppIntent -> say(WhatsApp.open(ctx, action.contact, action.message))
            else -> Unit
        }
    }
    fun startSos(ctx: Context) {
        if (!Rbac.can(Store.currentUser?.role, Perm.TRIGGER_SOS) || sos?.isActive == true) return
        if (wakeChecking) stopWakeCheck(ctx) // A deliberate emergency button must still work.
        sos = scope.launch {
            say("Emergency in five seconds. Say cancel to stop.")
            for (i in 5 downTo 1) { sosCountdown = i; delay(1000) }
            sosCountdown = 0; Haptics.buzz(ctx, 300)
            val account = Mailbox.active?.takeIf { it.profile == Store.currentUser?.id }
            if (account != null) queueGuardian(ctx, account, "SOS", "Emergency alert from ${account.name}")
            else say("Emergency alert could not be sent. No Guardian mailbox is set up.")
        }
        if (wakeOn) wakeLoop(ctx)
    }
    fun cancelSos() { if (sos?.isActive == true) { sos?.cancel(); sosCountdown = 0; say("Emergency cancelled.") } }

    private suspend fun queueGuardian(ctx: Context, session: MailboxSession, kind: String, text: String, only: Set<String>? = null) {
        try {
            val queued = Mailbox.enqueue(ctx, session, kind, text, only, radio = true)
            if (Store.currentUser?.id == session.profile) say(when {
                queued == 0 -> "No guardians are linked. Nothing was sent."
                !RadioLinks.canUseRadio(ctx) -> "Alert saved. Allow nearby device access in Radio files to send it."
                kind == "SOS" -> "Emergency alert queued for a nearby relay. Delivery is not confirmed."
                else -> "Message queued for a nearby relay. Delivery is not confirmed."
            })
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            if (Store.currentUser?.id == session.profile) say("Could not queue the alert. ${Mailbox.userError(error)}")
        }
    }
    fun cancelScene(ctx: Context) {
        if (!sceneRequestRunning) return
        inference?.cancel()
        radioResult?.cancel()
        Store.currentUser?.id?.let(RadioPackets::forget)
        sceneRequestRunning = false
        say("Scene description cancelled.")
        if (wakeOn) wakeLoop(ctx)
    }

    fun resumeRadioScene(ctx: Context, profile: String) {
        val request = RadioPackets.pending(profile) ?: return
        radioResult?.cancel()
        sceneRequestRunning = true
        radioResult = scope.launch {
            while (Store.currentUser?.id == profile && RadioPackets.pending(profile)?.id == request.id) {
                val result = withContext(Dispatchers.IO) { RadioPackets.description(profile, request) }
                if (result != null && Store.currentUser?.id == profile) {
                    while (voiceBusy || Tts.isSpeaking() || sosCountdown > 0) delay(300)
                    if (RadioPackets.pending(profile)?.id != request.id || Store.currentUser?.id != profile) break
                    RadioPackets.forget(profile)
                    finishScene(request.task, result.text,
                        if (result.source == "CLOUD_VIA_HUB") "Online AI via Hub" else "Local Hub via radio")
                    if (wakeOn) wakeLoop(ctx)
                    break
                }
                delay(1500)
            }
            sceneRequestRunning = false
            if (Store.currentUser?.id == profile && System.currentTimeMillis() / 1000 >= request.expires) {
                say("The request expired before the Hub replied.")
            }
        }
    }

    fun replayScene() {
        if (Store.currentUser?.role != Role.BLIND || voiceBusy || sosCountdown > 0) return
        lastSceneAnswer?.let(::say)
    }

    private fun finishScene(task: String, text: String, source: String) {
        val answer = if (task == "ocr") text else PromptPolicy.concise(text, PromptPolicy.SCENE_WORD_LIMIT)
        mode = source
        lastSceneAnswer = answer
        canReplayScene = true
        say(answer)
    }

    fun recognizeFace(ctx: Context) {
        val profile = Store.currentUser?.takeIf { it.role == Role.BLIND }?.id ?: return
        if (checkingFace || sosCountdown > 0 || enrollingFace) return
        val frame = FrameKeeper.recent(4_000)?.takeIf { faceCameraVisible }
        if (frame == null) { say("Open the camera and aim it at the person."); return }
        checkingFace = true
        faceCheck = scope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    val people = KnownFaces.entries(profile)
                    if (people.isEmpty()) "No known faces are saved. Open Known faces to add someone."
                    else {
                        val match = KnownFaces.match(KnownFaces.embedding(ctx, frame), people)
                        if (match == null) "I see a face. I can't confidently match it to someone you saved."
                        else "This looks like $match."
                    }
                }
                if (Store.currentUser?.id == profile && faceCameraVisible && sosCountdown == 0) say(result)
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (problem: Exception) {
                if (Store.currentUser?.id == profile && faceCameraVisible && sosCountdown == 0) {
                    say((problem as? KnownFaces.CaptureProblem)?.message ?: "Face recognition is unavailable. Try again.")
                }
            } finally {
                checkingFace = false
            }
        }
    }

    fun describe(ctx: Context, prompt: String, useImage: Boolean = true, slotOverride: String? = null) {
        val user = Store.currentUser ?: return
        if (user.role != Role.BLIND) return
        if (enrollingFace && useImage) { say("Finish face enrollment before asking for a scene description."); return }
        if (wakeChecking) stopWakeCheck(ctx)
        if (inference?.isActive == true) return
        val frame = if (useImage) FrameKeeper.recent(10_000) else null
        if (useImage && frame == null) { say("No recent camera image. Return to the camera first."); return }
        if (frame?.tooDark == true) { say("The camera view is too dark. Try better lighting or uncover the camera."); return }
        val slot = slotOverride ?: if (useImage) "scene_description" else "general_chat"
        if (RadioPackets.pending(user.id) != null) {
            say("A request is already queued. Say cancel to replace it.")
            return
        }
        val jpeg = frame?.sceneJpeg
        reply = "Preparing the request…"
        sceneRequestRunning = true
        val offlineOnly = Store.offlineOnly
        inference = scope.launch {
            val direct = if (!offlineOnly) withContext(Dispatchers.IO) {
                AiClient.askDirect(ctx, user.id, slot, prompt, jpeg)
            } else null
            ensureActive()
            if (Store.currentUser?.id != user.id) return@launch
            if (direct?.result?.ok == true && !Store.offlineOnly) {
                while (sosCountdown > 0 || sos?.isActive == true) delay(200)
                if (Store.currentUser?.id != user.id) return@launch
                if (!Store.offlineOnly) {
                    sceneRequestRunning = false
                    finishScene(slot, direct.result.text, "${direct.provider} directly from phone")
                    if (wakeOn) wakeLoop(ctx)
                    return@launch
                }
            }
            reply = if (direct != null) "Online AI couldn't reply. Trying the Hub by radio…" else "Preparing a Wi-Fi Direct request…"
            val problem = when {
                RadioPackets.enrollment(user.id) == null -> "Set up your Hub once in Radio files."
                RadioPackets.preferredRelay(user.id) == null -> "Choose your nearby relay once in Radio files."
                RadioLinks.missingPermissions(ctx).isNotEmpty() -> "Allow nearby device access once in Radio files."
                else -> null
            }
            if (problem != null) {
                sceneRequestRunning = false
                say(problem)
            } else {
                val result = withContext(Dispatchers.IO) {
                    ensureActive()
                    runCatching { RadioPackets.createScene(user.id, jpeg, prompt, offlineOnly || Store.offlineOnly, slot) }
                }
                if (Store.currentUser?.id != user.id) return@launch
                result.onSuccess {
                    RadioSessionService.start(ctx)
                    resumeRadioScene(ctx, user.id)
                    val relay = RadioPackets.relayName(user.id) ?: "your relay"
                    say(if (RadioLinks.connectedRelay) "Sending through $relay. I’ll read the reply when it arrives."
                        else "Request queued. I’ll send it when $relay is nearby and read the reply when it arrives.")
                }.onFailure {
                    sceneRequestRunning = false
                    say(it.message ?: "Could not queue the request.")
                }
            }
            if (wakeOn) wakeLoop(ctx)
        }
    }
}
