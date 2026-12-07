package multihardcore;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Properties;
import org.slf4j.Logger;

// Paper 26.x のワールドをバニラ（Fabric）で開けるようにする。
// Paper はワールド全体の設定（ワールド生成・ゲームルール・天気・予定）をディメンションごとのフォルダに置くが、
// バニラは world/data/minecraft/ から読む。無いとシードがランダムになり起動もできないので、ワールドを読む前に写す。
// 元のファイルは消さないので、Paper に戻してもそのまま読める。
final class PaperWorldMigration {
    // Paper がオーバーワールドのフォルダに置き、バニラがワールド直下の data に置くファイル
    private static final List<String> FILES = List.of(
            "world_gen_settings.dat", "game_rules.dat", "weather.dat", "scheduled_events.dat");

    private PaperWorldMigration() {
    }

    // サーバーのフォルダ（作業フォルダ）で、ワールドを読む前に呼ぶ
    static void run(Path serverDir, Logger logger) {
        Path world = serverDir.resolve(levelName(serverDir, logger));
        Path paperData = world.resolve("dimensions/minecraft/overworld/data");
        if (!Files.isDirectory(paperData.resolve("paper"))) {
            // Paper が作ったワールドではない（または新しいワールド）
            return;
        }
        Path vanillaData = world.resolve("data/minecraft");
        for (String name : FILES) {
            Path from = paperData.resolve("minecraft").resolve(name);
            Path to = vanillaData.resolve(name);
            if (!Files.exists(from) || Files.exists(to)) {
                continue;
            }
            try {
                Files.createDirectories(vanillaData);
                Files.copy(from, to);
                logger.info("Copied Paper's {} to {} so the world opens with the same settings", name, to);
            } catch (IOException e) {
                logger.error("Could not copy {} to {}: {}", from, to, e.toString());
            }
        }
    }

    private static String levelName(Path serverDir, Logger logger) {
        Properties properties = new Properties();
        Path file = serverDir.resolve("server.properties");
        if (Files.exists(file)) {
            try (Reader reader = Files.newBufferedReader(file, StandardCharsets.ISO_8859_1)) {
                properties.load(reader);
            } catch (IOException e) {
                logger.warn("Could not read {}: {}", file, e.toString());
            }
        }
        String name = properties.getProperty("level-name", "world").trim();
        return name.isEmpty() ? "world" : name;
    }
}
