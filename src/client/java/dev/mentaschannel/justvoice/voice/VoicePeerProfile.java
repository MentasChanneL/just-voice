package dev.mentaschannel.justvoice.voice;

/**
 * A peer's short-lived presentation identity as announced by the voice server.
 * The numeric ID is unrelated to a Minecraft UUID. The canonical name is kept
 * separately from displayName so Minecraft skin and local-volume lookups keep
 * using the actual player nickname.
 */
public record VoicePeerProfile(
        long peerId,
        String name,
        int rgbColor,
        String displayName,
        boolean muted
) {
    public VoicePeerProfile(long peerId, String name, int rgbColor) {
        this(peerId, name, rgbColor, name, false);
    }

    public String visibleName() {
        return displayName == null || displayName.isBlank() ? name : displayName;
    }

    public VoicePeerProfile withMetadata(String nextDisplayName, boolean nextMuted) {
        return new VoicePeerProfile(peerId, name, rgbColor, nextDisplayName, nextMuted);
    }

    public int argbColor() {
        return 0xFF000000 | (rgbColor & 0x00FFFFFF);
    }
}
