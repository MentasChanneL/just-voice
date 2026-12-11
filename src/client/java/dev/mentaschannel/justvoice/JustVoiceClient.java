package dev.mentaschannel.justvoice;

import com.mojang.blaze3d.platform.InputConstants;

import dev.mentaschannel.justvoice.client.assets.MicIconManager;
import dev.mentaschannel.justvoice.client.gui.JustVoiceConfigScreen;
import dev.mentaschannel.justvoice.client.gui.JustVoicePlayersScreen;
import dev.mentaschannel.justvoice.client.render.SpeakerHudRenderer;
import dev.mentaschannel.justvoice.client.render.PlayerSkinCache;
import dev.mentaschannel.justvoice.client.render.VoiceOverheadRenderLayer;
import dev.mentaschannel.justvoice.voice.VoiceClientConfig;
import dev.mentaschannel.justvoice.voice.VoiceDirective;
import dev.mentaschannel.justvoice.voice.VoicePeerProfile;
import dev.mentaschannel.justvoice.voice.VoiceSessionManager;
import dev.mentaschannel.justvoice.voice.VoiceSettings;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandManager;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientWorldEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents;
import net.fabricmc.fabric.api.client.screen.v1.Screens;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Client-only entrypoint. Voice directives are accepted only from server
 * action-bar messages; player-authored chat is never used for credentials.
 */
public final class JustVoiceClient implements ClientModInitializer {
    public static final String MOD_ID = "justvoice";
    private static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

    private static volatile VoiceSessionManager activeSessionManager;
    private static volatile VoiceSettings voiceSettings;

    private VoiceSessionManager sessionManager;
    private KeyMapping pushToTalk;
    private KeyMapping openSettings;
    private KeyMapping openPlayers;
    private boolean microphoneIconsInitialized;
    private boolean pendingSettingsOpen;
    private boolean pendingPlayersOpen;
    private static volatile boolean togglePushToTalkDown;
    private long observedWorldSeed;
    private boolean hasObservedWorldSeed;

