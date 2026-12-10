package dev.mentaschannel.justvoice.voice;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

final class VoiceClientConfigTest {
    private static final String CONFIG_FILE = "just-voice.properties";

    @TempDir
    Path temporaryDirectory;

    @Test
    void createsDefaultConfigurationForMinecraftClient() {
        VoiceClientConfig config = VoiceClientConfig.load(temporaryDirectory);

        assertEquals("justvoice.2m3v.top", config.voiceHost());
        assertEquals(24454, config.voicePort());
        assertNull(config.certificateFile());
        assertTrue(config.isConfigured());
        assertTrue(Files.isRegularFile(temporaryDirectory.resolve(CONFIG_FILE)));
    }

    @Test
    void loadsCustomHostAndPort() throws Exception {
        Files.writeString(
                temporaryDirectory.resolve(CONFIG_FILE),
                "voice-host=voice.example.com\nvoice-port=25565\nca-cert-file=\n"
        );

        VoiceClientConfig config = VoiceClientConfig.load(temporaryDirectory);

        assertEquals("voice.example.com", config.voiceHost());
        assertEquals(25565, config.voicePort());
        assertTrue(config.isConfigured());
    }

    @Test
    void preservesExplicitLegacyIpInsteadOfMigratingUnreleasedConfig() throws Exception {
        Path configFile = temporaryDirectory.resolve(CONFIG_FILE);
        Files.writeString(configFile, "voice-host=191.44.108.2\nvoice-port=24454\n");

        VoiceClientConfig config = VoiceClientConfig.load(temporaryDirectory);

        assertEquals("191.44.108.2", config.voiceHost());
        assertTrue(Files.readString(configFile).contains("voice-host=191.44.108.2"));
    }

    @Test
    void rejectsInvalidPorts() throws Exception {
        Files.writeString(
                temporaryDirectory.resolve(CONFIG_FILE),
                "voice-host=voice.example.com\nvoice-port=65536\n"
        );

        VoiceClientConfig config = VoiceClientConfig.load(temporaryDirectory);

        assertEquals(0, config.voicePort());
        assertFalse(config.isConfigured());
    }

    @Test
    void rejectsPlaceholderAndUrlHosts() throws Exception {
        Path configFile = temporaryDirectory.resolve(CONFIG_FILE);
        Files.writeString(configFile, "voice-host=voice.example.invalid\nvoice-port=24454\n");

        assertFalse(VoiceClientConfig.load(temporaryDirectory).isConfigured());

        Files.writeString(configFile, "voice-host=https://voice.example.com\nvoice-port=24454\n");
        assertFalse(VoiceClientConfig.load(temporaryDirectory).isConfigured());
    }
}
