package dev.mentaschannel.justvoice.client.text;

import net.kyori.adventure.platform.modcommon.MinecraftClientAudiences;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import net.kyori.adventure.text.minimessage.tag.standard.StandardTags;
import net.minecraft.network.chat.Component;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/** Parses display names using formatting-only MiniMessage tags. */
public final class MiniMessageText {
    private static final int CACHE_LIMIT = 512;

    private static final TagResolver FORMATTING_TAGS = TagResolver.builder()
            .resolver(StandardTags.color())
            .resolver(StandardTags.decorations())
            .resolver(StandardTags.gradient())
            .resolver(StandardTags.rainbow())
            .resolver(StandardTags.reset())
            .resolver(StandardTags.transition())
            .resolver(StandardTags.font())
            .resolver(StandardTags.newline())
            .resolver(StandardTags.space())
            .build();

    private static final MiniMessage MINI_MESSAGE = MiniMessage.builder()
            .tags(FORMATTING_TAGS)
            .build();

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
        if (cached != null) return cached;
        Component parsed;
        try {
            parsed = MinecraftClientAudiences.of().nonWrappingSerializer()
                    .serialize(MINI_MESSAGE.deserialize(source));
        } catch (RuntimeException exception) {
            parsed = Component.literal(source);
        }
        CACHE.put(source, parsed);
        return parsed;
    }

    public static String plainText(String input) {
        return parse(input).getString();
    }
}
