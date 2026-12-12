package dev.mentaschannel.justvoice.voice;

/** Short-lived presentation identity announced by the voice server. */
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
