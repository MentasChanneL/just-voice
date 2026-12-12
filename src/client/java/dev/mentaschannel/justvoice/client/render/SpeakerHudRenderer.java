package dev.mentaschannel.justvoice.client.render;

import dev.mentaschannel.justvoice.client.assets.MicIconManager;
import dev.mentaschannel.justvoice.client.render.PlayerSkinCache;
import dev.mentaschannel.justvoice.JustVoiceClient;
import dev.mentaschannel.justvoice.client.text.MiniMessageText;
import dev.mentaschannel.justvoice.voice.VoiceSessionManager;

import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.fabricmc.fabric.api.client.rendering.v1.hud.VanillaHudElements;
import net.minecraft.client.AttackIndicatorStatus;
import net.minecraft.client.gui.components.PlayerFaceExtractor;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.Minecraft;
import net.minecraft.locale.Language;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.player.PlayerSkin;

import java.util.List;

/**
 * Team-coloured speaker panel. The local microphone state is represented by
 * one translucent/opaque icon above the hotbar, clear of the attack indicator.
 */
public final class SpeakerHudRenderer {
    private static final int TEXT_COLOR = 0xFFF0F2F5;
    private static final int METER_BACKGROUND = 0xFF333B47;
    private static final int METER_COLOR = 0xFF48D597;
    private static final Identifier HAS_MUTE = Identifier.fromNamespaceAndPath(
            JustVoiceClient.MOD_ID,
            "textures/gui/sprites/has_mute.png"
    );

    private static final int ROW_GAP = 3;

    private SpeakerHudRenderer() {
    }

    public static void register() {
        HudElementRegistry.attachElementBefore(
                VanillaHudElements.CHAT,
                Identifier.fromNamespaceAndPath(JustVoiceClient.MOD_ID, "speaker_hud"),
                SpeakerHudRenderer::render
        );
    }

    private static void render(GuiGraphicsExtractor graphics, DeltaTracker deltaTracker) {
        Minecraft client = Minecraft.getInstance();
        if (client.player == null || client.gui.hud.isHidden()) {
            return;
        }

        VoiceSessionManager manager = JustVoiceClient.getActiveSessionManager();
        if (manager == null) {
            return;
        }

        renderSpeakers(graphics, client, manager.getActiveSpeakers());
        renderMicrophoneIcon(graphics, manager);
    }

