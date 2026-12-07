package multihardcore;

import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import net.minecraft.ChatFormatting;
import net.minecraft.core.HolderLookup;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.ComponentSerialization;
import net.minecraft.network.chat.MutableComponent;

// チャットのテキストと JSON（Paper 版が history.yml / state.yml に保存した形式）の相互変換
final class Texts {
    private Texts() {
    }

    static Component fromJson(String json, HolderLookup.Provider registries) {
        return ComponentSerialization.CODEC
                .parse(registries.createSerializationContext(JsonOps.INSTANCE), JsonParser.parseString(json))
                .getOrThrow();
    }

    // 読めなかったときは JSON をそのまま表示する（記録を失わないため）
    static Component fromJsonOrRaw(String json, HolderLookup.Provider registries) {
        if (json == null) {
            return Component.empty();
        }
        try {
            return fromJson(json, registries);
        } catch (RuntimeException e) {
            return Component.literal(json);
        }
    }

    static String toJson(Component component, HolderLookup.Provider registries) {
        return ComponentSerialization.CODEC
                .encodeStart(registries.createSerializationContext(JsonOps.INSTANCE), component)
                .getOrThrow()
                .toString();
    }

    static MutableComponent text(String text, ChatFormatting color) {
        return Component.literal(text).withStyle(color);
    }
}
