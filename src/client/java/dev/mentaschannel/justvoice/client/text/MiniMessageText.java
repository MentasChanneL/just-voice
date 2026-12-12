package dev.mentaschannel.justvoice.client.text;

import net.kyori.adventure.platform.modcommon.MinecraftClientAudiences;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.minecraft.network.chat.Component;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Parses server-provided display names into native Minecraft text components.
 *
 * The formatted-text preset allows visual formatting while disallowing click
 * events, hover events, and text insertion from remote display names.
 */
public final class MiniMessageText {
    private static final int CACHE_LIMIT = 512;

    private static final MiniMessage MINI_MESSAGE =
            MiniMessage.builder(MiniMessage.Preset.FORMATTED_TEXT).build();

    private static final Map<String, Component> CACHE =
            Collections.synchronizedMap(new LinkedHashMap<>(128, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, Component> eldest) {
                    return size() > CACHE_LIMIT;
                }
            });

    private MiniMessageText() {
    }

    public static Component parse(String input) {
        String source = input == null ? "" : input;
        Component cached = CACHE.get(source);
        if (cached != null) {
            return cached;
        }

        Component parsed;
        try {
            parsed = MinecraftClientAudiences.of().nonWrappingSerializer()
                    .serialize(MINI_MESSAGE.deserialize(source));
        } catch (RuntimeException exception) {
            // Keep the name visible even if an unexpected parser/conversion error occurs.
            parsed = Component.literal(source);
        }

        CACHE.put(source, parsed);
        return parsed;
    }

    public static String plainText(String input) {
        return parse(input).getString();
    }
}
