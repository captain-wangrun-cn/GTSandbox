package work.wstudio.gtsandbox.modelpack;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.logging.LogUtils;
import org.slf4j.Logger;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;

/**
 * 官方内置模型包自动释放器与白名单校验器（双端安全）：
 * <ul>
 *   <li>读取 {@code /default_model_packs/index.json} 清单（100% 兼容生产 {@code .jar} 与开发环境）；</li>
 *   <li>若 {@code data/gtsandbox/models/<folder>/} 与同名 {@code .zip} 均不存在，自动从模组内复制释放；</li>
 *   <li>已存在的文件夹绝不覆盖，保留玩家自定义修改；</li>
 *   <li>仅存在于官方清单中的 {@code packId} 会被标记为 {@code BUILTIN}（防止第三方模型包冒充内置）。</li>
 * </ul>
 */
public final class DefaultModelPackExtractor {

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final String RESOURCE_ROOT = "default_model_packs/";
    private static final String INDEX_RESOURCE = RESOURCE_ROOT + "index.json";

    private static volatile Set<String> builtinPackIds = Set.of("anime", "shalin", "aileen");

    private DefaultModelPackExtractor() {
    }

    /**
     * 判断指定 {@code packId} 是否为官方随模组内置的模型包。
     */
    public static boolean isBuiltinPackId(String packId) {
        if (packId == null || packId.isBlank()) {
            return false;
        }
        return builtinPackIds.contains(packId.trim().toLowerCase(Locale.ROOT));
    }

    /**
     * 确保官方内置模型包已存在于 {@code modelsDir}；缺失时自动从模组资源复制释放。
     */
    public static void ensureExtracted(Path modelsDir) {
        String indexJson = readClasspathUtf8(INDEX_RESOURCE);
        if (indexJson == null || indexJson.isBlank()) {
            LOGGER.warn("[GTSandbox][ModelPack] 未找到内置模型包索引: {}", INDEX_RESOURCE);
            return;
        }

        JsonObject root = JsonParser.parseString(indexJson).getAsJsonObject();
        if (!root.has("packs") || !root.get("packs").isJsonArray()) {
            return;
        }

        Set<String> discoveredIds = new LinkedHashSet<>();
        for (JsonElement packEl : root.getAsJsonArray("packs")) {
            if (!packEl.isJsonObject()) {
                continue;
            }
            JsonObject packObj = packEl.getAsJsonObject();
            String packId = getString(packObj, "packId");
            String folder = ModelPackContentReader.normalizeRelativePath(getString(packObj, "folder"));
            if (packId == null || packId.isBlank() || folder == null) {
                continue;
            }
            discoveredIds.add(packId.trim().toLowerCase(Locale.ROOT));

            Path targetDir = modelsDir.resolve(folder);
            Path targetZip = modelsDir.resolve(folder + ".zip");
            if (Files.exists(targetDir) || Files.exists(targetZip)) {
                continue;
            }

            if (!packObj.has("files") || !packObj.get("files").isJsonArray()) {
                continue;
            }
            int copied = copyPackFiles(folder, packObj.getAsJsonArray("files"), targetDir);
            if (copied > 0) {
                LOGGER.info("[GTSandbox][ModelPack] 已自动释放官方内置模型包 {} ({} 个文件) -> {}",
                        packId, copied, targetDir);
            }
        }

        if (!discoveredIds.isEmpty()) {
            builtinPackIds = Collections.unmodifiableSet(discoveredIds);
        }
    }

    private static int copyPackFiles(String folder, JsonArray filesArray, Path targetDir) {
        int copied = 0;
        for (JsonElement fileEl : filesArray) {
            if (!fileEl.isJsonPrimitive()) {
                continue;
            }
            String relPath = ModelPackContentReader.normalizeRelativePath(fileEl.getAsString());
            if (relPath == null) {
                continue;
            }
            String resourcePath = RESOURCE_ROOT + folder + "/" + relPath;
            Path destFile = targetDir.resolve(relPath).normalize();
            if (!destFile.startsWith(targetDir.toAbsolutePath().normalize())) {
                continue;
            }
            try (InputStream in = openClasspathStream(resourcePath)) {
                if (in == null) {
                    LOGGER.warn("[GTSandbox][ModelPack] 内置资源缺失: {}", resourcePath);
                    continue;
                }
                Files.createDirectories(destFile.getParent());
                Files.copy(in, destFile);
                copied++;
            } catch (IOException ex) {
                LOGGER.error("[GTSandbox][ModelPack] 释放内置模型包文件失败: {} -> {}", resourcePath, destFile, ex);
            }
        }
        return copied;
    }

    private static String readClasspathUtf8(String path) {
        try (InputStream in = openClasspathStream(path)) {
            if (in == null) {
                return null;
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException ex) {
            LOGGER.error("[GTSandbox][ModelPack] 读取内置索引失败: {}", path, ex);
            return null;
        }
    }

    private static InputStream openClasspathStream(String path) {
        ClassLoader loader = DefaultModelPackExtractor.class.getClassLoader();
        InputStream stream = loader != null ? loader.getResourceAsStream(path) : null;
        if (stream == null) {
            stream = DefaultModelPackExtractor.class.getResourceAsStream("/" + path);
        }
        return stream;
    }

    private static String getString(JsonObject obj, String key) {
        return obj.has(key) && obj.get(key).isJsonPrimitive()
                ? obj.get(key).getAsString()
                : null;
    }
}
