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
import net.fabricmc.fabric.api.client.command.v2.ClientCommands;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLevelEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents;
import net.fabricmc.fabric.api.client.screen.v1.Screens;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;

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
                Identifier.fromNamespaceAndPath(MOD_ID, "voice")
        );
        pushToTalk = KeyMappingHelper.registerKeyMapping(new KeyMapping(
                "key.justvoice.push_to_talk",
                InputConstants.Type.KEYSYM,
                InputConstants.KEY_V,
                category
        ));
        openSettings = KeyMappingHelper.registerKeyMapping(new KeyMapping(
                "key.justvoice.open_settings",
                InputConstants.Type.KEYSYM,
                0,
                category
        ));
        openPlayers = KeyMappingHelper.registerKeyMapping(new KeyMapping(
                "key.justvoice.open_players",
                InputConstants.Type.KEYSYM,
                0,
                category
        ));

        if (!config.isConfigured()) {
            LOGGER.warn("Just Voice server is not configured; edit config/just-voice/just-voice.properties.");
        }

        registerClientCommands();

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

        // NativeImage decoding and custom GPU texture registration require
        // the Minecraft render device. Initialize icons on the first client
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
                    openSettingsScreen();
                }
                while (openPlayers.consumeClick()) {
                    openPlayersScreen();
                }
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

        ClientLevelEvents.AFTER_CLIENT_LEVEL_CHANGE.register((_, level) -> observeClientWorld(level));

        ClientPlayConnectionEvents.DISCONNECT.register((_, _) -> {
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
     * Adds the microphone shortcut without moving vanilla menu controls.
     * Minecraft 26.1 places accessibility/language controls close to the
     * regular menu buttons, so shifting those widgets can make them overlap.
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
     * Adds the microphone shortcut to the left of the title screen's language icon.
     * Minecraft 26.1 places the language and accessibility icons at opposite ends
     * of the Options/Quit row, so they must not be treated as one contiguous cluster.
     */
    private static void addTitleScreenButton(
            Minecraft client,
            net.minecraft.client.gui.screens.Screen screen
    ) {
        List<AbstractWidget> widgets = Screens.getWidgets(screen);
        List<AbstractWidget> iconRow = findPauseIconRow(widgets, 2);
        if (iconRow.isEmpty()) {
            LOGGER.warn("Could not find the title-screen language/accessibility icons; "
                    + "Just Voice shortcut was not added.");
            return;
        }

        iconRow.sort(Comparator.comparingInt(AbstractWidget::getX));
        AbstractWidget first = iconRow.getFirst();
        AbstractWidget last = iconRow.getLast();
        int width = first.getWidth();
        int height = first.getHeight();
        int y = first.getY();

        // In the 26.1 title screen, the language button is immediately left of
        // Options. Put Just Voice one icon-width before Language.
        int x = first.getX() - width - 4;
        if (x < 4 || intersectsAny(widgets, x, y, width, height)) {
            int rightX = last.getRight() + 4;
            if (rightX + width <= screen.width - 4
                    && !intersectsAny(widgets, rightX, y, width, height)) {
                x = rightX;
            } else {
                WidgetPosition position = findFreeWidgetPosition(
                        screen, widgets, first.getX() - width - 4, y, width, height
                );
                if (position == null) {
                    LOGGER.warn("No free position beside the title-screen utility icons; "
                            + "Just Voice shortcut was not added.");
                    return;
                }
                x = position.x();
                y = position.y();
            }
        }

        widgets.add(new PauseMicButton(
                x,
                y,
                width,
                height,
                () -> client.setScreen(new JustVoicePlayersScreen(screen, 0))
        ));
        LOGGER.info("Added Just Voice title-screen shortcut at ({}, {}).", x, y);
    }

    /**
     * Places the settings shortcut beside the pause menu's feedback controls.
     * This anchors it to known vanilla buttons instead of guessing a row from
     * unrelated small widgets.
     */
    private static void addPauseScreenButton(
            Minecraft client,
            net.minecraft.client.gui.screens.Screen screen
    ) {
        List<AbstractWidget> widgets = Screens.getWidgets(screen);
        Button feedbackButton = null;
        Button reportButton = null;
        String feedbackLabel = Component.translatable("menu.sendFeedback").getString();
        String reportLabel = Component.translatable("menu.reportBugs").getString();

        for (AbstractWidget widget : widgets) {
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

        int iconSize = 20;
        if (feedbackButton != null && reportButton != null) {
            int iconY = reportButton.getY() + (reportButton.getHeight() - iconSize) / 2;
            int rightX = reportButton.getRight() + 4;
            if (rightX + iconSize <= screen.width - 4
                    && !intersectsAny(widgets, rightX, iconY, iconSize, iconSize)) {
                addPauseSettingsIcon(client, screen, widgets, rightX, iconY, iconSize);
                return;
            }

            int leftX = feedbackButton.getX() - iconSize - 4;
            int feedbackY = feedbackButton.getY()
                    + (feedbackButton.getHeight() - iconSize) / 2;
            if (leftX >= 4
                    && !intersectsAny(widgets, leftX, feedbackY, iconSize, iconSize)) {
                addPauseSettingsIcon(client, screen, widgets, leftX, feedbackY, iconSize);
                return;
            }
        }

        // Fallback for pause-screen variants without the vanilla feedback row.
        WidgetPosition position = findFreeWidgetPosition(
                screen,
                widgets,
                screen.width - iconSize - 8,
                screen.height - iconSize - 36,
                iconSize,
                iconSize
        );
        if (position == null) {
            LOGGER.warn("Could not find a free position for the Just Voice settings shortcut "
                    + "on {}.", screen.getClass().getSimpleName());
            return;
        }

        addPauseSettingsIcon(
                client, screen, widgets, position.x(), position.y(), iconSize
        );
    }

    private static void addPauseSettingsIcon(
            Minecraft client,
            net.minecraft.client.gui.screens.Screen screen,
            List<AbstractWidget> widgets,
            int x,
            int y,
            int size
    ) {
        widgets.add(new PauseMicButton(
                x,
                y,
                size,
                size,
                () -> client.setScreen(new JustVoiceConfigScreen(screen))
        ));
        LOGGER.info("Added Just Voice pause-settings shortcut at ({}, {}).", x, y);
    }

    private record WidgetPosition(int x, int y) {
    }

    private static List<AbstractWidget> findPauseIconRow(
            List<AbstractWidget> widgets,
            int minimumButtons
    ) {
        Map<Integer, List<AbstractWidget>> rows = new HashMap<>();
        for (AbstractWidget widget : widgets) {
            int width = widget.getWidth();
            int height = widget.getHeight();
            if (width < 16 || width > 28
                    || height < 16 || height > 28
                    || Math.abs(width - height) > 3) {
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

    private static boolean intersectsAny(
            List<? extends AbstractWidget> widgets,
            int x,
            int y,
            int width,
            int height
    ) {
        for (AbstractWidget widget : widgets) {
            boolean overlaps = x < widget.getRight()
                    && x + width > widget.getX()
                    && y < widget.getY() + widget.getHeight()
                    && y + height > widget.getY();
            if (overlaps) {
                return true;
            }
        }
        return false;
    }

    private static WidgetPosition findFreeWidgetPosition(
            net.minecraft.client.gui.screens.Screen screen,
            List<AbstractWidget> widgets,
            int preferredX,
            int preferredY,
            int width,
            int height
    ) {
        int padding = 2;
        int margin = 4;
        if (screen.width < width + margin * 2 || screen.height < height + margin * 2) {
            return null;
        }

        List<Integer> xCandidates = new ArrayList<>();
        for (int x = margin; x <= screen.width - width - margin; x += 2) {
            xCandidates.add(x);
        }
        xCandidates.sort(Comparator.comparingInt(x -> Math.abs(x - preferredX)));

        List<Integer> yCandidates = new ArrayList<>();
        for (int y = margin; y <= screen.height - height - margin; y += 2) {
            yCandidates.add(y);
        }
        yCandidates.sort(Comparator.comparingInt(y -> Math.abs(y - preferredY)));

        for (int y : yCandidates) {
            for (int x : xCandidates) {
                boolean blocked = false;
                for (AbstractWidget widget : widgets) {
                    if (x < widget.getRight() + padding
                            && x + width > widget.getX() - padding
                            && y < widget.getY() + widget.getHeight() + padding
                            && y + height > widget.getY() - padding) {
                        blocked = true;
                        break;
                    }
                }
                if (!blocked) {
                    return new WidgetPosition(x, y);
                }
            }
        }
        return null;
    }

    /** A square microphone button with a visible vanilla-like pixel frame. */
    private static final class PauseMicButton extends Button {
        private PauseMicButton(int x, int y, int width, int height, Runnable onPress) {
            super(
                    x,
                    y,
                    width,
                    height,
                    Component.empty(),
                    button -> onPress.run(),
                    DEFAULT_NARRATION
            );
            setTooltip(Tooltip.create(Component.translatable("screen.justvoice.pause_button")));
        }

        @Override
        protected void extractContents(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
            String textureName = !active
                    ? "mic_button_disabled.png"
                    : isHoveredOrFocused()
                            ? "mic_button_highlighted.png"
                            : "mic_button.png";
            Identifier texture = Identifier.fromNamespaceAndPath(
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
                    0x00FFFFFF | (Math.round(getAlpha() * 255.0f) << 24)
            );
        }
    }

    private void registerClientCommands() {
        ClientCommandRegistrationCallback.EVENT.register((dispatcher, registryAccess) ->
                dispatcher.register(ClientCommands.literal("justvoice")
                        .then(ClientCommands.literal("on").executes(context -> {
                            sessionManager.setEnabled(true);
                            return 1;
                        }))
                        .then(ClientCommands.literal("off").executes(context -> {
                            resetPushToTalkToggle();
                            sessionManager.setEnabled(false);
                            return 1;
                        }))
                        .then(ClientCommands.literal("join").executes(context -> {
                            sessionManager.join();
                            return 1;
                        }))
                        .then(ClientCommands.literal("leave").executes(context -> {
                            resetPushToTalkToggle();
                            sessionManager.leave();
                            return 1;
                        }))
                        .then(ClientCommands.literal("reconnect").executes(context -> {
                            sessionManager.reconnect();
                            return 1;
                        }))
                        .then(ClientCommands.literal("list").executes(context -> {
                            showRoomRoster();
                            return 1;
                        }))
                        .then(ClientCommands.literal("players").executes(context -> {
                            openPlayersScreen();
                            return 1;
                        }))
                        .then(ClientCommands.literal("settings").executes(context -> {
                            openSettingsScreen();
                            return 1;
                        }))
                )
        );
    }

    private void openSettingsScreen() {
        Minecraft client = Minecraft.getInstance();
        client.execute(() -> {
            try {
                client.setScreen(new JustVoiceConfigScreen(client.screen));
                JustVoiceChat.info("command.justvoice.settings_opened");
            } catch (RuntimeException exception) {
                LOGGER.error("Could not open Just Voice settings screen.", exception);
                JustVoiceChat.error("command.justvoice.screen_open_failed");
            }
        });
    }

    private void openPlayersScreen() {
        Minecraft client = Minecraft.getInstance();
        client.execute(() -> {
            try {
                client.setScreen(new JustVoicePlayersScreen(client.screen, 0));
                JustVoiceChat.info("command.justvoice.manage_opened");
            } catch (RuntimeException exception) {
                LOGGER.error("Could not open Just Voice participant screen.", exception);
                JustVoiceChat.error("command.justvoice.screen_open_failed");
            }
        });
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
            case INVITE -> manager.invite(directive.token());
            case CLOSE -> {
                resetPushToTalkToggle();
                manager.close();
            }
        }
        return true;
    }
}
