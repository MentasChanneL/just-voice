package dev.mentaschannel.justvoice.voice;

import net.minecraft.client.Minecraft;
import org.lwjgl.openal.ALC11;
import org.lwjgl.openal.ALUtil;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Properties;

/** Persisted client-side voice and audio preferences. Per-player preferences are global to this client profile. */
public final class VoiceSettings {
    private static final String FILE_NAME = "just-voice-audio.properties";
    private static final float MIN_GAIN = 0.5f;
    private static final float MAX_GAIN = 3.0f;
    private static final int DEFAULT_HUD_WIDTH = 168;
    private static final int MIN_HUD_WIDTH = 16;
    private static final int MAX_HUD_WIDTH = 300;
    private static final int DEFAULT_HUD_ROW_HEIGHT = 24;
    private static final int MIN_HUD_ROW_HEIGHT = 24;
    private static final int MAX_HUD_ROW_HEIGHT = 64;
    public static final String HUD_STYLE_BOTH = "both";
    public static final String HUD_STYLE_NAME_ONLY = "name";
    public static final String HUD_STYLE_SKIN_ONLY = "skin";

    private final Path configDirectory;
    private final Path file;
    private final Properties properties = new Properties();

    private boolean enabled = true;
    private String inputDevice = "";
    private String outputDevice = "";
    private float inputGain = 1.0f;
    private float masterVolume = 1.0f;
    private String microphoneIcon = "v2";
    private String pushToTalkMode = "hold";
    private int hudWidth = DEFAULT_HUD_WIDTH;
    private int hudRowHeight = DEFAULT_HUD_ROW_HEIGHT;
    private String hudStyle = HUD_STYLE_BOTH;
    private boolean hudShowVoiceMeter = true;
    private boolean hudMeterBelow = false;

    private VoiceSettings(Path configDirectory) {
        this.configDirectory = configDirectory;
        this.file = configDirectory.resolve(FILE_NAME);
    }

    public static VoiceSettings load(Path configDirectory) {
        VoiceSettings settings = new VoiceSettings(configDirectory);
        try {
            Files.createDirectories(configDirectory);
            if (Files.isRegularFile(settings.file)) {
                try (Reader reader = Files.newBufferedReader(settings.file)) {
                    settings.properties.load(reader);
                }
            }
        } catch (IOException exception) {
            System.getLogger("justvoice").log(System.Logger.Level.WARNING,
                    "Could not read Just Voice audio settings: " + exception.getMessage());
        }

        settings.enabled = Boolean.parseBoolean(settings.properties.getProperty("enabled", "true"));
        settings.inputDevice = settings.properties.getProperty("input-device", "");
        settings.outputDevice = settings.properties.getProperty("output-device", "");
        settings.inputGain = parseFloat(settings.properties.getProperty("input-gain"), 1.0f, MIN_GAIN, MAX_GAIN);
        settings.masterVolume = parseFloat(settings.properties.getProperty("master-volume"), 1.0f, 0.0f, 2.0f);
        settings.microphoneIcon = sanitizeMicrophoneIcon(settings.properties.getProperty("microphone-icon", "v2"));
        settings.pushToTalkMode = sanitizePushToTalkMode(settings.properties.getProperty("push-to-talk-mode", "hold"));
        settings.hudWidth = parseInt(
                settings.properties.getProperty("hud-width"),
                DEFAULT_HUD_WIDTH,
                MIN_HUD_WIDTH,
                MAX_HUD_WIDTH
        );
        settings.hudRowHeight = parseInt(
                settings.properties.getProperty("hud-row-height"),
                DEFAULT_HUD_ROW_HEIGHT,
                MIN_HUD_ROW_HEIGHT,
                MAX_HUD_ROW_HEIGHT
        );
        String savedHudStyle = settings.properties.getProperty("hud-style");
        if (savedHudStyle == null) {
            // Migrate the previous boolean option without changing the user's chosen layout.
            settings.hudStyle = Boolean.parseBoolean(
                    settings.properties.getProperty("hud-show-names", "true")
            ) ? HUD_STYLE_BOTH : HUD_STYLE_SKIN_ONLY;
        } else {
            settings.hudStyle = sanitizeHudStyle(savedHudStyle);
        }
        settings.hudShowVoiceMeter = Boolean.parseBoolean(
                settings.properties.getProperty(
                        "hud-show-voice-meter",
                        Boolean.toString(HUD_STYLE_BOTH.equals(settings.hudStyle))
                )
        );
        settings.hudMeterBelow = Boolean.parseBoolean(
                settings.properties.getProperty("hud-meter-below", "false")
        );
        return settings;
    }

