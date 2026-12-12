package dev.mentaschannel.justvoice.voice;

import dev.mentaschannel.justvoice.JustVoiceChat;
import dev.mentaschannel.justvoice.client.text.MiniMessageText;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Owns the client's temporary voice invitation, room session, roster and PTT capture.
 * Receiving an invitation immediately starts a room connection when local voice is
 * enabled; otherwise the token remains pending for a later manual join. The token is
 * memory-only.
 */
public final class VoiceSessionManager {
    private static final Logger LOGGER = LoggerFactory.getLogger("justvoice");
    private static final long SPEAKER_FADE_START_NANOS = TimeUnit.MILLISECONDS.toNanos(1_100);
    private static final long SPEAKER_FADE_DURATION_NANOS = TimeUnit.MILLISECONDS.toNanos(400);
    private static final long SPEAKER_VISIBLE_NANOS = SPEAKER_FADE_START_NANOS + SPEAKER_FADE_DURATION_NANOS;
    private static final long ROSTER_REFRESH_NANOS = TimeUnit.SECONDS.toNanos(5);
    private static final int MAX_VISIBLE_SPEAKERS = 5;
    private static final long MICROPHONE_TEST_PEER_ID = Long.MIN_VALUE;
    private static final long[] RECONNECT_DELAYS_SECONDS = {1, 2, 4, 8, 15, 30};

    public record SpeakerHudEntry(
            long peerId,
            String name,
            String skinName,
            int color,
            boolean self,
            boolean muted,
            float inputLevel,
            long lastActiveAtNanos
    ) {
        public float opacity(long nowNanos) {
            long age = Math.max(0L, nowNanos - lastActiveAtNanos);
            if (age <= SPEAKER_FADE_START_NANOS) {
                return 1.0f;
            }
            return Math.max(0.0f,
                    1.0f - (age - SPEAKER_FADE_START_NANOS) / (float) SPEAKER_FADE_DURATION_NANOS);
        }
    }

    private final VoiceClientConfig config;
    private final VoiceSettings settings;
    private final AtomicReference<QuicVoiceClient> connection = new AtomicReference<>();
    private final ConcurrentHashMap<Long, VoicePeerProfile> peerProfiles = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Long, Long> lastVoiceAtNanos = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Long, Float> peerLevels = new ConcurrentHashMap<>();
    private final AtomicInteger microphoneTestSequence = new AtomicInteger();

    private volatile AudioPlayback playback;
    private volatile MicrophoneCapture microphone;
    private volatile MicrophoneCapture microphoneTestCapture;
    private volatile AudioPlayback microphoneTestPlayback;
    private volatile float microphoneTestLevel;
    private volatile boolean pushToTalkDown;
    private volatile boolean microphoneUnavailable;
    private volatile float microphoneLevel;
    private volatile long lastRosterRequestNanos;
    private volatile String pendingToken;
    private long generation;
    private int reconnectAttempts;
    private long nextReconnectAtNanos;
    private boolean reconnectNoticeSent;
    private boolean hasConnectedBefore;
    // Serialize transport shutdowns so a new JOIN cannot race the previous LEAVE.
    private CompletableFuture<Void> pendingTransportClose = CompletableFuture.completedFuture(null);

    public VoiceSessionManager(
            VoiceClientConfig config,
            VoiceSettings settings
    ) {
        this.config = config;
        this.settings = settings;
    }

    /**
     * Stores a received token and immediately joins when local voice is enabled.
     * With local voice disabled, it only replaces the pending invitation.
     */
    public synchronized void invite(String token) {
        // Replacing an invitation invalidates any connection attempt using the old token.
        generation++;
        closeResources();
        pendingToken = token;
        pushToTalkDown = false;
        microphoneUnavailable = false;
        microphoneLevel = 0.0f;
        reconnectAttempts = 0;
        nextReconnectAtNanos = 0L;
        reconnectNoticeSent = false;
        hasConnectedBefore = false;

        JustVoiceChat.info("message.justvoice.got_invite");
        if (!settings.isEnabled()) {
            JustVoiceChat.warn("message.justvoice.token_saved_disabled");
            return;
        }
        join();
    }

