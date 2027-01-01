package work.wstudio.gtsandbox.modelpack;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.logging.LogUtils;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;

import work.wstudio.gtsandbox.model.GiantessModelCatalog;
import work.wstudio.gtsandbox.model.GiantessModelDescriptor;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 开源（明文）YSM 模型文件夹 / {@code .zip} 自动适配器（双端安全）：
 * <ul>
 *   <li>优先读取标准 {@code ysm.json}（兼容 {@code spec: 2} 的 {@code files.player} 结构与对象/字符串贴图数组）；</li>
 *   <li>若缺少 {@code ysm.json}，按约定目录（{@code models/main.json}、{@code textures/*.png}、{@code animations/main.animation.json}）自动探测；</li>
 *   <li>严守合规红线：检测到 {@code YSGP} 加密头立即拒收，不做任何解密。</li>
 * </ul>
 */
public final class OpenYsmPackAdapter {

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final String YSM_MANIFEST_NAME = "ysm.json";
    private static final int MAX_TEXTURE_VARIANTS = 8;

    private record TextureVariant(String name, String path) {
    }

    private OpenYsmPackAdapter() {
    }

    /**
     * 尝试将无 {@code modelpack.json} 的目录或 {@code .zip} 解析为开源 YSM 模型包清单。
     *
     * @return 解析成功返回标准 {@link ModelPackManifest}；不匹配或为加密包返回 {@code null}
     */
    @Nullable
    public static ModelPackManifest tryParse(ModelPackContentReader reader, Path sourcePath) throws IOException {
        List<String> allFiles = reader.listFiles();
        if (allFiles.isEmpty()) {
            return null;
        }

        String rawBaseName = stripZipExtension(sourcePath.getFileName().toString());
        String packId = GiantessModelCatalog.sanitizeIdSegment(rawBaseName, "ysm");
        String displayName = rawBaseName;
        String version = "1.0.0";
        String author = "开源 YSM 作者";
        String license = "未声明（请核对原模型授权）";
        String description = "由开源 YSM 文件夹/ZIP 自动适配";

        String geoPath = null;
        String animPath = null;
        List<TextureVariant> textures = new ArrayList<>();

        // 1. 若存在 ysm.json，优先读取官方明文元数据与文件路径
        if (reader.exists(YSM_MANIFEST_NAME)) {
            String rawYsm = reader.readUtf8(YSM_MANIFEST_NAME);
            if (rawYsm != null && !rawYsm.isBlank()) {
                JsonObject root = JsonParser.parseString(rawYsm).getAsJsonObject();
                JsonObject metadata = getObject(root, "metadata");
                if (metadata != null) {
                    String metaName = getString(metadata, "name", null);
                    if (metaName != null && !metaName.isBlank()) {
                        displayName = metaName.trim();
                    }
                    String metaTips = getString(metadata, "tips", null);
                    if (metaTips != null && !metaTips.isBlank()) {
                        description = metaTips.trim();
                    }
                    String metaLicense = extractLicense(metadata);
                    if (metaLicense != null && !metaLicense.isBlank()) {
                        license = metaLicense;
                    }
                    String metaAuthors = extractAuthors(metadata);
                    if (metaAuthors != null && !metaAuthors.isBlank()) {
                        author = metaAuthors;
                    }
                }

                JsonObject files = getObject(root, "files");
                JsonObject playerFiles = files != null ? getObject(files, "player") : null;
                if (playerFiles != null) {
                    geoPath = extractMainPath(playerFiles, "model");
                    animPath = extractMainPath(playerFiles, "animation");
                    extractDeclaredTextures(playerFiles, reader, textures);
                }
            }
        }

        // 2. 缺失字段或无 ysm.json 时，按常见开源 YSM 目录结构自动回退探测
        if (geoPath == null || !reader.exists(geoPath)) {
            geoPath = detectMainGeo(allFiles);
        }
        if (geoPath == null) {
            return null;
        }

        // 3. 严守合规红线：检测加密 YSGP 头，一旦命中直接整包拒收
        if (reader.isEncryptedYsmFile(geoPath)) {
            LOGGER.warn("[GTSandbox][YSM] 拒收加密 YSM 模型包（检测到 YSGP 加密头，不做解密）: {} -> {}",
                    sourcePath.getFileName(), geoPath);
            return null;
        }

        if (textures.isEmpty()) {
            detectFallbackTextures(allFiles, textures);
        }
        if (textures.isEmpty()) {
            LOGGER.debug("[GTSandbox][YSM] 跳过无有效主贴图的候选包: {}", sourcePath.getFileName());
            return null;
        }

        if (animPath == null || !reader.exists(animPath)) {
            animPath = detectMainAnimation(allFiles);
        }
        if (animPath != null && reader.isEncryptedYsmFile(animPath)) {
            LOGGER.warn("[GTSandbox][YSM] 动画文件为 YSGP 加密格式，已跳过动画并回退程序化 IK: {} -> {}",
                    sourcePath.getFileName(), animPath);
            animPath = null;
        }

        // 4. 构造模型条目（多贴图自动注册为独立外观变体，最多 MAX_TEXTURE_VARIANTS 个）
        List<ModelPackManifest.ModelEntry> models = new ArrayList<>();
        Map<String, Integer> usedNames = new LinkedHashMap<>();
        int count = Math.min(textures.size(), MAX_TEXTURE_VARIANTS);
        for (int i = 0; i < count; i++) {
            TextureVariant variant = textures.get(i);
            String baseVariant = GiantessModelCatalog.sanitizeIdSegment(variant.name(), "variant_" + (i + 1));
            int dup = usedNames.getOrDefault(baseVariant, 0);
            usedNames.put(baseVariant, dup + 1);
            String modelName = dup == 0 ? baseVariant : baseVariant + "_" + (dup + 1);
            String modelId = GiantessModelCatalog.MODEL_PACK_PREFIX + packId + "/" + modelName;
            String modelDisplay = count == 1 ? displayName : displayName + " (" + variant.name() + ")";

            models.add(new ModelPackManifest.ModelEntry(
                    modelId,
                    packId,
                    modelName,
                    modelDisplay,
                    author,
                    license,
                    description,
                    true,
                    geoPath,
                    variant.path(),
                    animPath,
                    null,
                    null,
                    null,
                    Map.of(),
                    ModelPackManifest.AlignmentConfig.DEFAULT,
                    GiantessModelDescriptor.HorizonPalette.ANIME_DEFAULT,
                    "开源 YSM 自动适配"
            ));
        }

        String sha256 = reader.computeSha256();
        LOGGER.info("[GTSandbox][YSM] 已识别开源 YSM 模型包: {} (packId={}, 变体数={}, geo={}, anim={})",
                sourcePath.getFileName(), packId, models.size(), geoPath, animPath != null ? animPath : "无");
        return new ModelPackManifest(
                ModelPackManifest.CURRENT_FORMAT_VERSION,
                packId,
                displayName,
                version,
                author,
                license,
                description,
                sha256,
                List.copyOf(models),
                Map.of()
        );
    }

    @Nullable
    private static String extractMainPath(JsonObject playerFiles, String sectionKey) {
        if (!playerFiles.has(sectionKey)) {
            return null;
        }
        JsonElement section = playerFiles.get(sectionKey);
        if (section.isJsonPrimitive()) {
            return ModelPackContentReader.normalizeRelativePath(section.getAsString());
        }
        if (section.isJsonObject()) {
            JsonObject obj = section.getAsJsonObject();
            String main = getString(obj, "main", null);
            if (main != null) {
                return ModelPackContentReader.normalizeRelativePath(main);
            }
        }
        return null;
    }

    private static void extractDeclaredTextures(
            JsonObject playerFiles,
            ModelPackContentReader reader,
            List<TextureVariant> out
    ) {
        if (!playerFiles.has("texture") || !playerFiles.get("texture").isJsonArray()) {
            return;
        }
        JsonArray arr = playerFiles.getAsJsonArray("texture");
        for (JsonElement element : arr) {
            if (out.size() >= MAX_TEXTURE_VARIANTS) {
                break;
            }
            if (element.isJsonPrimitive()) {
                String path = ModelPackContentReader.normalizeRelativePath(element.getAsString());
                if (path != null && path.toLowerCase(Locale.ROOT).endsWith(".png") && reader.exists(path)) {
                    out.add(new TextureVariant(stripPngName(path), path));
                }
            } else if (element.isJsonObject()) {
                JsonObject obj = element.getAsJsonObject();
                String uvPath = ModelPackContentReader.normalizeRelativePath(getString(obj, "uv", null));
                if (uvPath == null || !reader.exists(uvPath)) {
                    continue;
                }
                String name = getString(obj, "name", stripPngName(uvPath));
                out.add(new TextureVariant(name != null && !name.isBlank() ? name.trim() : stripPngName(uvPath), uvPath));
            }
        }
    }

    @Nullable
    private static String detectMainGeo(List<String> allFiles) {
        String fallback = null;
        for (String path : allFiles) {
            String lower = path.toLowerCase(Locale.ROOT);
            if (lower.equals("models/main.json") || lower.equals("main.json")) {
                return path;
            }
            if (!lower.endsWith(".geo.json")) {
                continue;
            }
            if (isAuxiliaryModelFile(lower)) {
                continue;
            }
            if (fallback == null) {
                fallback = path;
            }
        }
        return fallback;
    }

    @Nullable
    private static String detectMainAnimation(List<String> allFiles) {
        String fallback = null;
        for (String path : allFiles) {
            String lower = path.toLowerCase(Locale.ROOT);
            if (lower.equals("animations/main.animation.json") || lower.equals("main.animation.json")) {
                return path;
            }
            if (!lower.endsWith(".animation.json")) {
                continue;
            }
            if (lower.contains("arm.") || lower.contains("arrow.") || lower.contains("extra.")) {
                continue;
            }
            if (fallback == null) {
                fallback = path;
            }
        }
        return fallback;
    }

    private static void detectFallbackTextures(List<String> allFiles, List<TextureVariant> out) {
        List<String> preferred = new ArrayList<>();
        List<String> others = new ArrayList<>();
        for (String path : allFiles) {
            String lower = path.toLowerCase(Locale.ROOT);
            if (!lower.endsWith(".png") || isAuxiliaryTexture(lower)) {
                continue;
            }
            String fileName = stripPngName(lower);
            if (fileName.equals("default") || fileName.equals("main") || fileName.equals("texture")) {
                preferred.add(path);
            } else {
                others.add(path);
            }
        }
        List<String> ordered = new ArrayList<>(preferred.size() + others.size());
        ordered.addAll(preferred);
        ordered.addAll(others);
        int limit = Math.min(ordered.size(), MAX_TEXTURE_VARIANTS);
        for (int i = 0; i < limit; i++) {
            String path = ordered.get(i);
            out.add(new TextureVariant(stripPngName(path), path));
        }
    }

    private static boolean isAuxiliaryModelFile(String lowerPath) {
        return lowerPath.endsWith("/arm.geo.json")
                || lowerPath.equals("arm.geo.json")
                || lowerPath.contains("arrow")
                || lowerPath.contains("first_person")
                || lowerPath.contains("bullet");
    }

    private static boolean isAuxiliaryTexture(String lowerPath) {
        return lowerPath.endsWith("_n.png")
                || lowerPath.endsWith("_s.png")
                || lowerPath.endsWith("_e.png")
                || lowerPath.endsWith("_normal.png")
                || lowerPath.endsWith("_specular.png")
                || lowerPath.endsWith("_emissive.png")
                || lowerPath.endsWith("_glow.png")
                || lowerPath.contains("/gui/")
                || lowerPath.contains("/icon/")
                || lowerPath.endsWith("icon.png")
                || lowerPath.endsWith("avatar.png")
                || lowerPath.contains("arrow");
    }

    @Nullable
    private static String extractAuthors(JsonObject metadata) {
        if (!metadata.has("authors") || !metadata.get("authors").isJsonArray()) {
            return getString(metadata, "author", null);
        }
        List<String> names = new ArrayList<>();
        for (JsonElement element : metadata.getAsJsonArray("authors")) {
            if (element.isJsonPrimitive()) {
                names.add(element.getAsString());
            } else if (element.isJsonObject()) {
                String n = getString(element.getAsJsonObject(), "name", null);
                if (n != null && !n.isBlank()) {
                    names.add(n);
                }
            }
        }
        return names.isEmpty() ? null : String.join(", ", names);
    }

    @Nullable
    private static String extractLicense(JsonObject metadata) {
        if (!metadata.has("license")) {
            return null;
        }
        JsonElement el = metadata.get("license");
        if (el.isJsonPrimitive()) {
            return el.getAsString();
        }
        if (el.isJsonObject()) {
            return getString(el.getAsJsonObject(), "type", null);
        }
        return null;
    }

    private static String stripPngName(String path) {
        int slash = path.lastIndexOf('/');
        String file = slash >= 0 ? path.substring(slash + 1) : path;
        if (file.toLowerCase(Locale.ROOT).endsWith(".png")) {
            return file.substring(0, file.length() - 4);
        }
        return file;
    }

    private static String stripZipExtension(String fileName) {
        if (fileName.toLowerCase(Locale.ROOT).endsWith(".zip")) {
            return fileName.substring(0, fileName.length() - 4);
        }
        return fileName;
    }

    @Nullable
    private static JsonObject getObject(JsonObject parent, String key) {
        return parent.has(key) && parent.get(key).isJsonObject()
                ? parent.getAsJsonObject(key)
                : null;
    }

    @Nullable
    private static String getString(JsonObject obj, String key, @Nullable String fallback) {
        return obj.has(key) && obj.get(key).isJsonPrimitive()
                ? obj.get(key).getAsString()
                : fallback;
    }
}
