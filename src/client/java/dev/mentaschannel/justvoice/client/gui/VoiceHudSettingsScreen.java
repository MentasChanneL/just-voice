package dev.mentaschannel.justvoice.client.gui;

import dev.mentaschannel.justvoice.JustVoiceClient;
import dev.mentaschannel.justvoice.voice.VoiceSettings;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

public final class VoiceHudSettingsScreen extends Screen {
    private static final int MIN_WIDTH=16, MAX_WIDTH=300, MIN_ROW_HEIGHT=24, MAX_ROW_HEIGHT=64;
    private final Screen parent;
    private final VoiceSettings settings;

    public VoiceHudSettingsScreen(Screen parent) {
        super(Component.translatable("screen.justvoice.hud_title"));
        this.parent=parent;
        this.settings=JustVoiceClient.getVoiceSettings();
    }

    @Override protected void init() {
        int bw=Math.min(320,width-32), left=(width-bw)/2, y=62;
        AbstractSliderButton widthSlider=new AbstractSliderButton(left,y,bw,20,Component.empty(),
                (settings.hudWidth()-MIN_WIDTH)/(double)(MAX_WIDTH-MIN_WIDTH)) {
            { updateMessage(); }
            @Override protected void updateMessage() {
                setMessage(Component.translatable("screen.justvoice.hud_width",
                        Math.round(MIN_WIDTH+(float)value*(MAX_WIDTH-MIN_WIDTH))));
            }
            @Override protected void applyValue() {
                settings.setHudWidth(Math.round(MIN_WIDTH+(float)value*(MAX_WIDTH-MIN_WIDTH)));
                updateMessage();
            }
        };
        widthSlider.active=settings.hudShowsNames();
        addRenderableWidget(widthSlider);
        y+=30;
        addRenderableWidget(new AbstractSliderButton(left,y,bw,20,Component.empty(),
                (settings.hudRowHeight()-MIN_ROW_HEIGHT)/(double)(MAX_ROW_HEIGHT-MIN_ROW_HEIGHT)) {
            { updateMessage(); }
            @Override protected void updateMessage() {
                setMessage(Component.translatable("screen.justvoice.hud_row_height",
                        Math.round(MIN_ROW_HEIGHT+(float)value*(MAX_ROW_HEIGHT-MIN_ROW_HEIGHT))));
            }
            @Override protected void applyValue() {
                settings.setHudRowHeight(Math.round(MIN_ROW_HEIGHT+(float)value*(MAX_ROW_HEIGHT-MIN_ROW_HEIGHT)));
                updateMessage();
            }
        });
        y+=30;
        addRenderableWidget(Button.builder(styleLabel(),button->{
            settings.setHudStyle(nextStyle(settings.hudStyle()));
            button.setMessage(styleLabel());
            widthSlider.active=settings.hudShowsNames();
        }).bounds(left,y,bw,20).build());
        y+=27;
        addRenderableWidget(Button.builder(meterLabel(),button->{
            settings.setHudShowVoiceMeter(!settings.hudShowsVoiceMeter());
            button.setMessage(meterLabel());
        }).bounds(left,y,bw,20).build());
        y+=27;
        addRenderableWidget(Button.builder(positionLabel(),button->{
            settings.setHudMeterBelow(!settings.hudMeterBelow());
            button.setMessage(positionLabel());
        }).bounds(left,y,bw,20).build());
        y+=27;
        addRenderableWidget(Button.builder(Component.translatable("screen.justvoice.hud_reset"),button->{
            settings.resetHudSettings();
            Minecraft.getInstance().setScreen(new VoiceHudSettingsScreen(parent));
        }).bounds(left,y,bw,20).build());
        addRenderableWidget(Button.builder(Component.translatable("gui.done"),button->onClose())
                .bounds(width/2-100,height-28,200,20).build());
    }

    private static String nextStyle(String style) {
        return switch(style) {
            case VoiceSettings.HUD_STYLE_BOTH -> VoiceSettings.HUD_STYLE_NAME_ONLY;
            case VoiceSettings.HUD_STYLE_NAME_ONLY -> VoiceSettings.HUD_STYLE_SKIN_ONLY;
            default -> VoiceSettings.HUD_STYLE_BOTH;
        };
    }
    private Component styleLabel() {
        String key=switch(settings.hudStyle()) {
            case VoiceSettings.HUD_STYLE_NAME_ONLY -> "screen.justvoice.hud_style_name";
            case VoiceSettings.HUD_STYLE_SKIN_ONLY -> "screen.justvoice.hud_style_skin";
            default -> "screen.justvoice.hud_style_both";
        };
        return Component.translatable("screen.justvoice.hud_style",Component.translatable(key));
    }
    private Component meterLabel() {
        String key=settings.hudShowsVoiceMeter()?"screen.justvoice.hud_meter_on":"screen.justvoice.hud_meter_off";
        return Component.translatable("screen.justvoice.hud_meter",Component.translatable(key));
    }
    private Component positionLabel() {
        String key=settings.hudMeterBelow()?"screen.justvoice.hud_meter_position_below":"screen.justvoice.hud_meter_position_auto";
        return Component.translatable("screen.justvoice.hud_meter_position",Component.translatable(key));
    }
    @Override public void render(GuiGraphics g,int mx,int my,float pt) {
        super.render(g,mx,my,pt);
        g.drawCenteredString(font,title,width/2,24,0xFFFFFFFF);
        g.drawCenteredString(font,Component.translatable("screen.justvoice.hud_description"),width/2,44,0xFFAAAAAA);
        g.drawCenteredString(font,Component.translatable("screen.justvoice.hud_height_hint"),width/2,54,0xFF888888);
    }
    @Override public void onClose(){ Minecraft.getInstance().setScreen(parent); }
}