    @Override
    public void onInitializeClient() {
        var modConfigDirectory = FabricLoader.getInstance().getConfigDir().resolve("just-voice");
        VoiceClientConfig config = VoiceClientConfig.load(modConfigDirectory);
        voiceSettings = VoiceSettings.load(modConfigDirectory);
        sessionManager = new VoiceSessionManager(config, voiceSettings);
        activeSessionManager = sessionManager;
        SpeakerHudRenderer.register();
        VoiceOverheadRenderLayer.register();
        registerPauseMenuButton();

        KeyMapping.Category category = KeyMapping.Category.register(
                ResourceLocation.fromNamespaceAndPath(MOD_ID, "voice")
        );
        pushToTalk = KeyBindingHelper.registerKeyBinding(new KeyMapping(
                "key.justvoice.push_to_talk",
                InputConstants.Type.KEYSYM,
                InputConstants.KEY_V,
                category
        ));
        openSettings = KeyBindingHelper.registerKeyBinding(new KeyMapping(
                "key.justvoice.open_settings",
                InputConstants.Type.KEYSYM,
                0,
                category
        ));
        openPlayers = KeyBindingHelper.registerKeyBinding(new KeyMapping(
                "key.justvoice.open_players",
                InputConstants.Type.KEYSYM,
                0,
                category
        ));

        if (!config.isConfigured()) {
            LOGGER.warn("Just Voice server is not configured; edit config/just-voice/just-voice.properties.");
        }

        registerClientCommandManager();

        ClientReceiveMessageEvents.ALLOW_GAME.register((message, overlay) -> {
            if (!VoiceDirective.hasMarker(message.getString())) {
                return true;
            }

            // Overlay system-chat messages are supported as a fallback. The regular
            // /title actionbar packet is handled by ClientPacketListenerMixin below.
            if (!overlay) {
                LOGGER.warn("Ignored Just Voice directive delivered outside the action bar.");
                return false;
            }
            return !consumeActionBarDirective(message);
        });

        // NativeImage decoding and DynamicTexture registration require the
        // Minecraft render device. Initialize custom icons on the first client
        // tick instead of during Fabric's early mod-initialization phase.
        ClientTickEvents.START_CLIENT_TICK.register(client -> {
            PlayerSkinCache.capture(client);
            if (!microphoneIconsInitialized) {
                MicIconManager.reload(voiceSettings);
                microphoneIconsInitialized = true;
            }
        });

        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            if (client.screen == null) {
                while (openSettings.consumeClick()) {
                    pendingSettingsOpen = true;
                }
                while (openPlayers.consumeClick()) {
                    pendingPlayersOpen = true;
                }

                // Client commands can run while ChatScreen is still handling Enter.
                // Open queued screens only after that screen has been closed.
                displayPendingScreens(client);
            }

            if (voiceSettings.isTogglePushToTalk()) {
                while (pushToTalk.consumeClick()) {
                    if (client.screen == null) {
                        togglePushToTalkDown = !togglePushToTalkDown;
                    }
                }
                sessionManager.setPushToTalk(togglePushToTalkDown);
            } else {
                togglePushToTalkDown = false;
                sessionManager.setPushToTalk(client.screen == null && pushToTalk.isDown());
                while (pushToTalk.consumeClick()) {
                    // Drain queued click events; hold mode reads the physical key state above.
                }
            }
            sessionManager.tick();
        });

        ClientWorldEvents.AFTER_CLIENT_WORLD_CHANGE.register((_, level) -> observeClientWorld(level));

        ClientPlayConnectionEvents.DISCONNECT.register((handler, clientConnection) -> {
            hasObservedWorldSeed = false;
            resetPushToTalkToggle();
            PlayerSkinCache.clear();
            if (sessionManager != null) {
                sessionManager.closeSilently();
            }
        });

        LOGGER.info("Just Voice client initialized");
    }

    /**
     * Detects a switch to another world instance even when the Minecraft play
     * connection is reused. Dimension travel within one world keeps the same
     * world seed; a separately loaded world instance should have a different seed.
     */
    private void observeClientWorld(ClientLevel level) {
        if (level == null) {
            hasObservedWorldSeed = false;
            return;
        }

        long currentSeed = level.getSeed();
        if (hasObservedWorldSeed && currentSeed != observedWorldSeed) {
            LOGGER.info("Detected a new Minecraft world instance; closing the previous Just Voice session.");
            resetPushToTalkToggle();
            sessionManager.closeSilently();
        }

        observedWorldSeed = currentSeed;
        hasObservedWorldSeed = true;
    }

    /**
     * Adds the microphone shortcut to the small icon rows in both the pause
     * screen and the title screen.
     */
    private void registerPauseMenuButton() {
        ScreenEvents.AFTER_INIT.register((client, screen, scaledWidth, scaledHeight) -> {
            if (screen instanceof TitleScreen) {
                addTitleScreenButton(client, screen);
            } else if (screen instanceof PauseScreen) {
                addPauseScreenButton(client, screen);
            }
        });
    }

    /**
     * Adds the microphone icon next to the title-screen utility buttons.
     * Existing vanilla buttons are deliberately left at their original positions.
     */
    private static void addTitleScreenButton(Minecraft client, net.minecraft.client.gui.screens.Screen screen) {
        List<AbstractWidget> buttons = Screens.getButtons(screen);
        List<AbstractWidget> iconRow = findPauseIconRow(buttons, 2);
        if (iconRow.isEmpty()) {
            LOGGER.warn("Could not find the title-screen utility icon row; Just Voice shortcut was not added.");
            return;
        }

        iconRow.sort(Comparator.comparingInt(AbstractWidget::getX));
        AbstractWidget first = iconRow.getFirst();
        AbstractWidget last = iconRow.getLast();
        int iconWidth = first.getWidth();
        int iconHeight = first.getHeight();
        int x = last.getRight() + 4;
        int y = first.getY();

        if (x + iconWidth > screen.width - 6 || intersectsAny(buttons, x, y, iconWidth, iconHeight)) {
            x = first.getX() - iconWidth - 4;
        }
        if (x < 4 || intersectsAny(buttons, x, y, iconWidth, iconHeight)) {
            LOGGER.warn("No free space beside the title-screen utility icons; Just Voice shortcut was not added.");
            return;
        }

        buttons.add(new PauseMicButton(
                x,
                y,
                iconWidth,
                iconHeight,
                () -> client.setScreen(new JustVoicePlayersScreen(screen, 0))
        ));
    }

    /**
     * Places the compact microphone shortcut beside the pause menu's feedback
     * buttons, without relying on unrelated widgets or guessed menu positions.
     */
    private static void addPauseScreenButton(Minecraft client, net.minecraft.client.gui.screens.Screen screen) {
        List<AbstractWidget> buttons = Screens.getButtons(screen);
        Button feedbackButton = null;
        Button reportButton = null;
        String feedbackLabel = Component.translatable("menu.sendFeedback").getString();
        String reportLabel = Component.translatable("menu.reportBugs").getString();

        for (AbstractWidget widget : buttons) {
            if (!(widget instanceof Button button)) {
                continue;
            }

            String label = button.getMessage().getString();
            if (feedbackLabel.equals(label)) {
                feedbackButton = button;
            } else if (reportLabel.equals(label)) {
                reportButton = button;
            }
        }

        if (feedbackButton == null || reportButton == null) {
            LOGGER.warn("Could not find the feedback and bug-report buttons; Just Voice pause shortcut was not added.");
            return;
        }

        int iconSize = 20;
        int iconY = reportButton.getY() + (reportButton.getHeight() - iconSize) / 2;
        int rightX = reportButton.getRight() + 4;
        if (rightX + iconSize <= screen.width - 4
                && !intersectsAny(buttons, rightX, iconY, iconSize, iconSize)) {
            addPauseSettingsIcon(client, screen, buttons, rightX, iconY, iconSize);
            return;
        }

        int leftX = feedbackButton.getX() - iconSize - 4;
        int feedbackY = feedbackButton.getY() + (feedbackButton.getHeight() - iconSize) / 2;
        if (leftX >= 4 && !intersectsAny(buttons, leftX, feedbackY, iconSize, iconSize)) {
            addPauseSettingsIcon(client, screen, buttons, leftX, feedbackY, iconSize);
            return;
        }

        LOGGER.warn("No free space beside the pause menu feedback buttons for Just Voice.");
    }

    private static void addPauseSettingsIcon(
            Minecraft client,
            net.minecraft.client.gui.screens.Screen screen,
            List<AbstractWidget> buttons,
            int x,
            int y,
            int size
    ) {
        buttons.add(new PauseMicButton(
                x,
                y,
                size,
                size,
                () -> client.setScreen(new JustVoiceConfigScreen(screen)),
                Component.translatable("screen.justvoice.pause_settings_button")
        ));
        LOGGER.info("Added compact Just Voice settings icon beside pause feedback buttons at ({}, {}).", x, y);
    }

    private static boolean intersectsAny(
            List<? extends AbstractWidget> buttons,
            int x,
            int y,
            int width,
            int height
    ) {
        for (AbstractWidget widget : buttons) {
            boolean overlaps = x < widget.getRight()
                    && x + width > widget.getX()
                    && y < widget.getBottom()
                    && y + height > widget.getY();
            if (overlaps) {
                return true;
            }
        }
        return false;
    }

    private static List<AbstractWidget> findPauseIconRow(
            List<? extends AbstractWidget> widgets,
            int minimumButtons
    ) {
        Map<Integer, List<AbstractWidget>> rows = new HashMap<>();
        for (AbstractWidget widget : widgets) {
            int width = widget.getWidth();
            int height = widget.getHeight();
            if (width < 16 || width > 24 || height < 16 || height > 24
                    || Math.abs(width - height) > 2) {
                continue;
            }
            rows.computeIfAbsent(widget.getY(), ignored -> new ArrayList<>()).add(widget);
        }

        return rows.values().stream()
                .max(Comparator.comparingInt(List::size))
                .filter(row -> row.size() >= minimumButtons)
                .map(ArrayList::new)
                .orElseGet(ArrayList::new);
    }

    /** A square microphone button with a visible vanilla-like pixel frame. */
    private static final class PauseMicButton extends Button {
        private PauseMicButton(int x, int y, int width, int height, Runnable onPress) {
            this(x, y, width, height, onPress,
                    Component.translatable("screen.justvoice.pause_button"));
        }

        private PauseMicButton(
                int x,
                int y,
                int width,
                int height,
                Runnable onPress,
                Component tooltip
        ) {
            super(
                    x,
                    y,
                    width,
                    height,
                    Component.empty(),
                    button -> onPress.run(),
                    DEFAULT_NARRATION
            );
            setTooltip(Tooltip.create(tooltip));
        }

        @Override
        protected void renderWidget(
                GuiGraphics graphics,
                int mouseX,
                int mouseY,
                float partialTick
        ) {
            String textureName = !active
                    ? "mic_button_disabled.png"
                    : isHoveredOrFocused()
                            ? "mic_button_highlighted.png"
                            : "mic_button.png";
            ResourceLocation texture = ResourceLocation.fromNamespaceAndPath(
                    MOD_ID,
                    "textures/gui/sprites/widget/" + textureName
            );
            graphics.blit(
                    RenderPipelines.GUI_TEXTURED,
                    texture,
                    getX(),
                    getY(),
                    0.0f,
                    0.0f,
                    getWidth(),
                    getHeight(),
                    20,
                    20,
                    20,
                    20,
                    0x00FFFFFF | (Math.round(alpha * 255.0f) << 24)
            );
        }
    }

    private void registerClientCommandManager() {
        ClientCommandRegistrationCallback.EVENT.register((dispatcher, registryAccess) -> {
            registerCommandRoot(dispatcher, "justvoice");
            // A short alias remains usable on servers that already own /justvoice.
            registerCommandRoot(dispatcher, "jv");
        });
    }

    private void registerCommandRoot(
            com.mojang.brigadier.CommandDispatcher<net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource> dispatcher,
            String root
    ) {
        dispatcher.register(ClientCommandManager.literal(root)
                .then(ClientCommandManager.literal("on").executes(context -> {
                    sessionManager.setEnabled(true);
                    return 1;
                }))
                .then(ClientCommandManager.literal("off").executes(context -> {
                    resetPushToTalkToggle();
                    sessionManager.setEnabled(false);
                    return 1;
                }))
                .then(ClientCommandManager.literal("join").executes(context -> {
                    sessionManager.join();
                    return 1;
                }))
                .then(ClientCommandManager.literal("leave").executes(context -> {
                    resetPushToTalkToggle();
                    sessionManager.leave();
                    return 1;
                }))
                .then(ClientCommandManager.literal("reconnect").executes(context -> {
                    sessionManager.reconnect();
                    return 1;
                }))
                .then(ClientCommandManager.literal("list").executes(context -> {
                    showRoomRoster();
                    return 1;
                }))
                .then(ClientCommandManager.literal("players").executes(context -> {
                    openPlayersScreen();
                    return 1;
                }))
                .then(ClientCommandManager.literal("manage").executes(context -> {
                    openPlayersScreen();
                    return 1;
                }))
                .then(ClientCommandManager.literal("settings").executes(context -> {
                    openSettingsScreen();
                    return 1;
                }))
                .then(ClientCommandManager.literal("config").executes(context -> {
                    openSettingsScreen();
                    return 1;
                }))
        );
    }

    private void openSettingsScreen() {
        pendingSettingsOpen = true;
    }

    private void openPlayersScreen() {
        pendingPlayersOpen = true;
    }

    private void displayPendingScreens(Minecraft client) {
        if (pendingSettingsOpen) {
            pendingSettingsOpen = false;
            try {
                client.setScreen(new JustVoiceConfigScreen(null));
                JustVoiceChat.info("command.justvoice.settings_opened");
            } catch (RuntimeException exception) {
                LOGGER.error("Could not open Just Voice settings screen.", exception);
                JustVoiceChat.error("command.justvoice.screen_open_failed");
            }
        } else if (pendingPlayersOpen) {
            pendingPlayersOpen = false;
            try {
                client.setScreen(new JustVoicePlayersScreen(null, 0));
                JustVoiceChat.info("command.justvoice.manage_opened");
            } catch (RuntimeException exception) {
                LOGGER.error("Could not open Just Voice participant screen.", exception);
                JustVoiceChat.error("command.justvoice.screen_open_failed");
            }
        }
    }

    private void showRoomRoster() {
        if (!sessionManager.isConnected()) {
            JustVoiceChat.error("command.justvoice.not_connected");
            return;
        }

        sessionManager.requestRoster();
        List<VoicePeerProfile> members = sessionManager.getRoomMembers();
        JustVoiceChat.info("command.justvoice.roster_header", members.size());

        if (members.isEmpty()) {
            JustVoiceChat.warn("command.justvoice.roster_empty");
            return;
        }

        for (VoicePeerProfile member : members) {
            String label = member.name();
            if (sessionManager.isSelfPeer(member.peerId())) {
                label += " (you)";
            }
            JustVoiceChat.info("command.justvoice.roster_member", label);
        }
    }

    public static VoiceSessionManager getActiveSessionManager() {
        return activeSessionManager;
    }

    public static VoiceSettings getVoiceSettings() {
        return voiceSettings;
    }

    public static void resetPushToTalkToggle() {
        togglePushToTalkDown = false;
        VoiceSessionManager manager = activeSessionManager;
        if (manager != null) {
            manager.setPushToTalk(false);
        }
    }

    /**
     * Consumes a padded server action-bar directive. Returns true when the
     * message must be canceled, including malformed or pre-initialization cases.
     */
    public static boolean consumeActionBarDirective(Component message) {
        if (!VoiceDirective.hasMarker(message.getString())) {
            return false;
        }

        VoiceSessionManager manager = activeSessionManager;
        if (manager == null) {
            LOGGER.warn("Discarded Just Voice directive before client initialization.");
            return true;
        }

        VoiceDirective directive = VoiceDirective.parse(message.getString());
        if (directive == null) {
            LOGGER.warn("Ignored malformed Just Voice action-bar directive.");
            return true;
        }

        switch (directive.type()) {
            case INVITE -> {
                resetPushToTalkToggle();
                manager.invite(directive.token());
            }
            case CLOSE -> {
                resetPushToTalkToggle();
                manager.close();
            }
        }
        return true;
    }
}
