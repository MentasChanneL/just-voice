package dev.mentaschannel.justvoice.voice;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

final class VoiceDirectiveTest {
    private static final String VALID_TOKEN = "abcdefghijklmnopqrstuvwxYZ0123456789_-ABC";

    @Test
    void parsesInviteWithOpaqueToken() {
        VoiceDirective directive = VoiceDirective.parse("@VOICE INVITE " + VALID_TOKEN);

        assertNotNull(directive);
        assertEquals(VoiceDirective.Type.INVITE, directive.type());
        assertEquals(VALID_TOKEN, directive.token());
    }

    @Test
    void parsesCloseWithoutPayload() {
        VoiceDirective directive = VoiceDirective.parse("@VOICE CLOSE");

        assertNotNull(directive);
        assertEquals(VoiceDirective.Type.CLOSE, directive.type());
        assertNull(directive.token());
    }

    @Test
    void directiveKeywordsAreCaseInsensitiveAndWhitespaceTolerant() {
        VoiceDirective directive = VoiceDirective.parse("  @voice   invite   " + VALID_TOKEN + "  ");

        assertNotNull(directive);
        assertEquals(VoiceDirective.Type.INVITE, directive.type());
    }

    @Test
    void parsesActionBarDirectiveAfterArbitraryLeadingPadding() {
        String paddedInvite = " ".repeat(512) + "\t  @VOICE INVITE " + VALID_TOKEN;
        VoiceDirective directive = VoiceDirective.parse(paddedInvite);

        assertNotNull(directive);
        assertEquals(VoiceDirective.Type.INVITE, directive.type());
        assertEquals(VALID_TOKEN, directive.token());
        assertTrue(VoiceDirective.hasMarker(paddedInvite));
    }

    @Test
    void onlyInviteAndCloseAreSupportedActionBarDirectives() {
        assertNotNull(VoiceDirective.parse("@VOICE INVITE " + VALID_TOKEN));
        assertNull(VoiceDirective.parse("@VOICE JOIN"));
        assertNull(VoiceDirective.parse("@VOICE LEAVE"));
    }

    @Test
    void rejectsInviteWithoutToken() {
        assertNull(VoiceDirective.parse("@VOICE INVITE"));
    }

    @Test
    void rejectsShortOrMalformedToken() {
        assertNull(VoiceDirective.parse("@VOICE INVITE too-short"));
        assertNull(VoiceDirective.parse("@VOICE INVITE token.with.dots"));
    }

    @Test
    void rejectsExtraArguments() {
        assertNull(VoiceDirective.parse("@VOICE CLOSE extra"));
        assertNull(VoiceDirective.parse("@VOICE INVITE " + VALID_TOKEN + " extra"));
    }

    @Test
    void onlyRecognizesStandaloneVoiceMarker() {
        assertTrue(VoiceDirective.hasMarker("@VOICE INVITE " + VALID_TOKEN));
        assertTrue(VoiceDirective.hasMarker("  @VOICE CLOSE"));
        assertFalse(VoiceDirective.hasMarker("Player: @VOICE CLOSE"));
        assertFalse(VoiceDirective.hasMarker("@VOICEMAIL something"));
        assertFalse(VoiceDirective.hasMarker("hello @VOICE CLOSE"));
        assertFalse(VoiceDirective.hasMarker(null));
    }


    @Test
    void audioMixPreservesSingleVoiceLevelBelowLimiterKnee() {
        assertEquals(12_000, VoiceAudioMixer.limitSample(12_000.0));
    }

    @Test
    void audioMixUsesHeadroomForSimultaneousVoices() {
        double gain = VoiceAudioMixer.gainForVoices(2);
        short mixedPeak = VoiceAudioMixer.limitSample(2.0 * Short.MAX_VALUE * gain);

        assertTrue(gain < 1.0);
        assertTrue(mixedPeak > 0);
        assertTrue(mixedPeak < Short.MAX_VALUE,
                "Overlapping voices should be softly limited instead of hard-clipped");
    }

    @Test
    void audioLimiterHandlesPositiveAndNegativePeaksSymmetrically() {
        short positive = VoiceAudioMixer.limitSample(90_000.0);
        short negative = VoiceAudioMixer.limitSample(-90_000.0);

        assertTrue(positive <= Short.MAX_VALUE);
        assertTrue(negative >= -Short.MAX_VALUE);
        assertEquals(positive, -negative);
    }

    @Test
    void doesNotIncludeTokenInToString() {
        VoiceDirective directive = VoiceDirective.parse("@VOICE INVITE " + VALID_TOKEN);

        assertNotNull(directive);
        assertFalse(directive.toString().contains(VALID_TOKEN));
        assertTrue(directive.toString().contains("<redacted>"));
    }
}
