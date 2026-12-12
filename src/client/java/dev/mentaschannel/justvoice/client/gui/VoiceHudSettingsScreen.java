package dev.mentaschannel.justvoice.client.gui;

import dev.mentaschannel.justvoice.JustVoiceClient;
import dev.mentaschannel.justvoice.voice.VoiceSettings;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/** Layout preferences for the active-speaker HUD. */
public final class VoiceHudSettingsScreen extends Screen {
    private static final int MIN_WIDTH = 16;
    private static final int MAX_WIDTH = 300;
    private static final int MIN_ROW_HEIGHT = 24;
    private static final int MAX_ROW_HEIGHT = 64;

    private final Screen parent;
    private final VoiceSettings settings;

    public VoiceHudSettingsScreen(Screen parent) {
        super(Component.translatable("screen.justvoice.hud_title"));
        this.parent = parent;
        this.settings = JustVoiceClient.getVoiceSettings();
    }

    @Override
    protected void init() {
        int buttonWidth = Math.min(320, width - 32);
        int left = (width - buttonWidth) / 2;
        int y = 82;

        AbstractSliderButton widthSlider = new AbstractSliderButton(
                left, y, buttonWidth, 20,
                Component.empty(),
                (settings.hudWidth() - MIN_WIDTH) / (double) (MAX_WIDTH - MIN_WIDTH)
        ) {
            {
                updateMessage();
            }

            @Override
            protected void updateMessage() {
                int width = Math.round(MIN_WIDTH + (float) value * (MAX_WIDTH - MIN_WIDTH));
                setMessage(Component.translatable("screen.justvoice.hud_width", width));
            }

            @Override
            protected void applyValue() {
                settings.setHudWidth(Math.round(
                        MIN_WIDTH + (float) value * (MAX_WIDTH - MIN_WIDTH)
                ));
                updateMessage();
            }
        };
        widthSlider.active = settings.hudShowsNames();
        addRenderableWidget(widthSlider);
        y += 32;

        addRenderableWidget(new AbstractSliderButton(
                left, y, buttonWidth, 20,
                Component.empty(),
                (settings.hudRowHeight() - MIN_ROW_HEIGHT)
                        / (double) (MAX_ROW_HEIGHT - MIN_ROW_HEIGHT)
        ) {
            {
                updateMessage();
            }

            @Override
            protected void updateMessage() {
                int height = Math.round(
                        MIN_ROW_HEIGHT + (float) value * (MAX_ROW_HEIGHT - MIN_ROW_HEIGHT)
                );
                setMessage(Component.translatable("screen.justvoice.hud_row_height", height));
            }

            @Override
            protected void applyValue() {
                settings.setHudRowHeight(Math.round(
                        MIN_ROW_HEIGHT + (float) value * (MAX_ROW_HEIGHT - MIN_ROW_HEIGHT)
                ));
                updateMessage();
            }
        });
        y += 32;

        addRenderableWidget(Button.builder(hudStyleLabel(), button -> {
                    settings.setHudStyle(nextHudStyle(settings.hudStyle()));
                    button.setMessage(hudStyleLabel());
                    widthSlider.active = settings.hudShowsNames();
                })
                .bounds(left, y, buttonWidth, 20)
                .build());
        y += 26;

        addRenderableWidget(Button.builder(hudMeterLabel(), button -> {
                    settings.setHudShowVoiceMeter(!settings.hudShowsVoiceMeter());
                    button.setMessage(hudMeterLabel());
                })
                .bounds(left, y, buttonWidth, 20)
                .build());
        y += 26;

        addRenderableWidget(Button.builder(hudMeterPositionLabel(), button -> {
                    settings.setHudMeterBelow(!settings.hudMeterBelow());
                    button.setMessage(hudMeterPositionLabel());
                })
                .bounds(left, y, buttonWidth, 20)
                .build());
        y += 26;

        addRenderableWidget(Button.builder(
                        Component.translatable("screen.justvoice.hud_reset"),
                        button -> {
                            settings.resetHudSettings();
                            Minecraft.getInstance().gui.setScreen(new VoiceHudSettingsScreen(parent));
                        }
                )
                .bounds(left, y, buttonWidth, 20)
                .build());

        addRenderableWidget(Button.builder(Component.translatable("gui.done"), button -> onClose())
                .bounds(width / 2 - 100, height - 28, 200, 20)
                .build());
    }

    private static String nextHudStyle(String style) {
        return switch (style) {
            case VoiceSettings.HUD_STYLE_BOTH -> VoiceSettings.HUD_STYLE_NAME_ONLY;
            case VoiceSettings.HUD_STYLE_NAME_ONLY -> VoiceSettings.HUD_STYLE_SKIN_ONLY;
            default -> VoiceSettings.HUD_STYLE_BOTH;
        };
    }

    private Component hudStyleLabel() {
        String key = switch (settings.hudStyle()) {
            case VoiceSettings.HUD_STYLE_NAME_ONLY -> "screen.justvoice.hud_style_name";
            case VoiceSettings.HUD_STYLE_SKIN_ONLY -> "screen.justvoice.hud_style_skin";
            default -> "screen.justvoice.hud_style_both";
        };
        return Component.translatable("screen.justvoice.hud_style", Component.translatable(key));
    }

    private Component hudMeterLabel() {
        String key = settings.hudShowsVoiceMeter()
                ? "screen.justvoice.hud_meter_on"
                : "screen.justvoice.hud_meter_off";
        return Component.translatable("screen.justvoice.hud_meter", Component.translatable(key));
    }

    private Component hudMeterPositionLabel() {
        String key = settings.hudMeterBelow()
                ? "screen.justvoice.hud_meter_position_below"
                : "screen.justvoice.hud_meter_position_auto";
        return Component.translatable(
                "screen.justvoice.hud_meter_position",
                Component.translatable(key)
        );
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics) {
        super.extractRenderState(graphics);
        graphics.centeredText(font, title, width / 2, 24, 0xFFFFFFFF);
        graphics.centeredText(
                font,
                Component.translatable("screen.justvoice.hud_description"),
                width / 2,
                44,
                0xFFAAAAAA
        );
        graphics.centeredText(
                font,
                Component.translatable("screen.justvoice.hud_height_hint"),
                width / 2,
                62,
                0xFF888888
        );
    }

    @Override
    public void onClose() {
        Minecraft.getInstance().gui.setScreen(parent);
    }
}