    private static float parseFloat(String raw, float fallback, float minimum, float maximum) {
        try {
            float value = Float.parseFloat(raw);
            return Float.isFinite(value) ? Math.max(minimum, Math.min(maximum, value)) : fallback;
        } catch (RuntimeException exception) {
            return fallback;
        }
    }

    private static int parseInt(String raw, int fallback, int minimum, int maximum) {
        try {
            return Math.max(minimum, Math.min(maximum, Integer.parseInt(raw)));
        } catch (RuntimeException exception) {
            return fallback;
        }
    }

    private static String sanitizeHudStyle(String value) {
        if (HUD_STYLE_NAME_ONLY.equalsIgnoreCase(value)) {
            return HUD_STYLE_NAME_ONLY;
        }
        if (HUD_STYLE_SKIN_ONLY.equalsIgnoreCase(value)) {
            return HUD_STYLE_SKIN_ONLY;
        }
        return HUD_STYLE_BOTH;
    }

    private static String sanitizePushToTalkMode(String value) {
        return "toggle".equalsIgnoreCase(value) ? "toggle" : "hold";
    }

    private static String sanitizeMicrophoneIcon(String value) {
        if (value != null && (value.matches("v[1-4]") || value.equals("custom"))) {
            return value;
        }
        return "v2";
    }

    public synchronized boolean isEnabled() {
        return enabled;
    }

    public synchronized void setEnabled(boolean enabled) {
        this.enabled = enabled;
        save();
    }

    public synchronized String inputDevice() {
        return inputDevice;
    }

    public synchronized void setInputDevice(String inputDevice) {
        this.inputDevice = inputDevice == null ? "" : inputDevice;
        save();
    }

    public synchronized String outputDevice() {
        return outputDevice;
    }

    public synchronized void setOutputDevice(String outputDevice) {
        this.outputDevice = outputDevice == null ? "" : outputDevice;
        save();
    }

    public synchronized float inputGain() {
        return inputGain;
    }

    public synchronized void setInputGain(float inputGain) {
        this.inputGain = clamp(inputGain, MIN_GAIN, MAX_GAIN);
        save();
    }

    public synchronized float masterVolume() {
        return masterVolume;
    }

    public synchronized void setMasterVolume(float masterVolume) {
        this.masterVolume = clamp(masterVolume, 0.0f, 2.0f);
        save();
    }

    public synchronized String microphoneIcon() {
        return microphoneIcon;
    }

    public synchronized void setMicrophoneIcon(String microphoneIcon) {
        this.microphoneIcon = sanitizeMicrophoneIcon(microphoneIcon);
        save();
    }

    public synchronized String pushToTalkMode() {
        return pushToTalkMode;
    }

    public synchronized boolean isTogglePushToTalk() {
        return "toggle".equals(pushToTalkMode);
    }

    public synchronized int hudWidth() {
        return hudWidth;
    }

    public synchronized void setHudWidth(int hudWidth) {
        this.hudWidth = Math.max(MIN_HUD_WIDTH, Math.min(MAX_HUD_WIDTH, hudWidth));
        save();
    }

    public synchronized int hudRowHeight() {
        return hudRowHeight;
    }

    public synchronized void setHudRowHeight(int hudRowHeight) {
        this.hudRowHeight = Math.max(MIN_HUD_ROW_HEIGHT, Math.min(MAX_HUD_ROW_HEIGHT, hudRowHeight));
        save();
    }

    public synchronized String hudStyle() {
        return hudStyle;
    }

    public synchronized void setHudStyle(String hudStyle) {
        this.hudStyle = sanitizeHudStyle(hudStyle);
        save();
    }

    public synchronized boolean hudShowsNames() {
        return !HUD_STYLE_SKIN_ONLY.equals(hudStyle);
    }

    public synchronized boolean hudShowsSkin() {
        return !HUD_STYLE_NAME_ONLY.equals(hudStyle);
    }

    public synchronized boolean hudShowsVoiceMeter() {
        return hudShowVoiceMeter;
    }

    public synchronized void setHudShowVoiceMeter(boolean show) {
        this.hudShowVoiceMeter = show;
        save();
    }

    public synchronized boolean hudMeterBelow() {
        return hudMeterBelow;
    }

    public synchronized void setHudMeterBelow(boolean below) {
        this.hudMeterBelow = below;
        save();
    }

    public synchronized void resetHudSettings() {
        hudWidth = DEFAULT_HUD_WIDTH;
        hudRowHeight = DEFAULT_HUD_ROW_HEIGHT;
        hudStyle = HUD_STYLE_BOTH;
        hudShowVoiceMeter = true;
        hudMeterBelow = false;
        save();
    }

    public synchronized void setPushToTalkMode(String mode) {
        this.pushToTalkMode = sanitizePushToTalkMode(mode);
        save();
    }

