package multihardcore;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.core.UUIDUtil;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import org.slf4j.Logger;

// ワールドごとの ID。ワールドを作り直すと変わるので、作り直しの検知に使う。
// Paper 版はワールドの UID を使っていたので、Paper が残したワールドなら同じ値を引き継ぐ。
final class WorldId {
    // この MOD が ID を保存するファイル（ワールドと一緒に消える）
    private static final String FILE_NAME = "multihardcore-world-id.txt";
    // Paper 26.x がワールドの UID を保存しているファイル
    private static final String PAPER_METADATA = "dimensions/minecraft/overworld/data/paper/metadata.dat";

    private WorldId() {
    }

    static String resolve(Path worldDir, Logger logger) {
        Path file = worldDir.resolve(FILE_NAME);
        try {
            if (Files.exists(file)) {
                String saved = Files.readString(file, StandardCharsets.UTF_8).trim();
                return UUID.fromString(saved).toString();
            }
        } catch (IOException | IllegalArgumentException e) {
            logger.warn("Could not read {}: {}", file, e.toString());
        }
        String id = readPaperUid(worldDir.resolve(PAPER_METADATA), logger)
                .map(uuid -> {
                    logger.info("Using the world UID that Paper saved: {}", uuid);
                    return uuid.toString();
                })
                .orElseGet(() -> UUID.randomUUID().toString());
        try {
            Files.createDirectories(worldDir);
            Files.writeString(file, id + "\n", StandardCharsets.UTF_8);
        } catch (IOException e) {
            logger.error("Could not save {}: {}", file, e.toString());
        }
        return id;
    }

    private static Optional<UUID> readPaperUid(Path metadata, Logger logger) {
        if (!Files.exists(metadata)) {
            return Optional.empty();
        }
        try {
            CompoundTag root = NbtIo.readCompressed(metadata, NbtAccounter.unlimitedHeap());
            return root.getCompound("data")
                    .flatMap(data -> data.getIntArray("uuid"))
                    .filter(ints -> ints.length == 4)
                    .map(UUIDUtil::uuidFromIntArray);
        } catch (IOException | RuntimeException e) {
            logger.warn("Could not read Paper's world UID from {}: {}", metadata, e.toString());
            return Optional.empty();
        }
    }
}
