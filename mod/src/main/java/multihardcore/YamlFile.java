package multihardcore;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.yaml.snakeyaml.DumperOptions;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;

// Paper 版（Bukkit の YamlConfiguration）と同じ形式の yml を読み書きする。
// キーは "a.b.c" のようにドットでたどる。Paper の画像に戻しても同じファイルを読める。
final class YamlFile {
    private final Path file;
    private final Logger logger;
    private Map<String, Object> root = new LinkedHashMap<>();

    private YamlFile(Path file, Logger logger) {
        this.file = file;
        this.logger = logger;
    }

    // ファイルが無ければ空のまま。壊れていたら退避して空から始める
    static YamlFile load(Path file, Logger logger) {
        YamlFile yaml = new YamlFile(file, logger);
        if (!Files.exists(file)) {
            return yaml;
        }
        LoaderOptions options = new LoaderOptions();
        // Discord のメッセージ ID など大きなファイルでも読めるようにする
        options.setCodePointLimit(64 * 1024 * 1024);
        try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            Object loaded = new Yaml(options).load(reader);
            if (loaded instanceof Map<?, ?> map) {
                yaml.root = normalize(map);
            }
        } catch (IOException | RuntimeException e) {
            logger.error("Could not read {}: {}", file, e.toString());
            try {
                Files.copy(file, file.resolveSibling(file.getFileName() + ".broken"), StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException ignored) {
            }
        }
        return yaml;
    }

    static YamlFile empty(Path file, Logger logger) {
        return new YamlFile(file, logger);
    }

    // Bukkit はキーをすべて文字列として扱う（例: records の '1'）。数値のキーも文字列にそろえる
    @SuppressWarnings("unchecked")
    private static Map<String, Object> normalize(Map<?, ?> map) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : map.entrySet()) {
            Object value = entry.getValue();
            if (value instanceof Map<?, ?> child) {
                value = normalize(child);
            }
            out.put(String.valueOf(entry.getKey()), value);
        }
        return out;
    }

    Object get(String path) {
        Object node = root;
        for (String key : path.split("[.]")) {
            if (!(node instanceof Map<?, ?> map)) {
                return null;
            }
            node = map.get(key);
        }
        return node;
    }

    boolean contains(String path) {
        return get(path) != null;
    }

    String getString(String path) {
        Object value = get(path);
        return value == null || value instanceof Map ? null : value.toString();
    }

    String getString(String path, String fallback) {
        String value = getString(path);
        return value != null ? value : fallback;
    }

    long getLong(String path) {
        Object value = get(path);
        if (value instanceof Number number) {
            return number.longValue();
        }
        if (value instanceof String text) {
            try {
                return Long.parseLong(text.trim());
            } catch (NumberFormatException ignored) {
            }
        }
        return 0L;
    }

    List<String> getStringList(String path) {
        List<String> out = new ArrayList<>();
        if (get(path) instanceof List<?> list) {
            for (Object item : list) {
                out.add(String.valueOf(item));
            }
        }
        return out;
    }

    // 直下のキーの一覧（Bukkit の getKeys(false)）
    Set<String> keys(String path) {
        Object node = path.isEmpty() ? root : get(path);
        if (node instanceof Map<?, ?> map) {
            @SuppressWarnings("unchecked")
            Set<String> keys = ((Map<String, Object>) map).keySet();
            return keys;
        }
        return Set.of();
    }

    // null を入れるとキーを消す（Bukkit と同じ）
    @SuppressWarnings("unchecked")
    void set(String path, Object value) {
        String[] keys = path.split("[.]");
        Map<String, Object> node = root;
        for (int i = 0; i < keys.length - 1; i++) {
            Object child = node.get(keys[i]);
            if (!(child instanceof Map)) {
                if (value == null) {
                    return;
                }
                child = new LinkedHashMap<String, Object>();
                node.put(keys[i], child);
            }
            node = (Map<String, Object>) child;
        }
        if (value == null) {
            node.remove(keys[keys.length - 1]);
        } else {
            node.put(keys[keys.length - 1], value);
        }
    }

    // 一時ファイルに書いてから置き換えるので、書き込み中に落ちても前の内容が残る
    synchronized boolean save() {
        DumperOptions options = new DumperOptions();
        options.setDefaultFlowStyle(DumperOptions.FlowStyle.BLOCK);
        options.setIndent(2);
        options.setWidth(80);
        options.setAllowUnicode(true);
        try {
            Files.createDirectories(file.getParent());
            Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
            try (Writer writer = Files.newBufferedWriter(tmp, StandardCharsets.UTF_8)) {
                if (!root.isEmpty()) {
                    new Yaml(options).dump(root, writer);
                } else {
                    writer.write("{}\n");
                }
            }
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            return true;
        } catch (IOException e) {
            logger.error("Could not save {}: {}", file, e.toString());
            return false;
        }
    }
}