    private synchronized void connectWithCredentials(VoiceCredentials credentials, boolean reconnecting) {
        // Wait until the previous QUIC transport has finished sending LEAVE and closing.
        // This is especially important during JustMC instance handoffs, where the
        // Minecraft play connection stays alive and a new invitation arrives quickly.
        CompletableFuture<Void> previousClose = closeResources();
        long currentGeneration = ++generation;
        microphoneUnavailable = false;
        microphoneLevel = 0.0f;
        lastRosterRequestNanos = 0L;
        nextReconnectAtNanos = 0L;

        if (reconnecting && !reconnectNoticeSent) {
            JustVoiceChat.warn("message.justvoice.reconnecting");
            reconnectNoticeSent = true;
        }

        previousClose.thenRun(() ->
                Thread.ofVirtual().name("just-voice-connect").start(
                        () -> connect(currentGeneration, credentials)
                )
        );
    }

    private void connect(long expectedGeneration, VoiceCredentials credentials) {
        QuicVoiceClient candidate = new QuicVoiceClient(
                credentials,
                this::receiveVoicePacket,
                this::handlePeerProfile,
                this::handlePeerLeft,
                this::handleRosterSnapshot,
                message -> handleTransportError(expectedGeneration, message)
        );

        synchronized (this) {
            if (expectedGeneration != generation || !settings.isEnabled()) {
                candidate.close();
                return;
            }
            connection.set(candidate);
        }

        long connectStartedAtNanos = System.nanoTime();
        try {
            LOGGER.info("Starting QUIC connection to {}:{}.", credentials.host(), credentials.port());
            candidate.connect();
            LOGGER.info("QUIC transport connected in {} ms; waiting for JOINED.",
                    TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - connectStartedAtNanos));
            synchronized (this) {
                if (expectedGeneration != generation || connection.get() != candidate) {
                    candidate.close();
                    return;
                }
                playback = createPlayback();
                playback.start();
                LOGGER.info("Just Voice session is ready ({} ms).",
                        TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - connectStartedAtNanos));
                boolean restored = hasConnectedBefore;
                hasConnectedBefore = true;
                reconnectAttempts = 0;
                nextReconnectAtNanos = 0L;
                reconnectNoticeSent = false;
                JustVoiceChat.successfully(
                        restored ? "message.justvoice.reconnected" : "message.justvoice.connected"
                );
                lastRosterRequestNanos = System.nanoTime();
                updateMicrophone();
            }
        } catch (Exception exception) {
            synchronized (this) {
                if (expectedGeneration == generation && connection.compareAndSet(candidate, null)) {
                    closeAudio();
                    peerProfiles.clear();
                    lastVoiceAtNanos.clear();
                    peerLevels.clear();
                    LOGGER.warn("Could not connect to Just Voice server after {} ms.",
                            TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - connectStartedAtNanos),
                            exception);
                    scheduleReconnect();
                }
            }
            candidate.close();
        }
    }

    private AudioPlayback createPlayback() {
        return new AudioPlayback(
                this::markSpeakerActivity,
                this::setPeerLevel,
                peerId -> {
                    VoicePeerProfile profile = peerProfiles.get(peerId);
                    return profile == null ? "" : profile.name();
                },
                settings
        );
    }

    private void markSpeakerActivity(long peerId) {
        lastVoiceAtNanos.put(peerId, System.nanoTime());
    }

    private void setPeerLevel(Long peerId, Float level) {
        if (peerId != null) {
            peerLevels.put(peerId, level == null ? 0.0f : Math.clamp(level, 0.0f, 1.0f));
        }
    }

    private void receiveVoicePacket(IncomingVoiceFrame frame) {
        // Mark packet activity before decoding so the overhead microphone icon
        // also works for quiet speech and does not depend on an RMS threshold.
        lastVoiceAtNanos.put(frame.peerId(), System.nanoTime());
        AudioPlayback currentPlayback = playback;
        if (currentPlayback != null) {
            currentPlayback.enqueue(frame);
        }
    }

    /**
     * PEER_PROFILE is an upsert: it announces joins and updates existing
     * participants (for example, when the world changes their presentation color).
     * Replacing by peer ID updates HUD/overhead colors without duplicating join notices.
     */
    private void handlePeerProfile(VoicePeerProfile profile) {
        VoicePeerProfile previous = peerProfiles.put(profile.peerId(), profile);
        notifySelfMuteStatus(previous, profile);
        if (previous == null && !isSelfPeer(profile.peerId())) {
            JustVoiceChat.joined(MiniMessageText.parse(profile.visibleName()));
        } else if (previous != null && previous.rgbColor() != profile.rgbColor()) {
            LOGGER.debug("Updated voice presentation metadata for {}", profile.visibleName());
        }
    }

    private void notifySelfMuteStatus(VoicePeerProfile previous, VoicePeerProfile updated) {
        if (!isSelfPeer(updated.peerId())) {
            return;
        }

        if (previous == null) {
            if (updated.muted()) {
                lastVoiceAtNanos.remove(updated.peerId());
                JustVoiceChat.warn("message.justvoice.server_muted");
            }
            return;
        }

        if (previous.muted() == updated.muted()) {
            return;
        }
        if (updated.muted()) {
            lastVoiceAtNanos.remove(updated.peerId());
            JustVoiceChat.warn("message.justvoice.server_muted");
        } else {
            JustVoiceChat.successfully("message.justvoice.server_unmuted");
        }
    }

    /** Atomically replaces the known list without announcing existing room members as new joins. */
    private void handleRosterSnapshot(List<VoicePeerProfile> snapshot) {
        Set<Long> incomingIds = ConcurrentHashMap.newKeySet();
        for (VoicePeerProfile profile : snapshot) {
            incomingIds.add(profile.peerId());
        }

        for (Long oldPeerId : List.copyOf(peerProfiles.keySet())) {
            if (!incomingIds.contains(oldPeerId)) {
                peerProfiles.remove(oldPeerId);
                lastVoiceAtNanos.remove(oldPeerId);
                peerLevels.remove(oldPeerId);
                AudioPlayback currentPlayback = playback;
                if (currentPlayback != null) {
                    currentPlayback.removePeer(oldPeerId);
                }
            }
        }
        for (VoicePeerProfile profile : snapshot) {
            VoicePeerProfile previous = peerProfiles.put(profile.peerId(), profile);
            notifySelfMuteStatus(previous, profile);
        }
    }

    private void handlePeerLeft(Long peerId) {
        VoicePeerProfile removed = peerProfiles.remove(peerId);
        lastVoiceAtNanos.remove(peerId);
        peerLevels.remove(peerId);
        AudioPlayback currentPlayback = playback;
        if (currentPlayback != null) currentPlayback.removePeer(peerId);
        if (removed != null) JustVoiceChat.left(MiniMessageText.parse(removed.visibleName()));
    }

    private synchronized void handleTransportError(long expectedGeneration, String message) {
        if (expectedGeneration != generation || connection.get() == null) return;
        String sanitized = sanitizeServerMessage(message);
        LOGGER.warn("Just Voice connection ended: {}", sanitized);
        stopMicrophone();
        closeAudio();
        QuicVoiceClient failedConnection = connection.getAndSet(null);
        peerProfiles.clear();
        lastVoiceAtNanos.clear();
        peerLevels.clear();

        if (isExpiredTokenError(sanitized)) {
            pendingToken = null;
            resetReconnectState();
            JustVoiceChat.error("message.justvoice.invitation_expired");
        } else {
            scheduleReconnect();
        }

        if (failedConnection != null) {
            Thread.ofVirtual().name("just-voice-disconnect").start(failedConnection::close);
        }
    }

    private synchronized void handleMicrophoneError(long expectedGeneration, String message) {
        if (expectedGeneration != generation) return;
        microphoneUnavailable = true;
        LOGGER.warn("Just Voice microphone unavailable: {}", sanitizeServerMessage(message));
        stopMicrophone();
        JustVoiceChat.error("message.justvoice.microphone_unavailable");
    }

    private void sendMicrophoneFrame(byte[] frame) {
        QuicVoiceClient current = connection.get();
        if (current == null) return;
        current.sendVoice(frame);
        if (!isServerMuted() && current.isTransmittingVoice() && microphoneLevel >= 0.03f)
            lastVoiceAtNanos.put(current.selfPeerId(), System.nanoTime());
    }

    private void setMicrophoneLevel(Float level) {
        microphoneLevel = level == null ? 0.0f : Math.clamp(level, 0.0f, 1.0f);
    }

    public synchronized void setPushToTalk(boolean down) {
        if (down != pushToTalkDown) microphoneUnavailable = false;
        pushToTalkDown = down;
        updateMicrophone();
    }

    private void updateMicrophone() {
        QuicVoiceClient current = connection.get();
        boolean shouldCapture = microphoneTestCapture == null
                && settings.isEnabled()
                && pushToTalkDown
                && current != null
                && current.isJoined();

        if (!shouldCapture) {
            stopMicrophone();
            return;
        }
        if (microphoneUnavailable || microphone != null) return;

        long currentGeneration = generation;
        microphone = new MicrophoneCapture(
                this::sendMicrophoneFrame,
                message -> handleMicrophoneError(currentGeneration, message),
                this::setMicrophoneLevel,
                settings
        );
        microphone.start();
    }

    public synchronized void tick() {
        QuicVoiceClient current = connection.get();
        long now = System.nanoTime();

        if (current == null) {
            if (settings.isEnabled()
                    && pendingToken != null
                    && nextReconnectAtNanos != 0L
                    && now >= nextReconnectAtNanos) {
                connectPendingToken(true);
            }
            return;
        }

        if (!current.isJoined()) return;
        if (!current.isTransportConnected()) {
            handleTransportError(generation, "voice transport is no longer connected");
            return;
        }
        if (now - lastRosterRequestNanos >= ROSTER_REFRESH_NANOS) {
            lastRosterRequestNanos = now;
            current.requestRoster();
        }

        lastVoiceAtNanos.entrySet().removeIf(entry -> {
            boolean expired = now - entry.getValue() > TimeUnit.SECONDS.toNanos(3);
            if (expired) {
                peerLevels.remove(entry.getKey());
            }
            return expired;
        });
    }

    public List<SpeakerHudEntry> getActiveSpeakers() {
        long now = System.nanoTime();
        QuicVoiceClient current = connection.get();
        long selfId = current == null ? Long.MIN_VALUE : current.selfPeerId();
        List<SpeakerHudEntry> result = new ArrayList<>();

        lastVoiceAtNanos.forEach((peerId, lastActive) -> {
            if (now - lastActive > SPEAKER_VISIBLE_NANOS) {
                return;
            }
            VoicePeerProfile profile = peerProfiles.get(peerId);
            if (profile == null || (peerId == selfId && profile.muted())) {
                return;
            }
            result.add(new SpeakerHudEntry(
                    peerId,
                    profile.visibleName(),
                    profile.name(),
                    profile.argbColor(),
                    peerId == selfId,
                    profile.muted(),
                    peerId == selfId ? microphoneLevel : peerLevels.getOrDefault(peerId, 0.0f),
                    lastActive
            ));
        });

        // Packet arrival timestamps fluctuate independently for each sender. Sorting
        // by the newest packet makes simultaneous speakers swap rows every few frames.
        // Keep local player first and use a stable name/peer-id order for everyone else.
        result.sort(Comparator.comparing(SpeakerHudEntry::self).reversed()
                .thenComparing(entry -> MiniMessageText.plainText(entry.name()), String.CASE_INSENSITIVE_ORDER)
                .thenComparingLong(SpeakerHudEntry::peerId));
        if (result.size() > MAX_VISIBLE_SPEAKERS)
            return List.copyOf(result.subList(0, MAX_VISIBLE_SPEAKERS));
        return List.copyOf(result);
    }

    public Integer getActiveSpeakerColor(String minecraftName) {
        if (minecraftName == null || minecraftName.isBlank()) return null;

        long now = System.nanoTime();
        long newestActivity = 0L;
        Integer color = null;

        for (var item : lastVoiceAtNanos.entrySet()) {
            long activity = item.getValue();
            if (now - activity > SPEAKER_VISIBLE_NANOS || activity < newestActivity) {
                continue;
            }

            VoicePeerProfile profile = peerProfiles.get(item.getKey());
            if (profile != null && profile.name().equalsIgnoreCase(minecraftName)) {
                newestActivity = activity;
                color = profile.argbColor();
            }
        }
        return color;
    }

    public boolean isSelfPeer(long peerId) {
        QuicVoiceClient current = connection.get();
        return current != null && peerId == current.selfPeerId();
    }

    public List<VoicePeerProfile> getRoomMembers() {
        List<VoicePeerProfile> result = new ArrayList<>(peerProfiles.values());
        result.sort(Comparator.comparing(
                profile -> MiniMessageText.plainText(profile.visibleName()),
                String.CASE_INSENSITIVE_ORDER
        ));
        return List.copyOf(result);
    }

    public List<VoicePeerProfile> getRemoteRoomMembers() {
        QuicVoiceClient current = connection.get();
        long selfId = current == null ? Long.MIN_VALUE : current.selfPeerId();
        return getRoomMembers().stream()
                .filter(profile -> profile.peerId() != selfId)
                .toList();
    }

    public void requestRoster() {
        QuicVoiceClient current = connection.get();
        if (current != null && current.isJoined()) current.requestRoster();
    }

    public synchronized void restartPlayback() {
        if (microphoneTestCapture != null) {
            stopMicrophoneTestResources();
            startMicrophoneTest();
        }
        if (!isConnected()) return;
        closeAudio();
        playback = createPlayback();
        playback.start();
    }

    public synchronized void restartMicrophone() {
        stopMicrophoneTestResources();
        stopMicrophone();
        microphoneUnavailable = false;
        updateMicrophone();
    }

    public boolean isConnected() {
        // Voice On/Off controls local audio only. Keep reporting the room
        // transport as connected so the HUD and roster remain available.
        QuicVoiceClient current = connection.get();
        return current != null && current.isJoined();
    }

    public boolean isMicrophoneActive() {
        return settings.isEnabled() && pushToTalkDown && microphone != null && isConnected();
    }

    public boolean isServerMuted() {
        QuicVoiceClient current = connection.get();
        if (current == null || !current.isJoined()) {
            return false;
        }
        VoicePeerProfile selfProfile = peerProfiles.get(current.selfPeerId());
        return selfProfile != null && selfProfile.muted();
    }

    public boolean isEnabled() {
        return settings.isEnabled();
    }

    public boolean isMicrophoneTestActive() {
        return microphoneTestCapture != null;
    }

    public float getMicrophoneTestLevel() {
        return microphoneTestLevel;
    }

    /** Starts a local-only microphone monitor; no audio is sent to the voice server. */
    public synchronized void startMicrophoneTest() {
        if (microphoneTestCapture != null) {
            return;
        }

        stopMicrophone();
        microphoneTestLevel = 0.0f;
        AudioPlayback testPlayback = new AudioPlayback(
                peerId -> { },
                (peerId, level) -> { },
                peerId -> "",
                settings,
                true
        );
        microphoneTestPlayback = testPlayback;
        testPlayback.start();

        MicrophoneCapture testCapture = new MicrophoneCapture(
                frame -> {
                    AudioPlayback output = microphoneTestPlayback;
                    if (output != null) {
                        output.enqueue(new IncomingVoiceFrame(
                                MICROPHONE_TEST_PEER_ID,
                                microphoneTestSequence.getAndIncrement(),
                                (int) TimeUnit.NANOSECONDS.toMillis(System.nanoTime()),
                                frame
                        ));
                    }
                },
                message -> handleMicrophoneTestError(message),
                level -> microphoneTestLevel = level == null ? 0.0f : Math.clamp(level, 0.0f, 1.0f),
                settings
        );
        microphoneTestCapture = testCapture;
        testCapture.start();
        JustVoiceChat.info("message.justvoice.mic_test_started");
    }

    public synchronized void stopMicrophoneTest() {
        if (microphoneTestCapture == null && microphoneTestPlayback == null) {
            return;
        }
        stopMicrophoneTestResources();
        JustVoiceChat.info("message.justvoice.mic_test_stopped");
        updateMicrophone();
    }

    private void handleMicrophoneTestError(String message) {
        synchronized (this) {
            stopMicrophoneTestResources();
            updateMicrophone();
        }
        LOGGER.warn("Just Voice microphone test failed: {}", sanitizeServerMessage(message));
        JustVoiceChat.error("message.justvoice.microphone_unavailable");
    }

    private void stopMicrophoneTestResources() {
        MicrophoneCapture capture = microphoneTestCapture;
        microphoneTestCapture = null;
        microphoneTestLevel = 0.0f;
        if (capture != null) {
            capture.close();
        }

        AudioPlayback output = microphoneTestPlayback;
        microphoneTestPlayback = null;
        if (output != null) {
            output.close();
        }
    }

    /**
     * Toggle local audio without leaving the room. Keeping QUIC membership alive
     * prevents other clients from receiving duplicate participant join/leave events.
     */
    public synchronized void setEnabled(boolean enabled) {
        if (settings.isEnabled() == enabled) return;

        settings.setEnabled(enabled);
        microphoneUnavailable = false;

        if (!enabled) {
            // Do not leave the room on a local mute toggle. A real disconnect
            // makes every other client announce a peer-left/peer-joined event.
            stopMicrophone();
            QuicVoiceClient current = connection.get();
            if (current != null && current.isJoined()) {
                lastVoiceAtNanos.remove(current.selfPeerId());
            }
            JustVoiceChat.info("message.justvoice.voice_disabled");
            return;
        }

        JustVoiceChat.info("message.justvoice.voice_enabled");
        QuicVoiceClient current = connection.get();
        if (current != null && current.isJoined()) {
            updateMicrophone();
            return;
        }

        // Enabling local audio never joins a room. Joining is an explicit action.
        if (pendingToken == null) {
            JustVoiceChat.warn("message.justvoice.waiting_for_invitation");
        } else {
            JustVoiceChat.info("message.justvoice.invitation_ready");
        }
    }

    /** Join the voice room using the invitation already received from the world. */
    public synchronized void join() {
        if (!settings.isEnabled()) {
            JustVoiceChat.warn("message.justvoice.enable_before_join");
            return;
        }
        if (pendingToken == null) {
            JustVoiceChat.error("message.justvoice.invitation_required");
            return;
        }
        if (!config.isConfigured()) {
            JustVoiceChat.error("message.justvoice.server_not_configured");
            return;
        }

        QuicVoiceClient current = connection.get();
        if (current != null) {
            JustVoiceChat.info(current.isJoined()
                    ? "message.justvoice.already_connected"
                    : "message.justvoice.connecting");
            return;
        }

        reconnectAttempts = 0;
        nextReconnectAtNanos = 0L;
        reconnectNoticeSent = false;
        JustVoiceChat.info("message.justvoice.connecting");
        connectPendingToken(false);
    }

    /**
     * Leaves the current room but keeps the invitation in memory so the player
     * can re-enter with /justvoice join. This is distinct from @VOICE CLOSE.
     */
    public synchronized void leave() {
        boolean hadConnection = connection.get() != null;
        resetReconnectState();
        hasConnectedBefore = false;
        generation++;
        pushToTalkDown = false;
        microphoneUnavailable = false;
        microphoneLevel = 0.0f;
        closeResources();
        if (hadConnection) {
            JustVoiceChat.info("message.justvoice.left_room");
        } else {
            JustVoiceChat.warn("message.justvoice.not_connected");
        }
    }

    public synchronized void reconnect() {
        if (!settings.isEnabled()) {
            JustVoiceChat.warn("message.justvoice.enable_before_reconnect");
            return;
        }
        if (pendingToken == null) {
            JustVoiceChat.error("message.justvoice.reconnect_invitation_required");
            return;
        }
        if (!config.isConfigured()) {
            JustVoiceChat.error("message.justvoice.server_not_configured");
            return;
        }

        reconnectAttempts = 0;
        nextReconnectAtNanos = 0L;
        reconnectNoticeSent = false;
        connectPendingToken(true);
    }

    private void connectPendingToken(boolean reconnecting) {
        if (!config.isConfigured()) {
            JustVoiceChat.error("message.justvoice.server_not_configured");
            return;
        }
        try {
            connectWithCredentials(new VoiceCredentials(
                    config.voiceHost(),
                    config.voicePort(),
                    config.certificateFile(),
                    pendingToken
            ), reconnecting);
        } catch (IllegalArgumentException exception) {
            pendingToken = null;
            JustVoiceChat.error("message.justvoice.invalid_invitation");
        }
    }

    /** @VOICE CLOSE and world disconnect discard the invitation completely. */
    public synchronized void close() {
        close(true);
    }

    public synchronized void closeSilently() {
        close(false);
    }

    private void close(boolean notifyPlayer) {
        boolean hadSession = connection.get() != null;
        boolean hadToken = pendingToken != null;
        pendingToken = null;
        resetReconnectState();
        hasConnectedBefore = false;
        generation++;
        pushToTalkDown = false;
        microphoneUnavailable = false;
        microphoneLevel = 0.0f;
        closeResources();
        if (notifyPlayer && (hadSession || hadToken))
            JustVoiceChat.info("message.justvoice.disconnected");
    }

    private void scheduleReconnect() {
        if (!settings.isEnabled() || pendingToken == null) {
            nextReconnectAtNanos = 0L;
            return;
        }

        int delayIndex = Math.min(reconnectAttempts, RECONNECT_DELAYS_SECONDS.length - 1);
        long delaySeconds = RECONNECT_DELAYS_SECONDS[delayIndex];
        reconnectAttempts++;
        nextReconnectAtNanos = System.nanoTime() + TimeUnit.SECONDS.toNanos(delaySeconds);

        if (!reconnectNoticeSent) {
            JustVoiceChat.warn("message.justvoice.reconnecting");
            reconnectNoticeSent = true;
        }
        LOGGER.info("Will retry Just Voice connection in {} seconds (attempt {}).",
                delaySeconds, reconnectAttempts);
    }

    private void resetReconnectState() {
        reconnectAttempts = 0;
        nextReconnectAtNanos = 0L;
        reconnectNoticeSent = false;
    }

    private static boolean isExpiredTokenError(String message) {
        return message != null
                && message.toLowerCase(Locale.ROOT).contains("invalid or expired voice token");
    }

    private CompletableFuture<Void> closeResources() {
        stopMicrophone();
        closeAudio();
        stopMicrophoneTestResources();
        peerProfiles.clear();
        lastVoiceAtNanos.clear();
        peerLevels.clear();

        QuicVoiceClient current = connection.getAndSet(null);
        if (current != null) {
            pendingTransportClose = pendingTransportClose
                    .handle((ignored, failure) -> null)
                    .thenRunAsync(() -> {
                        LOGGER.debug("Closing previous Just Voice QUIC transport.");
                        try {
                            current.close();
                            LOGGER.debug("Previous Just Voice QUIC transport is closed.");
                        } catch (RuntimeException exception) {
                            LOGGER.warn("Error while closing previous Just Voice QUIC transport.", exception);
                        }
                    }, task -> {
                        Thread.ofVirtual().name("just-voice-disconnect").start(task);
                    });
        }
        return pendingTransportClose;
    }

    private void stopMicrophone() {
        MicrophoneCapture current = microphone;
        microphone = null;
        microphoneLevel = 0.0f;
        if (current != null) current.close();
    }

    private void closeAudio() {
        AudioPlayback current = playback;
        playback = null;
        if (current != null) current.close();
    }

    private static String sanitizeServerMessage(String message) {
        if (message == null || message.isBlank()) return "request rejected";
        String sanitized = message.replaceAll("[\\p{Cntrl}&&[^\\t]]", " ").trim();
        return sanitized.length() > 160 ? sanitized.substring(0, 160) : sanitized;
    }
}