    private static void renderSpeakers(
            GuiGraphicsExtractor graphics,
            Minecraft client,
            List<VoiceSessionManager.SpeakerHudEntry> speakers
    ) {
        if (speakers.isEmpty()) {
            return;
        }

        int guiWidth = graphics.guiWidth();
        int guiHeight = graphics.guiHeight();
        int margin = 8;
        var settings = JustVoiceClient.getVoiceSettings();
        boolean showNames = settings.hudShowsNames();
        boolean showSkin = settings.hudShowsSkin();
        boolean showVoiceMeter = settings.hudShowsVoiceMeter();
        boolean meterBelow = settings.hudMeterBelow();
        int rowHeight = settings.hudRowHeight();
        int avatarSize = rowHeight - 8;

        boolean hasMutedSelf = speakers.stream().anyMatch(speaker -> speaker.self() && speaker.muted());
        int muteIconSpace = hasMutedSelf ? 16 : 0;
        int panelWidth;
        if (showNames) {
            int maxTextWidth = 0;
            for (VoiceSessionManager.SpeakerHudEntry speaker : speakers) {
                maxTextWidth = Math.max(
                        maxTextWidth,
                        client.font.width(MiniMessageText.parse(speaker.name()))
                );
            }
            int horizontalExtras = (showSkin
                    ? avatarSize + (showVoiceMeter && !meterBelow ? 54 : 20)
                    : 16) + muteIconSpace;
            // Keep enough room for the head and a little text even when the
            // configured maximum width is set to the compact 16 px minimum.
            int minimumPanelWidth = (showSkin
                    ? avatarSize + (showVoiceMeter && !meterBelow ? 24 : 20)
                    : 16) + muteIconSpace;
            panelWidth = Math.max(
                    minimumPanelWidth,
                    Math.min(settings.hudWidth(), maxTextWidth + horizontalExtras)
            );
        } else {
            // Compact avatar-only mode: leave a badge-sized area beside the local head when muted.
            panelWidth = avatarSize + (hasMutedSelf ? 20 : 8);
        }
        boolean sideMeter = showVoiceMeter && !meterBelow && showNames && showSkin
                && panelWidth >= avatarSize + 64;

        int x = guiWidth - margin - panelWidth;
        int y = guiHeight - 34 - speakers.size() * (rowHeight + ROW_GAP);

        long now = System.nanoTime();
        for (VoiceSessionManager.SpeakerHudEntry speaker : speakers) {
            float opacity = speaker.opacity(now);
            if (opacity <= 0.0f) {
                y += rowHeight + ROW_GAP;
                continue;
            }

            boolean mutedSelf = speaker.self() && speaker.muted();
            boolean showSideMeter = sideMeter && !mutedSelf;
            int bottom = y + rowHeight;
            int background = tintedBackground(speaker.color());
            graphics.fill(
                    x,
                    y,
                    x + panelWidth,
                    bottom,
                    withOpacity(background, opacity)
            );
            graphics.outline(
                    x,
                    y,
                    panelWidth,
                    rowHeight,
                    withOpacity(speaker.color(), opacity)
            );

            if (showSkin) {
                PlayerSkin skin = resolvePlayerSkin(client, speaker.skinName());
                PlayerFaceExtractor.extractRenderState(
                        graphics,
                        skin,
                        showNames || mutedSelf ? x + 4 : x + (panelWidth - avatarSize) / 2,
                        y + (rowHeight - avatarSize) / 2,
                        avatarSize,
                        withOpacity(0xFFFFFFFF, opacity)
                );
            }

            if (showNames) {
                Component label = MiniMessageText.parse(speaker.name());
                int textX = showSkin ? x + avatarSize + 8 : x + 4;
                int muteIconSpaceForSpeaker = mutedSelf ? 16 : 0;
                int maxNameWidth = showSkin
                        ? panelWidth - avatarSize - (showSideMeter ? 50 : 12) - muteIconSpaceForSpeaker
                        : panelWidth - 8 - muteIconSpaceForSpeaker;
                if (maxNameWidth > 0) {
                    boolean truncated = client.font.width(label) > maxNameWidth;
                    int ellipsisWidth = client.font.width("…");
                    int renderNameWidth = truncated
                            ? Math.max(1, maxNameWidth - ellipsisWidth)
                            : maxNameWidth;

                    // substrByWidth trims at glyph boundaries instead of wrapping at spaces.
                    // Convert the trimmed formatted text to visual order so MiniMessage styles
                    // and right-to-left shaping remain intact.
                    var visibleLabel = truncated
                            ? client.font.substrByWidth(label, renderNameWidth)
                            : label;
                    FormattedCharSequence visibleSequence =
                            Language.getInstance().getVisualOrder(visibleLabel);
                    int textColor = withOpacity(TEXT_COLOR, opacity);
                    int textY = y + (rowHeight - 9) / 2;
                    graphics.text(
                            client.font,
                            visibleSequence,
                            textX,
                            textY,
                            textColor,
                            true
                    );
                    if (truncated) {
                        graphics.text(
                                client.font,
                                "…",
                                textX + client.font.width(visibleSequence),
                                textY,
                                textColor,
                                true
                        );
                    }
                }
            }

            if (mutedSelf) {
                int iconSize = 16;
                graphics.blit(
                        RenderPipelines.GUI_TEXTURED,
                        HAS_MUTE,
                        x + panelWidth - iconSize - 2,
                        y + (rowHeight - iconSize) / 2,
                        0.0f,
                        0.0f,
                        iconSize,
                        iconSize,
                        16,
                        16
                );
            }

            if (showVoiceMeter && !mutedSelf) {
                // In the full layout, keep the short meter beside the name.
                // Compact layouts use a thin footer so the meter remains
                // independently configurable without stealing the text area.
                if (showSideMeter) {
                    drawMiniMeter(
                            graphics,
                            x + panelWidth - 31,
                            y + rowHeight / 2 - 3,
                            22,
                            6,
                            speaker.inputLevel(),
                            opacity
                    );
                } else {
                    drawMiniMeter(
                            graphics,
                            x + 4,
                            y + rowHeight - 4,
                            Math.max(1, panelWidth - 8),
                            2,
                            speaker.inputLevel(),
                            opacity
                    );
                }
            }

            y += rowHeight + ROW_GAP;
        }
    }

