package dev.mentaschannel.justvoice.client.render;

import dev.mentaschannel.justvoice.client.assets.MicIconManager;
import dev.mentaschannel.justvoice.JustVoiceClient;
import dev.mentaschannel.justvoice.client.text.MiniMessageText;
import dev.mentaschannel.justvoice.voice.VoiceSessionManager;

import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.fabricmc.fabric.api.client.rendering.v1.hud.VanillaHudElements;
import net.minecraft.client.AttackIndicatorStatus;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.gui.components.PlayerFaceRenderer;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.locale.Language;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.client.resources.PlayerSkin;

import java.util.List;

public final class SpeakerHudRenderer {
    private static final int TEXT_COLOR=0xFFF0F2F5, METER_BACKGROUND=0xFF333B47, METER_COLOR=0xFF48D597;
    private static final ResourceLocation HAS_MUTE=ResourceLocation.fromNamespaceAndPath(JustVoiceClient.MOD_ID,"textures/gui/sprites/has_mute.png");
    private static final int ROW_GAP=3;
    private SpeakerHudRenderer() {}

    public static void register() {
        HudElementRegistry.attachElementBefore(VanillaHudElements.CHAT,
                ResourceLocation.fromNamespaceAndPath(JustVoiceClient.MOD_ID,"speaker_hud"),SpeakerHudRenderer::render);
    }

    private static void render(GuiGraphics graphics,DeltaTracker delta) {
        Minecraft client=Minecraft.getInstance();
        if(client.player==null) return;
        VoiceSessionManager manager=JustVoiceClient.getActiveSessionManager();
        if(manager==null) return;
        renderSpeakers(graphics,client,manager.getActiveSpeakers());
        renderMicrophoneIcon(graphics,manager);
    }

    private static void renderSpeakers(GuiGraphics graphics,Minecraft client,List<VoiceSessionManager.SpeakerHudEntry> speakers) {
        if(speakers.isEmpty()) return;
        var settings=JustVoiceClient.getVoiceSettings();
        boolean showNames=settings.hudShowsNames(), showSkin=settings.hudShowsSkin();
        boolean showMeter=settings.hudShowsVoiceMeter(), meterBelow=settings.hudMeterBelow();
        int rowHeight=settings.hudRowHeight(), avatarSize=rowHeight-8, maxTextWidth=0;
        if(showNames) for(var speaker:speakers)
            maxTextWidth=Math.max(maxTextWidth,client.font.width(MiniMessageText.parse(speaker.name())));
        int panelWidth;
        if(showNames) {
            int extras=(showSkin?avatarSize+(showMeter&&!meterBelow?54:20):16);
            int minWidth=showSkin?avatarSize+(showMeter&&!meterBelow?24:20):16;
            panelWidth=Math.max(minWidth,Math.min(settings.hudWidth(),maxTextWidth+extras));
        } else panelWidth=avatarSize+8;
        boolean sideMeter=showMeter&&!meterBelow&&showNames&&showSkin&&panelWidth>=avatarSize+64;
        int x=graphics.guiWidth()-8-panelWidth;
        int y=graphics.guiHeight()-34-speakers.size()*(rowHeight+ROW_GAP);
        long now=System.nanoTime();
        for(var speaker:speakers) {
            float opacity=speaker.opacity(now);
            if(opacity<=0){y+=rowHeight+ROW_GAP;continue;}
            graphics.fill(x,y,x+panelWidth,y+rowHeight,withOpacity(tintedBackground(speaker.color()),opacity));
            drawOutline(graphics,x,y,panelWidth,rowHeight,withOpacity(speaker.color(),opacity));
            if(showSkin) {
                PlayerSkin skin=PlayerSkinCache.resolve(client,speaker.skinName());
                PlayerFaceRenderer.draw(graphics,skin,showNames?x+4:x+(panelWidth-avatarSize)/2,
                        y+(rowHeight-avatarSize)/2,avatarSize,withOpacity(0xFFFFFFFF,opacity));
            }
            if(showNames) {
                Component label=MiniMessageText.parse(speaker.name());
                int textX=showSkin?x+avatarSize+8:x+4;
                int maxNameWidth=showSkin?panelWidth-avatarSize-(sideMeter?50:12):panelWidth-8;
                if(maxNameWidth>0) {
                    boolean truncated=client.font.width(label)>maxNameWidth;
                    int renderWidth=truncated?Math.max(1,maxNameWidth-client.font.width("…")):maxNameWidth;
                    net.minecraft.network.chat.FormattedText visible=truncated?client.font.substrByWidth(label,renderWidth):label;
                    FormattedCharSequence sequence=Language.getInstance().getVisualOrder(visible);
                    int textY=y+(rowHeight-9)/2, color=withOpacity(TEXT_COLOR,opacity);
                    graphics.drawString(client.font,sequence,textX,textY,color,true);
                    if(truncated) graphics.drawString(client.font,"…",textX+client.font.width(sequence),textY,color,true);
                }
            }
            if(showMeter) {
                if(sideMeter) drawMiniMeter(graphics,x+panelWidth-31,y+rowHeight/2-3,22,6,speaker.inputLevel(),opacity);
                else drawMiniMeter(graphics,x+4,y+rowHeight-4,Math.max(1,panelWidth-8),2,speaker.inputLevel(),opacity);
            }
            y+=rowHeight+ROW_GAP;
        }
    }