    public Path customMicrophoneIconFile() {
        return configDirectory.resolve("mic-icons").resolve("custom.png");
    }

    public synchronized float playerVolume(String playerName) {
        if (playerName == null || playerName.isBlank()) {
            return 1.0f;
        }

        String key = playerVolumeKey(playerName);
        return parseFloat(properties.getProperty(key), 1.0f, 0.0f, 2.0f);
    }

    public synchronized void setPlayerVolume(String playerName, float volume) {
        if (playerName == null || playerName.isBlank()) {
            return;
        }
        properties.setProperty(playerVolumeKey(playerName), Float.toString(clamp(volume, 0.0f, 2.0f)));
        save();
    }

    public synchronized boolean isPlayerMuted(String playerName) {
        if (playerName == null || playerName.isBlank()) {
            return false;
        }
        return Boolean.parseBoolean(properties.getProperty(playerMutedKey(playerName), "false"));
    }

    public synchronized void setPlayerMuted(String playerName, boolean muted) {
        if (playerName == null || playerName.isBlank()) {
            return;
        }
        String key = playerMutedKey(playerName);
        if (muted) {
            properties.setProperty(key, "true");
        } else {
            properties.remove(key);
        }
        save();
    }

    private static String playerVolumeKey(String playerName) {
        return "player-volume." + encodePlayerName(playerName.toLowerCase(Locale.ROOT));
    }

    private static String playerMutedKey(String playerName) {
        return "player-muted." + encodePlayerName(playerName.toLowerCase(Locale.ROOT));
    }

    private static String encodePlayerName(String playerName) {
        return Base64.getUrlEncoder().withoutPadding()
                .encodeToString(playerName.getBytes(StandardCharsets.UTF_8));
    }

    /** OpenAL capture device names, not Java Sound/ALSA provider labels. */
    public static List<String> availableInputDevices() {
        List<String> result = new ArrayList<>();
        result.add("");
        try {
            List<String> devices = ALUtil.getStringList(0L, ALC11.ALC_CAPTURE_DEVICE_SPECIFIER);
            if (devices != null) {
                devices.stream()
                        .filter(name -> name != null && !name.isBlank())
                        .distinct()
                        .forEach(result::add);
            }
        } catch (RuntimeException | LinkageError exception) {
            System.getLogger("justvoice").log(System.Logger.Level.WARNING,
                    "Could not enumerate OpenAL capture devices: " + exception.getMessage());
        }
        return List.copyOf(result);
    }

    /** Uses Minecraft's own OpenAL output-device list and identifiers. */
    public static List<String> availableOutputDevices() {
        List<String> result = new ArrayList<>();
        result.add("");
        try {
            Minecraft client = Minecraft.getInstance();
            if (client.getSoundManager() != null) {
                client.getSoundManager().getAvailableSoundDevices().stream()
                        .filter(name -> name != null && !name.isBlank())
                        .distinct()
                        .forEach(result::add);
            }
        } catch (RuntimeException exception) {
            System.getLogger("justvoice").log(System.Logger.Level.WARNING,
                    "Could not enumerate Minecraft output devices: " + exception.getMessage());
        }
        return List.copyOf(result);
    }

    public static String displayDevice(String deviceName) {
        return deviceName == null || deviceName.isBlank() ? "System default" : deviceName;
    }

    private void save() {
        properties.setProperty("enabled", Boolean.toString(enabled));
        properties.setProperty("input-device", inputDevice);
        properties.setProperty("output-device", outputDevice);
        properties.setProperty("input-gain", Float.toString(inputGain));
        properties.setProperty("master-volume", Float.toString(masterVolume));
        properties.setProperty("microphone-icon", microphoneIcon);
        properties.setProperty("push-to-talk-mode", pushToTalkMode);
        properties.setProperty("hud-width", Integer.toString(hudWidth));
        properties.setProperty("hud-row-height", Integer.toString(hudRowHeight));
        properties.setProperty("hud-style", hudStyle);
        properties.setProperty("hud-show-voice-meter", Boolean.toString(hudShowVoiceMeter));
        properties.setProperty("hud-meter-below", Boolean.toString(hudMeterBelow));
        properties.remove("hud-show-names");
        try {
            Files.createDirectories(file.getParent());
            try (Writer writer = Files.newBufferedWriter(file)) {
                properties.store(writer, "Just Voice client settings. Device values are OpenAL device specifiers.");
            }
        } catch (IOException exception) {
            System.getLogger("justvoice").log(System.Logger.Level.WARNING,
                    "Could not save Just Voice audio settings: " + exception.getMessage());
        }
    }

    private static float clamp(float value, float minimum, float maximum) {
        if (!Float.isFinite(value)) {
            return minimum;
        }
        return Math.max(minimum, Math.min(maximum, value));
    }
}