    /**
     * Uses the current player-list skin when available and falls back to the
     * per-server cache when a hidden player was removed from that list.
     */
    private static PlayerSkin resolvePlayerSkin(Minecraft client, String playerName) {
        return PlayerSkinCache.resolve(client, playerName);
    }

    private static void renderMicrophoneIcon(
            GuiGraphicsExtractor graphics,
            VoiceSessionManager manager
    ) {
        if (!manager.isConnected()) {
            return;
        }

        int iconSize = 16;
        int screenCenter = graphics.guiWidth() / 2;
        int hotbarRight = screenCenter + 91;
        AttackIndicatorStatus attackIndicator =
                Minecraft.getInstance().options.attackIndicator().get();
        boolean attackIndicatorOnHotbar = attackIndicator == AttackIndicatorStatus.HOTBAR;

        // Normally sit beside the hotbar. When Minecraft draws its attack
        // indicator there, move the mic icon one slot farther to the right.
        int x = hotbarRight + (attackIndicatorOnHotbar ? 24 : 4);
        int y = graphics.guiHeight() - iconSize - 4;

        x = Math.min(x, graphics.guiWidth() - iconSize - 2);
        x = Math.max(2, x);

        boolean serverMuted = manager.isServerMuted();
        Identifier microphoneTexture = serverMuted ? HAS_MUTE : MicIconManager.texture();
        int textureWidth = serverMuted ? 16 : MicIconManager.textureWidth();
        int textureHeight = serverMuted ? 16 : MicIconManager.textureHeight();
        int sourceU = 0;
        int regionWidth = textureWidth;
        int regionHeight = textureHeight;
        float scale = Math.min(iconSize / (float) regionWidth, iconSize / (float) regionHeight);
        int drawWidth = Math.max(1, Math.round(regionWidth * scale));
        int drawHeight = Math.max(1, Math.round(regionHeight * scale));
        int drawX = x + (iconSize - drawWidth) / 2;
        int drawY = y + (iconSize - drawHeight) / 2;
        int tint = manager.isMicrophoneActive() ? 0xFFFFFFFF : 0x66FFFFFF;

        graphics.blit(
                RenderPipelines.GUI_TEXTURED,
                microphoneTexture,
                drawX,
                drawY,
                (float) sourceU,
                0.0f,
                drawWidth,
                drawHeight,
                regionWidth,
                regionHeight,
                textureWidth,
                textureHeight,
                tint
        );
    }

    private static int tintedBackground(int argb) {
        int red = (argb >>> 16) & 0xff;
        int green = (argb >>> 8) & 0xff;
        int blue = argb & 0xff;

        // A dark, translucent version of the player's own presentation color.
        red = Math.round(red * 0.18f);
        green = Math.round(green * 0.18f);
        blue = Math.round(blue * 0.18f);

        return 0xB8000000 | (red << 16) | (green << 8) | blue;
    }

    private static void drawMiniMeter(
            GuiGraphicsExtractor graphics,
            int x,
            int y,
            int width,
            int height,
            float rawLevel,
            float opacity
    ) {
        float level = Math.max(0.0f, Math.min(1.0f, rawLevel));
        graphics.fill(x, y, x + width, y + height, withOpacity(METER_BACKGROUND, opacity));
        int filledWidth = Math.round(width * level);
        if (filledWidth > 0) {
            graphics.fill(x, y, x + filledWidth, y + height, withOpacity(METER_COLOR, opacity));
        }
    }

    private static int withOpacity(int color, float opacity) {
        int originalAlpha = (color >>> 24) & 0xff;
        int alpha = Math.round(originalAlpha * Math.max(0.0f, Math.min(1.0f, opacity)));
        return (color & 0x00ffffff) | (alpha << 24);
    }
}