    private static void renderMicrophoneIcon(GuiGraphics graphics,VoiceSessionManager manager) {
        if(!manager.isConnected()) return;
        int size=16, hotbarRight=graphics.guiWidth()/2+91;
        AttackIndicatorStatus status=Minecraft.getInstance().options.attackIndicator().get();
        int x=hotbarRight+(status==AttackIndicatorStatus.HOTBAR?24:4), y=graphics.guiHeight()-size-4;
        x=Math.max(2,Math.min(x,graphics.guiWidth()-size-2));
        boolean muted=manager.isServerMuted();
        ResourceLocation texture=muted?HAS_MUTE:MicIconManager.texture();
        int texW=muted?16:MicIconManager.textureWidth(), texH=muted?16:MicIconManager.textureHeight();
        float scale=Math.min(size/(float)texW,size/(float)texH);
        int drawW=Math.max(1,Math.round(texW*scale)), drawH=Math.max(1,Math.round(texH*scale));
        graphics.blit(RenderPipelines.GUI_TEXTURED,texture,x+(size-drawW)/2,y+(size-drawH)/2,
                0.0f,0.0f,drawW,drawH,texW,texH,texW,texH,
                manager.isMicrophoneActive()?0xFFFFFFFF:0x66FFFFFF);
    }


    private static void drawOutline(GuiGraphics graphics, int x, int y, int width, int height, int color) {
        graphics.fill(x, y, x + width, y + 1, color);
        graphics.fill(x, y + height - 1, x + width, y + height, color);
        graphics.fill(x, y + 1, x + 1, y + height - 1, color);
        graphics.fill(x + width - 1, y + 1, x + width, y + height - 1, color);
    }

    private static int tintedBackground(int color) {
        int r=Math.round(((color>>>16)&255)*0.18f),g=Math.round(((color>>>8)&255)*0.18f),b=Math.round((color&255)*0.18f);
        return 0xB8000000|(r<<16)|(g<<8)|b;
    }
    private static void drawMiniMeter(GuiGraphics g,int x,int y,int w,int h,float raw,float opacity) {
        float level=Math.max(0,Math.min(1,raw));
        g.fill(x,y,x+w,y+h,withOpacity(METER_BACKGROUND,opacity));
        int fill=Math.round(w*level);
        if(fill>0)g.fill(x,y,x+fill,y+h,withOpacity(METER_COLOR,opacity));
    }
    private static int withOpacity(int color,float opacity) {
        int alpha=Math.round(((color>>>24)&255)*Math.max(0,Math.min(1,opacity)));
        return (color&0x00ffffff)|(alpha<<24);
    }
}
