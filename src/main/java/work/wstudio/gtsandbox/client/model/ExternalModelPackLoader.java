package work.wstudio.gtsandbox.client.model;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.logging.LogUtils;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.GsonHelper;
import net.minecraftforge.fml.loading.FMLPaths;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import software.bernie.geckolib.cache.object.BakedGeoModel;
import software.bernie.geckolib.cache.object.GeoBone;
import software.bernie.geckolib.loading.json.raw.Model;
import software.bernie.geckolib.loading.object.BakedAnimations;
import software.bernie.geckolib.loading.object.BakedModelFactory;
import software.bernie.geckolib.loading.object.GeometryTree;
import software.bernie.geckolib.util.JsonUtil;

import work.wstudio.gtsandbox.Gtsandbox;
import work.wstudio.gtsandbox.model.GiantessBoneSlot;
import work.wstudio.gtsandbox.model.GiantessModelCatalog;
import work.wstudio.gtsandbox.model.GiantessModelDescriptor;

import java.io.ByteArrayInputStream;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * 仿车万女仆风格的外置模型包扫描与运行时加载器：
 * <ul>
 *   <li>外置目录：{@code <游戏目录>/data/gtsandbox/models/}；</li>
 *   <li>支持解压子文件夹与 {@code .zip} 压缩包（内存直接读取，免解压）；</li>
 *   <li>支持四种规范自动识别：GTSandbox {@code model.json}、车万女仆 {@code maid_model.json}、
 *       开源未加密 {@code ysm.json}/{@code main.json}，以及零配置自动探测（直接丢入 {@code .geo.json} + {@code .png}）；</li>
 *   <li>严格合规：遇到加密 {@code .ysm}（{@code YSGP} 头）直接跳过并提示，不做任何解密。</li>
 * </ul>
 */
public final class ExternalModelPackLoader {

    public static final String MODELS_RELATIVE_PATH = "data/gtsandbox/models";
    private static final String GUIDE_FILE_NAME = "README_模型包制作指南.txt";
    private static final Logger LOGGER = LogUtils.getLogger();

    private ExternalModelPackLoader() {
    }

    /**
     * 一次扫描加载的结果汇总。
     */
    public record LoadReport(
            Path modelsDir,
            List<ExternalModelEntry> entries,
            List<ResourceLocation> registeredTextures,
            int scannedPackCount,
            int skippedEncryptedCount,
            List<String> warnings
    ) {
    }

    /**
     * 获取外置模型包根目录（{@code <gamedir>/data/gtsandbox/models}）。
     */
    public static Path getModelsDirectory() {
        return FMLPaths.GAMEDIR.get().resolve("data").resolve(Gtsandbox.MODID).resolve("models");
    }

    /**
     * 确保外置模型包目录和中文制作指南存在（绝不覆盖用户已修改的说明文件）。
     */
    public static Path ensureModelsDirectoryInitialized() {
        Path dir = getModelsDirectory();
        try {
            if (!Files.exists(dir)) {
                Files.createDirectories(dir);
            }
            Path guide = dir.resolve(GUIDE_FILE_NAME);
            if (!Files.exists(guide)) {
                Files.writeString(guide, buildGuideContent(), StandardCharsets.UTF_8);
            }
        } catch (IOException ex) {
            LOGGER.warn("[GTSandbox][ModelPack] 初始化外置模型目录失败: {}", dir, ex);
        }
        return dir;
    }

    /**
     * 在客户端主线程执行完整扫描、烘焙与动态纹理注册。
     */
    public static LoadReport scanAndLoad(int generation) {
        Path dir = ensureModelsDirectoryInitialized();
        List<ExternalModelEntry> loaded = new ArrayList<>();
        List<ResourceLocation> textures = new ArrayList<>();
        List<String> warnings = new ArrayList<>();
        Map<String, Integer> duplicateIds = new HashMap<>();
        int scannedPacks = 0;
        int skippedEncrypted = 0;

        List<Path> candidates = collectPackCandidates(dir);

        for (Path path : candidates) {
            String fileName = path.getFileName().toString();
            String lowerName = fileName.toLowerCase(Locale.ROOT);
            if (fileName.startsWith(".") || GUIDE_FILE_NAME.equalsIgnoreCase(fileName)) {
                continue;
            }

            // 明确跳过加密 .ysm 文件并给出友好提示
            if (Files.isRegularFile(path) && lowerName.endsWith(".ysm")) {
                skippedEncrypted++;
                warnings.add("已跳过加密 .ysm 文件: " + fileName + "（仅支持未加密模型包）");
                LOGGER.info("[GTSandbox][ModelPack] 跳过加密 .ysm 文件: {}（请使用未加密的 Bedrock/车万女仆/开源模型包）", fileName);
                continue;
            }

            // 若位于嵌套合集文件夹下（如 builtin/wine_fox），使用 "builtin/wine_fox" 保留清晰来源名
            Path relative = dir.relativize(path);
            String displayPackName = relative.toString().replace('\\', '/');

            if (Files.isDirectory(path)) {
                scannedPacks++;
                try (PackSource source = new DirectoryPackSource(path)) {
                    loadFromPackSource(source, displayPackName, generation, loaded, textures, warnings, duplicateIds);
                } catch (Exception ex) {
                    warnings.add("文件夹包加载失败 [" + displayPackName + "]: " + ex.getMessage());
                    LOGGER.warn("[GTSandbox][ModelPack] 加载文件夹模型包失败: {}", displayPackName, ex);
                }
            } else if (Files.isRegularFile(path) && lowerName.endsWith(".zip")) {
                scannedPacks++;
                String packBaseName = displayPackName.substring(0, displayPackName.length() - 4);
                try (PackSource source = new ZipPackSource(path)) {
                    loadFromPackSource(source, packBaseName, generation, loaded, textures, warnings, duplicateIds);
                } catch (Exception ex) {
                    warnings.add("压缩包加载失败 [" + displayPackName + "]: " + ex.getMessage());
                    LOGGER.warn("[GTSandbox][ModelPack] 加载 ZIP 模型包失败: {}", displayPackName, ex);
                }
            }
        }

        LOGGER.info("[GTSandbox][ModelPack] 扫描完成: 目录={}, 扫描包={}, 成功加载模型={}, 跳过加密文件={}, 告警={}",
                dir, scannedPacks, loaded.size(), skippedEncrypted, warnings.size());
        return new LoadReport(dir, loaded, textures, scannedPacks, skippedEncrypted, warnings);
    }

    /**
     * 递归收集外置目录下的全部独立模型包候选项（最大深度 4 层）：
     * 无论玩家放入单个角色文件夹，还是把整个 YSM {@code builtin/}（含 {@code builtin/wine_fox/22_elf/} 等多层分类目录）
     * 直接拷贝进 {@code data/gtsandbox/models/}，均可自动精准发现全部模型包，绝不遗漏。
     */
    private static List<Path> collectPackCandidates(Path rootDir) {
        List<Path> result = new ArrayList<>();
        collectPackCandidatesRecursive(rootDir, 0, 4, result);
        return result;
    }

    private static void collectPackCandidatesRecursive(Path currentDir, int depth, int maxDepth, List<Path> out) {
        for (Path entry : listSortedChildren(currentDir)) {
            String name = entry.getFileName().toString();
            String lower = name.toLowerCase(Locale.ROOT);
            if (name.startsWith(".") || GUIDE_FILE_NAME.equalsIgnoreCase(name)) {
                continue;
            }
            if (Files.isRegularFile(entry)) {
                if (lower.endsWith(".zip") || lower.endsWith(".ysm")) {
                    out.add(entry);
                }
                continue;
            }
            if (!Files.isDirectory(entry)) {
                continue;
            }
            if (isStandaloneModelPackDirectory(entry)) {
                out.add(entry);
            } else if (depth < maxDepth) {
                collectPackCandidatesRecursive(entry, depth + 1, maxDepth, out);
            }
        }
    }

    private static List<Path> listSortedChildren(Path dir) {
        List<Path> children = new ArrayList<>();
        try (Stream<Path> stream = Files.list(dir)) {
            stream.sorted(Comparator.comparing(p -> p.getFileName().toString().toLowerCase(Locale.ROOT)))
                    .forEach(children::add);
        } catch (IOException ex) {
            LOGGER.warn("[GTSandbox][ModelPack] 枚举目录失败: {}", dir, ex);
        }
        return children;
    }

    /**
     * 判断一个目录本身是否为独立模型包（含清单文件、几何文件或标准 models/textures/assets 资源子目录）。
     */
    private static boolean isStandaloneModelPackDirectory(Path dir) {
        if (hasDirectModelMarker(dir)) {
            return true;
        }
        return Files.isDirectory(dir.resolve("models"))
                || Files.isDirectory(dir.resolve("textures"))
                || Files.isDirectory(dir.resolve("assets"));
    }

    private static boolean hasDirectModelMarker(Path dir) {
        if (Files.isRegularFile(dir.resolve("model.json"))
                || Files.isRegularFile(dir.resolve("ysm.json"))
                || Files.isRegularFile(dir.resolve("maid_model.json"))
                || Files.isRegularFile(dir.resolve("main.json"))) {
            return true;
        }
        for (Path child : listSortedChildren(dir)) {
            if (Files.isRegularFile(child)) {
                String lower = child.getFileName().toString().toLowerCase(Locale.ROOT);
                if (lower.endsWith(".geo.json")) {
                    return true;
                }
            }
        }
        return false;
    }

    private static void loadFromPackSource(
            PackSource source,
            String rawPackName,
            int generation,
            List<ExternalModelEntry> outEntries,
            List<ResourceLocation> outTextures,
            List<String> warnings,
            Map<String, Integer> duplicateIds
    ) throws IOException {
        String packIdSeg = GiantessModelCatalog.sanitizeIdSegment(rawPackName, "pack");
        List<ModelSpec> specs = new ArrayList<>();

        // 1. 优先识别 GTSandbox 原生清单 model.json
        String gtsManifestPath = source.findFirstByFileName("model.json");
        if (gtsManifestPath != null) {
            parseGtsManifest(source, gtsManifestPath, rawPackName, packIdSeg, specs, warnings);
        }

        // 2. 识别车万女仆标准 maid_model.json
        if (specs.isEmpty()) {
            List<String> maidManifests = source.findAllByFileName("maid_model.json");
            for (String maidManifest : maidManifests) {
                parseMaidManifest(source, maidManifest, rawPackName, packIdSeg, specs, warnings);
            }
        }

        // 3. 识别开源未加密 ysm.json / main.json
        if (specs.isEmpty()) {
            String ysmManifest = source.findFirstByFileName("ysm.json");
            if (ysmManifest != null) {
                parseOpenYsmManifest(source, ysmManifest, rawPackName, packIdSeg, specs, warnings);
            }
        }

        // 4. 零配置自动探测（直接丢入 .geo.json + .png + 可选 .animation.json）
        if (specs.isEmpty()) {
            autoDiscoverSpecs(source, rawPackName, packIdSeg, specs);
        }

        if (specs.isEmpty()) {
            warnings.add("包 [" + rawPackName + "] 中未找到有效的 .geo.json 与 .png 组合");
            return;
        }

        for (ModelSpec spec : specs) {
            try {
                ExternalModelEntry entry = buildModelEntry(source, spec, generation, outTextures, duplicateIds);
                if (entry != null) {
                    outEntries.add(entry);
                }
            } catch (Exception ex) {
                warnings.add("模型 [" + spec.displayName + "] 烘焙失败: " + ex.getMessage());
                LOGGER.warn("[GTSandbox][ModelPack] 模型 {} 烘焙失败", spec.modelId, ex);
            }
        }
    }

    // ==================== 1. GTSandbox 原生 model.json 解析 ====================

    private static void parseGtsManifest(
            PackSource source,
            String manifestPath,
            String rawPackName,
            String packIdSeg,
            List<ModelSpec> outSpecs,
            List<String> warnings
    ) {
        try {
            byte[] bytes = source.readBytes(manifestPath);
            if (bytes == null || BedrockGeoNormalizer.isEncryptedYsmHeader(bytes)) {
                return;
            }
            JsonElement elem = JsonParser.parseString(BedrockGeoNormalizer.decodeUtf8StrippingBom(bytes));
            if (!elem.isJsonObject()) {
                return;
            }
            JsonObject root = elem.getAsJsonObject();
            String baseDir = parentDirOf(manifestPath);

            if (root.has("models") && root.get("models").isJsonArray()) {
                JsonArray models = root.getAsJsonArray("models");
                for (int i = 0; i < models.size(); i++) {
                    if (models.get(i).isJsonObject()) {
                        parseSingleGtsModelObject(source, baseDir, models.get(i).getAsJsonObject(),
                                rawPackName, packIdSeg, i, outSpecs);
                    }
                }
            } else {
                parseSingleGtsModelObject(source, baseDir, root, rawPackName, packIdSeg, 0, outSpecs);
            }
        } catch (Exception ex) {
            warnings.add("解析 model.json 失败 [" + rawPackName + "]: " + ex.getMessage());
        }
    }

    private static void parseSingleGtsModelObject(
            PackSource source,
            String baseDir,
            JsonObject obj,
            String rawPackName,
            String packIdSeg,
            int index,
            List<ModelSpec> outSpecs
    ) {
        String idSeg = GiantessModelCatalog.sanitizeIdSegment(
                getString(obj, "id", index == 0 ? packIdSeg : packIdSeg + "_" + (index + 1)),
                packIdSeg
        );
        String baseDisplayName = getString(obj, "name", rawPackName);
        String author = getString(obj, "author", "外置模型包");
        String license = readLicense(obj, "未声明");
        String description = getString(obj, "description", "来自 " + MODELS_RELATIVE_PATH + "/" + rawPackName);
        String style = getString(obj, "style", "anime");
        boolean softCloth = !"dummy".equalsIgnoreCase(style);

        String geoRef = getString(obj, "geo", getString(obj, "model", null));
        String geoPath = resolveAssetPath(source, baseDir, geoRef);
        if (geoPath == null) {
            geoPath = pickPrimaryGeo(source);
        }
        if (geoPath == null) {
            return;
        }

        String animRef = getString(obj, "animation", null);
        String animPath = resolveAssetPath(source, baseDir, animRef);
        String idleAnim = getString(obj, "idle_animation", null);

        Map<GiantessBoneSlot, String> boneOverrides = parseBoneOverrides(obj);
        SkeletonBoneMapper.AlignmentOverride alignment = parseAlignmentOverride(obj);
        GiantessModelDescriptor.HorizonPalette customPalette = parseHorizonColors(obj, softCloth);

        // 支持 textures 数组（多套皮肤变体）或单个 texture 字符串
        if (obj.has("textures") && obj.get("textures").isJsonArray()) {
            JsonArray texArr = obj.getAsJsonArray("textures");
            for (int t = 0; t < texArr.size(); t++) {
                JsonElement texElem = texArr.get(t);
                String texFile;
                String variantId;
                String variantName;
                if (texElem.isJsonPrimitive()) {
                    texFile = texElem.getAsString();
                    String stem = stripExtension(baseNameOf(texFile));
                    variantId = GiantessModelCatalog.sanitizeIdSegment(stem, "tex" + (t + 1));
                    variantName = texArr.size() > 1 ? (baseDisplayName + " - " + stem) : baseDisplayName;
                } else if (texElem.isJsonObject()) {
                    JsonObject texObj = texElem.getAsJsonObject();
                    texFile = getString(texObj, "file", getString(texObj, "texture", null));
                    if (texFile == null) {
                        continue;
                    }
                    String stem = stripExtension(baseNameOf(texFile));
                    variantId = GiantessModelCatalog.sanitizeIdSegment(getString(texObj, "id", stem), "tex" + (t + 1));
                    String label = getString(texObj, "name", stem);
                    variantName = texArr.size() > 1 ? (baseDisplayName + " - " + label) : baseDisplayName;
                } else {
                    continue;
                }

                String texPath = resolveAssetPath(source, baseDir, texFile);
                if (texPath == null) {
                    continue;
                }
                String fullModelId = GiantessModelCatalog.EXTERNAL_PREFIX + idSeg
                        + (texArr.size() > 1 ? ("/" + variantId) : "");
                outSpecs.add(new ModelSpec(
                        fullModelId, variantName, author, license, description,
                        geoPath, texPath, animPath, idleAnim,
                        softCloth, customPalette, alignment, boneOverrides,
                        rawPackName + " (model.json)",
                        null
                ));
            }
        } else {
            String texRef = getString(obj, "texture", null);
            String texPath = resolveAssetPath(source, baseDir, texRef);
            if (texPath == null) {
                texPath = pickPrimaryPng(source);
            }
            if (texPath == null) {
                return;
            }
            String fullModelId = GiantessModelCatalog.EXTERNAL_PREFIX + idSeg;
            outSpecs.add(new ModelSpec(
                    fullModelId, baseDisplayName, author, license, description,
                    geoPath, texPath, animPath, idleAnim,
                    softCloth, customPalette, alignment, boneOverrides,
                    rawPackName + " (model.json)",
                    null
            ));
        }
    }

    // ==================== 2. 车万女仆 maid_model.json 解析 ====================

    private static void parseMaidManifest(
            PackSource source,
            String manifestPath,
            String rawPackName,
            String packIdSeg,
            List<ModelSpec> outSpecs,
            List<String> warnings
    ) {
        try {
            byte[] bytes = source.readBytes(manifestPath);
            if (bytes == null) {
                return;
            }
            JsonElement elem = JsonParser.parseString(BedrockGeoNormalizer.decodeUtf8StrippingBom(bytes));
            if (!elem.isJsonObject()) {
                return;
            }
            JsonObject root = elem.getAsJsonObject();
            String baseDir = parentDirOf(manifestPath);
            String packName = getString(root, "pack_name", rawPackName);
            String author = readAuthors(root, "车万女仆模型包");
            String license = readLicense(root, "未声明");

            if (!root.has("model_list") || !root.get("model_list").isJsonArray()) {
                return;
            }
            JsonArray list = root.getAsJsonArray("model_list");
            for (int i = 0; i < list.size(); i++) {
                if (!list.get(i).isJsonObject()) {
                    continue;
                }
                JsonObject item = list.get(i).getAsJsonObject();
                String rawId = getString(item, "model_id", packIdSeg + "_" + (i + 1));
                String localName = rawId.contains(":") ? rawId.substring(rawId.indexOf(':') + 1) : rawId;
                String safeItemId = GiantessModelCatalog.sanitizeIdSegment(localName, "maid_" + (i + 1));

                String modelRef = getString(item, "model", null);
                String texRef = getString(item, "texture", null);
                // 车万女仆省略 model / texture 时默认按 models/entity/<id>.json 与 textures/entity/<id>.png 推导
                String geoPath = resolveAssetPath(source, baseDir, modelRef);
                if (geoPath == null) {
                    geoPath = resolveAssetPath(source, baseDir, "models/entity/" + localName + ".geo.json");
                }
                if (geoPath == null) {
                    geoPath = resolveAssetPath(source, baseDir, "models/entity/" + localName + ".json");
                }
                if (geoPath == null) {
                    geoPath = resolveAssetPath(source, baseDir, "geo/" + localName + ".geo.json");
                }

                String texPath = resolveAssetPath(source, baseDir, texRef);
                if (texPath == null) {
                    texPath = resolveAssetPath(source, baseDir, "textures/entity/" + localName + ".png");
                }
                if (geoPath == null || texPath == null) {
                    continue;
                }

                String animPath = null;
                if (item.has("animation")) {
                    JsonElement animEl = item.get("animation");
                    if (animEl.isJsonPrimitive()) {
                        animPath = resolveAssetPath(source, baseDir, animEl.getAsString());
                    } else if (animEl.isJsonArray() && !animEl.getAsJsonArray().isEmpty()) {
                        for (JsonElement a : animEl.getAsJsonArray()) {
                            if (a.isJsonPrimitive()) {
                                String resolved = resolveAssetPath(source, baseDir, a.getAsString());
                                if (resolved != null && BedrockGeoNormalizer.isAnimationFileName(resolved)) {
                                    animPath = resolved;
                                    break;
                                }
                            }
                        }
                    }
                }

                String displayName = getString(item, "name", localName);
                // 过滤 TLM 语言键占位符（形如 {model.xxx.name}），优先退回清晰角色 ID
                if (displayName.startsWith("{") && displayName.endsWith("}")) {
                    displayName = localName;
                }

                String fullId = GiantessModelCatalog.EXTERNAL_PREFIX + packIdSeg + "/" + safeItemId;
                outSpecs.add(new ModelSpec(
                        fullId,
                        displayName,
                        author,
                        license,
                        "兼容车万女仆模型包：" + packName,
                        geoPath,
                        texPath,
                        animPath,
                        null,
                        true,
                        null,
                        SkeletonBoneMapper.AlignmentOverride.DEFAULT,
                        Map.of(),
                        rawPackName + " (maid_model.json)",
                        null
                ));
            }
        } catch (Exception ex) {
            warnings.add("解析 maid_model.json 失败 [" + rawPackName + "]: " + ex.getMessage());
        }
    }

    // ==================== 3. 开源未加密 ysm.json 解析 ====================

    private static void parseOpenYsmManifest(
            PackSource source,
            String manifestPath,
            String rawPackName,
            String packIdSeg,
            List<ModelSpec> outSpecs,
            List<String> warnings
    ) {
        try {
            byte[] bytes = source.readBytes(manifestPath);
            if (bytes == null || BedrockGeoNormalizer.isEncryptedYsmHeader(bytes)) {
                return;
            }
            JsonElement elem = JsonParser.parseString(BedrockGeoNormalizer.decodeUtf8StrippingBom(bytes));
            if (!elem.isJsonObject()) {
                return;
            }
            JsonObject root = elem.getAsJsonObject();
            String baseDir = parentDirOf(manifestPath);

            String displayName = baseNameOf(rawPackName);
            String author = "开源 YSM 模型包";
            String license = "未声明";
            String description = "兼容开源未加密 YSM 规范包";

            if (root.has("metadata") && root.get("metadata").isJsonObject()) {
                JsonObject meta = root.getAsJsonObject("metadata");
                displayName = getString(meta, "name", displayName);
                author = readAuthors(meta, author);
                license = readLicense(meta, license);
                String tips = getString(meta, "tips", null);
                if (tips != null) {
                    description = tips.replace('\n', ' ');
                }
            } else if (root.has("properties") && root.get("properties").isJsonObject()) {
                JsonObject props = root.getAsJsonObject("properties");
                displayName = getString(props, "name", displayName);
                author = readAuthors(props, author);
                license = readLicense(props, license);
            } else {
                displayName = getString(root, "name", displayName);
                author = readAuthors(root, author);
                license = readLicense(root, license);
            }

            String geoPath = null;
            List<NamedTextureRef> texRefs = new ArrayList<>();

            // 形态 A/B：files.player.* 或 files.*
            if (root.has("files") && root.get("files").isJsonObject()) {
                JsonObject files = root.getAsJsonObject("files");
                JsonObject playerNode = files.has("player") && files.get("player").isJsonObject()
                        ? files.getAsJsonObject("player") : files;
                geoPath = extractYsmModelPath(source, baseDir, playerNode);
                collectYsmTextures(source, baseDir, playerNode, "texture", texRefs);
                collectYsmTextures(source, baseDir, playerNode, "textures", texRefs);
            }

            // 形态 C：spec 2 顶层 model / textures
            if (geoPath == null) {
                geoPath = extractYsmModelPath(source, baseDir, root);
            }
            if (texRefs.isEmpty()) {
                collectYsmTextures(source, baseDir, root, "textures", texRefs);
                collectYsmTextures(source, baseDir, root, "texture", texRefs);
            }

            if (geoPath == null) {
                geoPath = pickPrimaryGeo(source);
            }
            if (texRefs.isEmpty()) {
                for (String png : findUsableSkinPngs(source)) {
                    texRefs.add(new NamedTextureRef(stripExtension(baseNameOf(png)), png));
                }
            }
            if (geoPath == null || texRefs.isEmpty()) {
                return;
            }

            // 注：YSM 动画通常含专属 ysm.* Molang 变量且与 GTSandbox 2-Bone IK / 步态冲突，
            // 这里保持 animationPath = null，统一交由 GTSandbox 满帧程序化 IK 与次级物理稳定驱动；
            // 但顺带把主动画文件路径记为 ysmHiddenProbeAnimPath，用于安全提取 pre_parallel/idle 中默认隐藏的武器/背景/变身骨！
            String ysmMainAnimPath = null;
            if (root.has("files") && root.get("files").isJsonObject()) {
                JsonObject files = root.getAsJsonObject("files");
                JsonObject playerNode = files.has("player") && files.get("player").isJsonObject()
                        ? files.getAsJsonObject("player") : files;
                if (playerNode.has("animation") && playerNode.get("animation").isJsonObject()) {
                    ysmMainAnimPath = resolveAssetPath(source, baseDir,
                            getString(playerNode.getAsJsonObject("animation"), "main", null));
                }
            }
            if (ysmMainAnimPath == null) {
                ysmMainAnimPath = resolveAssetPath(source, baseDir, "animations/main.animation.json");
            }

            for (int i = 0; i < texRefs.size(); i++) {
                NamedTextureRef texRef = texRefs.get(i);
                String varSeg = GiantessModelCatalog.sanitizeIdSegment(texRef.label, "skin_" + (i + 1));
                String fullId = GiantessModelCatalog.EXTERNAL_PREFIX + packIdSeg
                        + (texRefs.size() > 1 ? ("/" + varSeg) : "");
                String varDisplay = texRefs.size() > 1 ? (displayName + " - " + texRef.label) : displayName;

                outSpecs.add(new ModelSpec(
                        fullId, varDisplay, author, license, description,
                        geoPath, texRef.path, null, null,
                        true, null, SkeletonBoneMapper.AlignmentOverride.DEFAULT, Map.of(),
                        rawPackName + " (ysm.json)",
                        ysmMainAnimPath
                ));
            }
        } catch (Exception ex) {
            warnings.add("解析 ysm.json 失败 [" + rawPackName + "]: " + ex.getMessage());
        }
    }

    // ==================== 4. 零配置自动探测（兼容 Blockbench 与 YSM 1.x main.json 扁平包） ====================

    private static void autoDiscoverSpecs(
            PackSource source,
            String rawPackName,
            String packIdSeg,
            List<ModelSpec> outSpecs
    ) {
        List<String> geos = findPrimaryGeoCandidates(source);
        List<String> usablePngs = findUsableSkinPngs(source);
        List<String> anims = source.findAllByExtension(".animation.json");

        if (geos.isEmpty() || usablePngs.isEmpty()) {
            return;
        }

        // 若检测到同包存在 arm.json（典型 YSM 1.x 扁平包），不加载含 ysm.* Molang 的玩家动画，由纯程序化 IK 驱动
        boolean looksLikeYsmPack = source.findFirstByFileName("arm.json") != null
                || source.findFirstByFileName("main.json") != null;
        String defaultAnim = (looksLikeYsmPack || anims.isEmpty()) ? null : anims.get(0);
        String packLabel = baseNameOf(rawPackName);

        if (geos.size() == 1) {
            String geoPath = geos.get(0);
            for (int i = 0; i < usablePngs.size(); i++) {
                String texPath = usablePngs.get(i);
                String stem = stripExtension(baseNameOf(texPath));
                String varSeg = GiantessModelCatalog.sanitizeIdSegment(stem, "skin_" + (i + 1));
                String fullId = GiantessModelCatalog.EXTERNAL_PREFIX + packIdSeg
                        + (usablePngs.size() > 1 ? ("/" + varSeg) : "");
                String label = usablePngs.size() > 1 ? (packLabel + " - " + stem) : packLabel;
                outSpecs.add(new ModelSpec(
                        fullId, label, "外置模型包", "未声明",
                        looksLikeYsmPack ? "自动识别未加密 YSM 扁平包 (main.json)" : "零配置自动识别 (.geo.json + .png)",
                        geoPath, texPath, defaultAnim, null,
                        true, null, SkeletonBoneMapper.AlignmentOverride.DEFAULT, Map.of(),
                        rawPackName + (looksLikeYsmPack ? " (YSM自动识别)" : " (自动识别)"),
                        looksLikeYsmPack && !anims.isEmpty() ? anims.get(0) : null
                ));
            }
        } else {
            for (int i = 0; i < geos.size(); i++) {
                String geoPath = geos.get(i);
                String geoStem = stripGeoSuffix(baseNameOf(geoPath));
                String matchedTex = findMatchingTextureForGeo(geoStem, usablePngs);
                String matchedAnim = looksLikeYsmPack ? null : findMatchingAnimForGeo(geoStem, anims, defaultAnim);
                String geoSeg = GiantessModelCatalog.sanitizeIdSegment(geoStem, "geo_" + (i + 1));
                String fullId = GiantessModelCatalog.EXTERNAL_PREFIX + packIdSeg + "/" + geoSeg;
                outSpecs.add(new ModelSpec(
                        fullId, packLabel + " - " + geoStem, "外置模型包", "未声明", "零配置自动识别 (多几何包)",
                        geoPath, matchedTex, matchedAnim, null,
                        true, null, SkeletonBoneMapper.AlignmentOverride.DEFAULT, Map.of(),
                        rawPackName + " (自动识别)",
                        looksLikeYsmPack && !anims.isEmpty() ? anims.get(0) : null
                ));
            }
        }
    }

    // ==================== 烘焙模型、动态纹理与对齐分析 ====================

    @Nullable
    private static ExternalModelEntry buildModelEntry(
            PackSource source,
            ModelSpec spec,
            int generation,
            List<ResourceLocation> outTextures,
            Map<String, Integer> duplicateIds
    ) throws IOException {
        // 1. 读取并烘焙 .geo.json
        byte[] geoBytes = source.readBytes(spec.geoPath);
        if (geoBytes == null) {
            throw new IOException("找不到几何文件: " + spec.geoPath);
        }
        if (BedrockGeoNormalizer.isEncryptedYsmHeader(geoBytes)) {
            throw new IOException("几何文件为加密格式（YSGP），已跳过");
        }
        String rawGeoText = BedrockGeoNormalizer.decodeUtf8StrippingBom(geoBytes);
        JsonObject normalizedGeoJson = BedrockGeoNormalizer.normalizeGeoJson(rawGeoText);
        Model rawModel = JsonUtil.GEO_GSON.fromJson(normalizedGeoJson, Model.class);
        if (rawModel == null || rawModel.minecraftGeometry() == null || rawModel.minecraftGeometry().length == 0) {
            throw new IOException("GeckoLib 解析几何体为空");
        }
        GeometryTree geometryTree = GeometryTree.fromModel(rawModel);
        BakedGeoModel bakedGeoModel = BakedModelFactory.getForNamespace(Gtsandbox.MODID)
                .constructGeoModel(geometryTree);

        // 2. 读取 PNG，采样远景剪影主色并注册为客户端 DynamicTexture（异常时确保释放 NativeImage 本地内存）
        byte[] texBytes = source.readBytes(spec.texturePath);
        if (texBytes == null) {
            throw new IOException("找不到贴图文件: " + spec.texturePath);
        }
        NativeImage image = NativeImage.read(new ByteArrayInputStream(texBytes));
        GiantessModelDescriptor.HorizonPalette palette;
        ResourceLocation texRes;
        try {
            palette = spec.customPalette != null
                    ? spec.customPalette
                    : sampleHorizonPaletteFromImage(image, spec.softCloth);
            int texIndex = outTextures.size();
            texRes = new ResourceLocation(
                    Gtsandbox.MODID,
                    "dynamic_model_tex/g" + generation + "/t" + texIndex
            );
            DynamicTexture dynamicTexture = new DynamicTexture(image);
            Minecraft.getInstance().getTextureManager().register(texRes, dynamicTexture);
            outTextures.add(texRes);
        } catch (Throwable ex) {
            image.close();
            throw ex;
        }

        // 3. 可选：读取并烘焙 .animation.json
        BakedAnimations bakedAnimations = null;
        String preferredIdleAnim = spec.idleAnimationName;
        if (spec.animationPath != null) {
            byte[] animBytes = source.readBytes(spec.animationPath);
            if (animBytes != null && !BedrockGeoNormalizer.isEncryptedYsmHeader(animBytes)) {
                try {
                    String animText = BedrockGeoNormalizer.decodeUtf8StrippingBom(animBytes);
                    JsonObject normalizedAnim = BedrockGeoNormalizer.normalizeAnimationJson(animText);
                    bakedAnimations = JsonUtil.GEO_GSON.fromJson(
                            GsonHelper.getAsJsonObject(normalizedAnim, "animations"),
                            BakedAnimations.class
                    );
                    if (preferredIdleAnim == null && bakedAnimations != null) {
                        preferredIdleAnim = detectIdleAnimationName(bakedAnimations);
                    }
                } catch (Exception animEx) {
                    LOGGER.warn("[GTSandbox][ModelPack] 动画文件解析失败（将回退为纯程序化 IK 驱动）: {} -> {}",
                            spec.animationPath, animEx.getMessage());
                }
            }
        }

        // 4. 自动隐藏 YSM GUI 背景板 / 变身替身形态（如 FOX）/ pre_parallel* 中默认 scale=0 的特效与武器骨
        Set<String> hiddenBones = collectDefaultHiddenBones(source, spec);
        if (!hiddenBones.isEmpty()) {
            applyHiddenBones(bakedGeoModel, hiddenBones);
        }

        // 5. 运行自动骨架映射 + 32px 严格 OBB 几何对齐分析
        SkeletonRigProfile rigProfile = SkeletonBoneMapper.analyze(
                bakedGeoModel,
                spec.boneOverrides,
                spec.alignmentOverride
        );

        // 6. 去重并生成最终规范 ID
        String baseId = GiantessModelCatalog.normalizeModelId(spec.modelId);
        int dupCount = duplicateIds.merge(baseId, 1, Integer::sum);
        String finalId = dupCount == 1 ? baseId : GiantessModelCatalog.normalizeModelId(baseId + "_" + dupCount);
        String safeResPath = finalId.replace(':', '_').replace('/', '_').replace('.', '_');

        ResourceLocation modelRes = new ResourceLocation(
                Gtsandbox.MODID, "external_geo/g" + generation + "/" + safeResPath);
        ResourceLocation animRes = new ResourceLocation(
                Gtsandbox.MODID, "external_anim/g" + generation + "/" + safeResPath);

        GiantessModelDescriptor descriptor = new GiantessModelDescriptor(
                finalId,
                spec.displayName,
                spec.author,
                spec.license,
                spec.description,
                true,
                spec.softCloth,
                palette,
                rigProfile.getAlignment(),
                rigProfile.getProportions(),
                rigProfile.getShortSummary()
        );

        return new ExternalModelEntry(
                descriptor,
                modelRes,
                texRes,
                animRes,
                bakedGeoModel,
                bakedAnimations,
                preferredIdleAnim,
                rigProfile,
                spec.sourceSummary
        );
    }

    @Nullable
    private static String detectIdleAnimationName(BakedAnimations animations) {
        Map<String, ?> map = animations.animations();
        if (map == null || map.isEmpty()) {
            return null;
        }
        if (map.containsKey("animation.giantess_dummy.idle")) {
            return "animation.giantess_dummy.idle";
        }
        if (map.containsKey("idle")) {
            return "idle";
        }
        for (String key : map.keySet()) {
            String lower = key.toLowerCase(Locale.ROOT);
            if (lower.endsWith(".idle") || lower.contains("idle") || lower.contains("breath")) {
                return key;
            }
        }
        return null;
    }

    /**
     * 从贴图非透明像素自动采样代表色，生成超远距地平线剪影调色板。
     */
    private static GiantessModelDescriptor.HorizonPalette sampleHorizonPaletteFromImage(
            NativeImage image,
            boolean animeSilhouette
    ) {
        int w = image.getWidth();
        int h = image.getHeight();
        if (w <= 0 || h <= 0) {
            return animeSilhouette
                    ? GiantessModelDescriptor.HorizonPalette.ANIME_DEFAULT
                    : GiantessModelDescriptor.HorizonPalette.DUMMY_DEFAULT;
        }

        // 均匀抽样全图不透明像素，得到服装主色与头/发色估计
        long rSum = 0L;
        long gSum = 0L;
        long bSum = 0L;
        long count = 0L;

        long topRSum = 0L;
        long topGSum = 0L;
        long topBSum = 0L;
        long topCount = 0L;

        int stepX = Math.max(1, w / 32);
        int stepY = Math.max(1, h / 32);
        for (int y = 0; y < h; y += stepY) {
            for (int x = 0; x < w; x += stepX) {
                int abgr = image.getPixelRGBA(x, y);
                int alpha = (abgr >>> 24) & 0xFF;
                if (alpha < 160) {
                    continue;
                }
                int r = abgr & 0xFF;
                int g = (abgr >>> 8) & 0xFF;
                int b = (abgr >>> 16) & 0xFF;
                rSum += r;
                gSum += g;
                bSum += b;
                count++;
                if (y < h / 3) {
                    topRSum += r;
                    topGSum += g;
                    topBSum += b;
                    topCount++;
                }
            }
        }

        if (count == 0L) {
            return animeSilhouette
                    ? GiantessModelDescriptor.HorizonPalette.ANIME_DEFAULT
                    : GiantessModelDescriptor.HorizonPalette.DUMMY_DEFAULT;
        }

        float mainR = clampColor((float) (rSum / (double) count) / 255.0F);
        float mainG = clampColor((float) (gSum / (double) count) / 255.0F);
        float mainB = clampColor((float) (bSum / (double) count) / 255.0F);

        float hairR = topCount > 0 ? clampColor((float) (topRSum / (double) topCount) / 255.0F) : mainR;
        float hairG = topCount > 0 ? clampColor((float) (topGSum / (double) topCount) / 255.0F) : mainG;
        float hairB = topCount > 0 ? clampColor((float) (topBSum / (double) topCount) / 255.0F) : mainB;

        return new GiantessModelDescriptor.HorizonPalette(
                clampColor(mainR * 0.92F + 0.08F), clampColor(mainG * 0.92F + 0.08F), clampColor(mainB * 0.92F + 0.08F),
                clampColor(mainR * 0.65F), clampColor(mainG * 0.65F), clampColor(mainB * 0.65F),
                mainR, mainG, mainB,
                clampColor(mainR * 0.95F), clampColor(mainG * 0.95F), clampColor(mainB * 0.95F),
                0.96F, 0.86F, 0.80F,
                hairR, hairG, hairB,
                animeSilhouette
        );
    }

    private static float clampColor(float v) {
        return Math.max(0.08F, Math.min(0.98F, v));
    }

    // ==================== 清单字段辅助解析 ====================

    private static Map<GiantessBoneSlot, String> parseBoneOverrides(JsonObject obj) {
        if (!obj.has("bones") || !obj.get("bones").isJsonObject()) {
            return Map.of();
        }
        EnumMap<GiantessBoneSlot, String> map = new EnumMap<>(GiantessBoneSlot.class);
        JsonObject bonesObj = obj.getAsJsonObject("bones");
        for (Map.Entry<String, JsonElement> entry : bonesObj.entrySet()) {
            GiantessBoneSlot slot = GiantessBoneSlot.fromCanonicalName(entry.getKey());
            if (slot != null && entry.getValue().isJsonPrimitive()) {
                String boneName = entry.getValue().getAsString().trim();
                if (!boneName.isEmpty()) {
                    map.put(slot, boneName);
                }
            }
        }
        return map;
    }

    private static SkeletonBoneMapper.AlignmentOverride parseAlignmentOverride(JsonObject obj) {
        if (!obj.has("alignment") || !obj.get("alignment").isJsonObject()) {
            return SkeletonBoneMapper.AlignmentOverride.DEFAULT;
        }
        JsonObject align = obj.getAsJsonObject("alignment");
        boolean autoNorm = !align.has("auto_normalize") || align.get("auto_normalize").getAsBoolean();
        Float scaleOverride = null;
        if (align.has("scale_override") && align.get("scale_override").isJsonPrimitive()) {
            float val = align.get("scale_override").getAsFloat();
            if (val > 0.05F) {
                scaleOverride = val;
            }
        }
        float yOffsetPx = align.has("y_offset_px") && align.get("y_offset_px").isJsonPrimitive()
                ? align.get("y_offset_px").getAsFloat() : 0.0F;
        boolean flip180 = align.has("forward_flip_180") && align.get("forward_flip_180").getAsBoolean();
        return new SkeletonBoneMapper.AlignmentOverride(autoNorm, scaleOverride, yOffsetPx, flip180);
    }

    @Nullable
    private static GiantessModelDescriptor.HorizonPalette parseHorizonColors(JsonObject obj, boolean animeSilhouette) {
        if (!obj.has("horizon_colors") || !obj.get("horizon_colors").isJsonObject()) {
            return null;
        }
        JsonObject colors = obj.getAsJsonObject("horizon_colors");
        float[] torso = parseHexColor(getString(colors, "torso", null), new float[]{0.87F, 0.93F, 0.99F});
        float[] hair = parseHexColor(getString(colors, "hair", null), torso);
        float[] skirt = parseHexColor(getString(colors, "skirt", null), new float[]{0.25F, 0.28F, 0.34F});
        float[] leg = parseHexColor(getString(colors, "leg", null), new float[]{0.90F, 0.91F, 0.95F});
        float[] arm = parseHexColor(getString(colors, "arm", null), torso);
        float[] head = parseHexColor(getString(colors, "head", null), new float[]{0.96F, 0.86F, 0.80F});
        return new GiantessModelDescriptor.HorizonPalette(
                leg[0], leg[1], leg[2],
                skirt[0], skirt[1], skirt[2],
                torso[0], torso[1], torso[2],
                arm[0], arm[1], arm[2],
                head[0], head[1], head[2],
                hair[0], hair[1], hair[2],
                animeSilhouette
        );
    }

    private static float[] parseHexColor(@Nullable String hex, float[] fallback) {
        if (hex == null || hex.isBlank()) {
            return fallback;
        }
        String s = hex.trim();
        if (s.startsWith("#")) {
            s = s.substring(1);
        }
        if (s.length() != 6) {
            return fallback;
        }
        try {
            int rgb = Integer.parseInt(s, 16);
            return new float[]{
                    ((rgb >>> 16) & 0xFF) / 255.0F,
                    ((rgb >>> 8) & 0xFF) / 255.0F,
                    (rgb & 0xFF) / 255.0F
            };
        } catch (NumberFormatException ignored) {
            // 非法颜色字符串时安全回退默认色
            return fallback;
        }
    }

    private static String readAuthors(JsonObject obj, String fallback) {
        if (obj.has("author")) {
            JsonElement el = obj.get("author");
            if (el.isJsonPrimitive()) {
                return el.getAsString();
            }
            if (el.isJsonArray()) {
                return joinStringArray(el.getAsJsonArray(), fallback);
            }
        }
        if (obj.has("authors") && obj.get("authors").isJsonArray()) {
            return joinStringArray(obj.getAsJsonArray("authors"), fallback);
        }
        return fallback;
    }

    private static String joinStringArray(JsonArray arr, String fallback) {
        List<String> names = new ArrayList<>();
        for (JsonElement e : arr) {
            if (e.isJsonPrimitive()) {
                String s = e.getAsString().trim();
                if (!s.isEmpty()) {
                    names.add(s);
                }
            } else if (e.isJsonObject()) {
                String n = getString(e.getAsJsonObject(), "name", null);
                if (n != null && !n.isBlank()) {
                    names.add(n.trim());
                }
            }
        }
        return names.isEmpty() ? fallback : String.join(", ", names);
    }

    @Nullable
    private static String getString(JsonObject obj, String key, @Nullable String fallback) {
        if (obj.has(key) && obj.get(key).isJsonPrimitive()) {
            String value = obj.get(key).getAsString();
            if (!value.isBlank()) {
                return value.trim();
            }
        }
        return fallback;
    }

    // ==================== 路径解析辅助 ====================

    @Nullable
    private static String resolveAssetPath(PackSource source, String baseDir, @Nullable String rawRef) {
        if (rawRef == null || rawRef.isBlank()) {
            return null;
        }
        String cleaned = rawRef.trim().replace('\\', '/');
        while (cleaned.startsWith("./")) {
            cleaned = cleaned.substring(2);
        }
        if (cleaned.startsWith("/")) {
            cleaned = cleaned.substring(1);
        }

        // 处理形如 namespace:models/entity/foo.json 的资源路径（常见于 maid_model.json）
        String withoutNs = cleaned;
        int colon = cleaned.indexOf(':');
        if (colon >= 0 && colon + 1 < cleaned.length()) {
            String ns = cleaned.substring(0, colon);
            withoutNs = cleaned.substring(colon + 1);
            String assetsCandidate = "assets/" + ns + "/" + withoutNs;
            String found = source.findExactOrIgnoreCase(assetsCandidate);
            if (found != null) {
                return found;
            }
        }

        // 1. 相对清单所在目录
        if (!baseDir.isEmpty()) {
            String rel = baseDir + "/" + withoutNs;
            String found = source.findExactOrIgnoreCase(rel);
            if (found != null) {
                return found;
            }
        }

        // 2. 相对包根目录
        String rootFound = source.findExactOrIgnoreCase(withoutNs);
        if (rootFound != null) {
            return rootFound;
        }

        // 3. 按尾缀匹配（适配 zip 嵌套一层根目录或资源目录结构差异）
        return source.findBySuffix(withoutNs);
    }

    @Nullable
    private static String extractYsmModelPath(PackSource source, String baseDir, JsonObject container) {
        if (!container.has("model")) {
            return null;
        }
        JsonElement el = container.get("model");
        if (el.isJsonPrimitive()) {
            return resolveAssetPath(source, baseDir, el.getAsString());
        }
        if (el.isJsonObject()) {
            String main = getString(el.getAsJsonObject(), "main", null);
            return resolveAssetPath(source, baseDir, main);
        }
        return null;
    }

    private static void collectYsmTextures(
            PackSource source,
            String baseDir,
            JsonObject container,
            String key,
            List<NamedTextureRef> out
    ) {
        if (!container.has(key)) {
            return;
        }
        JsonElement el = container.get(key);
        if (el.isJsonPrimitive()) {
            String resolved = resolveAssetPath(source, baseDir, el.getAsString());
            if (resolved != null) {
                out.add(new NamedTextureRef(stripExtension(baseNameOf(resolved)), resolved));
            }
        } else if (el.isJsonArray()) {
            for (JsonElement item : el.getAsJsonArray()) {
                String ref = null;
                String label = null;
                if (item.isJsonPrimitive()) {
                    ref = item.getAsString();
                } else if (item.isJsonObject()) {
                    JsonObject obj = item.getAsJsonObject();
                    ref = getString(obj, "uv", getString(obj, "texture", getString(obj, "file", null)));
                    label = getString(obj, "name", null);
                }
                String resolved = resolveAssetPath(source, baseDir, ref);
                if (resolved != null) {
                    out.add(new NamedTextureRef(label != null ? label : stripExtension(baseNameOf(resolved)), resolved));
                }
            }
        } else if (el.isJsonObject()) {
            for (Map.Entry<String, JsonElement> entry : el.getAsJsonObject().entrySet()) {
                String ref = null;
                if (entry.getValue().isJsonPrimitive()) {
                    ref = entry.getValue().getAsString();
                } else if (entry.getValue().isJsonObject()) {
                    JsonObject obj = entry.getValue().getAsJsonObject();
                    ref = getString(obj, "uv", getString(obj, "texture", getString(obj, "file", null)));
                }
                String resolved = resolveAssetPath(source, baseDir, ref);
                if (resolved != null) {
                    out.add(new NamedTextureRef(entry.getKey(), resolved));
                }
            }
        }
    }

    /**
     * 找出包内有效的人物主几何文件：
     * 优先匹配 .geo.json，其次识别 YSM/车万女仆常见的 main.json / models/*.json（主动排除 arm.json 等第一人称手臂与箭矢模型）。
     */
    private static List<String> findPrimaryGeoCandidates(PackSource source) {
        List<String> result = new ArrayList<>();
        for (String geo : source.findAllByExtension(".geo.json")) {
            if (!isIgnoredAuxiliaryGeo(geo)) {
                result.add(geo);
            }
        }
        if (!result.isEmpty()) {
            return result;
        }
        // 回退识别不带 .geo 后缀的 Bedrock 几何文件（如 YSM 标准的 main.json / models/main.json）
        for (String json : source.findAllByExtension(".json")) {
            String lower = json.toLowerCase(Locale.ROOT);
            if (lower.endsWith(".animation.json") || isIgnoredAuxiliaryGeo(json)) {
                continue;
            }
            String base = baseNameOf(lower);
            if ("ysm.json".equals(base) || "model.json".equals(base)
                    || "maid_model.json".equals(base) || "info.json".equals(base)
                    || "pack.mcmeta".equals(base)) {
                continue;
            }
            try {
                byte[] bytes = source.readBytes(json);
                if (BedrockGeoNormalizer.isGeoJsonContent(bytes)) {
                    result.add(json);
                }
            } catch (IOException ignored) {
                // 单个 JSON 读取异常时跳过探测
            }
        }
        // 若存在 main.json，优先只保留主模型（避免同包多个辅助部件模型被逐一展开）
        for (String candidate : result) {
            if ("main.json".equalsIgnoreCase(baseNameOf(candidate))) {
                return List.of(candidate);
            }
        }
        return result;
    }

    private static boolean isIgnoredAuxiliaryGeo(String path) {
        String base = baseNameOf(path).toLowerCase(Locale.ROOT);
        return "arm.json".equals(base)
                || "arm.geo.json".equals(base)
                || "fp_arm.json".equals(base)
                || "fp_arm.geo.json".equals(base)
                || "arrow.json".equals(base)
                || "arrow.geo.json".equals(base);
    }

    /**
     * 过滤掉作者头像（avatar/）、图标与法线/高光 PBR 贴图，仅保留可用皮肤贴图。
     */
    private static List<String> findUsableSkinPngs(PackSource source) {
        List<String> pngs = source.findAllByExtension(".png");
        List<String> usable = new ArrayList<>();
        for (String png : pngs) {
            String lower = png.toLowerCase(Locale.ROOT);
            String base = baseNameOf(lower);
            if (lower.startsWith("avatar/") || lower.contains("/avatar/")
                    || lower.startsWith("icon/") || lower.contains("/icon/")
                    || "icon.png".equals(base) || "preview.png".equals(base) || "pack.png".equals(base)
                    || base.endsWith("_n.png") || base.endsWith("_s.png") || base.endsWith("_pbr.png")) {
                continue;
            }
            usable.add(png);
        }
        return usable.isEmpty() ? pngs : usable;
    }

    @Nullable
    private static String pickPrimaryGeo(PackSource source) {
        List<String> geos = findPrimaryGeoCandidates(source);
        if (geos.isEmpty()) {
            return null;
        }
        for (String geo : geos) {
            String base = baseNameOf(geo).toLowerCase(Locale.ROOT);
            if ("main.json".equals(base) || base.contains("main") || base.contains("model") || base.contains("player")) {
                return geo;
            }
        }
        return geos.get(0);
    }

    @Nullable
    private static String pickPrimaryPng(PackSource source) {
        List<String> pngs = findUsableSkinPngs(source);
        return pngs.isEmpty() ? null : pngs.get(0);
    }

    private static String findMatchingTextureForGeo(String geoStem, List<String> pngs) {
        String lowerStem = geoStem.toLowerCase(Locale.ROOT);
        for (String png : pngs) {
            String stem = stripExtension(baseNameOf(png)).toLowerCase(Locale.ROOT);
            if (stem.equals(lowerStem) || stem.contains(lowerStem) || lowerStem.contains(stem)) {
                return png;
            }
        }
        return pngs.get(0);
    }

    @Nullable
    private static String findMatchingAnimForGeo(String geoStem, List<String> anims, @Nullable String fallback) {
        String lowerStem = geoStem.toLowerCase(Locale.ROOT);
        for (String anim : anims) {
            String name = baseNameOf(anim).toLowerCase(Locale.ROOT);
            if (name.contains(lowerStem)) {
                return anim;
            }
        }
        return fallback;
    }

    private static String parentDirOf(String path) {
        int idx = path.lastIndexOf('/');
        return idx < 0 ? "" : path.substring(0, idx);
    }

    private static String baseNameOf(String path) {
        int idx = path.lastIndexOf('/');
        return idx < 0 ? path : path.substring(idx + 1);
    }

    private static String stripExtension(String fileName) {
        int dot = fileName.lastIndexOf('.');
        return dot > 0 ? fileName.substring(0, dot) : fileName;
    }

    private static String stripGeoSuffix(String fileName) {
        String lower = fileName.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".geo.json")) {
            return fileName.substring(0, fileName.length() - 9);
        }
        return stripExtension(fileName);
    }

    private static String buildGuideContent() {
        return """
                ============================================================
                GTSandbox 外置模型包放置与制作指南（仿车万女仆热加载体系）
                ============================================================

                【一、最简单用法（零配置即插即用）】
                1. 在本目录（data/gtsandbox/models）下新建任意文件夹，或直接放入 .zip 压缩包；
                2. 将未加密的 Bedrock/Blockbench 实体模型文件放入其中：
                   - xxx.geo.json        （必需，支持 Bedrock 1.8 / 1.10 / 1.12 / 1.16 / 1.21）
                   - xxx.png             （必需，放多张 .png 会自动识别为多套换装皮肤）
                   - xxx.animation.json  （可选，如无动画文件会自动由程序化 2-Bone IK 与次级物理驱动）
                3. 进游戏后无需重启！
                   - 在巨大娘控制终端 GUI 的「模型」行点击「重载」按钮；
                   - 或输入指令 /gtmodels reload 热重载全部外置模型包；
                   - 输入 /gtmodels list 查看全部已加载模型；
                   - 输入 /gtmodels inspect <模型ID> 查看骨骼映射与 OBB/IK 对齐诊断报告。

                【二、兼容格式】
                1. GTSandbox 原生清单（model.json，可选，用于精细指定名称、多皮肤、骨骼映射与身高对齐）
                2. 车万女仆标准未加密模型包（自动识别 maid_model.json）
                3. 开源未加密 YSM 风格模型包（自动识别 ysm.json）
                4. 注意：出于版权与安全规范，不解密第三方加密 .ysm（YSGP）二进制文件。

                【三、model.json 完整示例（可选）】
                {
                  "id": "my_character",
                  "name": "示例少女",
                  "author": "你的名字",
                  "description": "可选简介",
                  "geo": "model.geo.json",
                  "textures": [
                    { "id": "default", "name": "常服", "file": "texture.png" },
                    { "id": "summer", "name": "夏装", "file": "texture_summer.png" }
                  ],
                  "animation": "model.animation.json",
                  "idle_animation": "animation.giantess_dummy.idle",
                  "style": "anime",
                  "alignment": {
                    "auto_normalize": true,
                    "scale_override": 1.0,
                    "y_offset_px": 0.0,
                    "forward_flip_180": false
                  },
                  "bones": {
                    "head": "Head",
                    "torso": "Body",
                    "left_arm_upper": "LeftArm",
                    "right_arm_upper": "RightArm",
                    "left_leg_upper": "LeftLeg",
                    "right_leg_upper": "RightLeg"
                  }
                }

                【四、如何获得最佳 2-Bone IK 与 12 块 3D OBB 贴合度？】
                - 推荐按 GTSandbox 14 根核心骨骼命名制作（与内置白模/秦弦 100% 同构）：
                  root -> pelvis -> torso -> head / left_arm_upper -> left_arm_lower / right_arm_upper -> right_arm_lower
                                 -> left_leg_upper -> left_leg_lower / right_leg_upper -> right_leg_lower
                - 若导入的社区模型只有单段四肢（如 LeftArm / RightArm / LeftLeg / RightLeg），
                  GTSandbox 会自动启用「单段等效 IK 折叠补偿 + 身高/脚底自动归一化」，
                  确保脚底严丝合缝踩地，且抓取、行走、坐卧动作与 12 块 3D OBB 碰撞箱严格对齐！
                """;
    }

    // ==================== 内部数据载体与包源实现 ====================

    /**
     * 从 YSM 规范与主动画 JSON（纯文本扫描，不执行 Molang）中识别默认应隐藏的骨骼：
     * <ul>
     *   <li>选模界面 3D 背景舞台（{@code Backgrounds} / 仅在 {@code gui} 动画开启的骨）；</li>
     *   <li>独立变身形态替身（如酒狐的 {@code FOX} 骨）；</li>
     *   <li>{@code pre_parallel*} / {@code idle} 中静态 {@code scale = 0} 或 {@code parallel*} 中默认关闭的特效/武器骨。</li>
     * </ul>
     */
    private static Set<String> collectDefaultHiddenBones(PackSource source, ModelSpec spec) {
        Set<String> hidden = new HashSet<>();
        // 1. 通用 GUI 舞台背景与 YSM 变身替身名称规则
        hidden.add("backgrounds");
        hidden.add("background");
        hidden.add("guibackground");
        hidden.add("guistage");
        hidden.add("fox");

        if (spec.ysmHiddenProbeAnimPath == null) {
            return hidden;
        }
        try {
            byte[] bytes = source.readBytes(spec.ysmHiddenProbeAnimPath);
            if (bytes == null || BedrockGeoNormalizer.isEncryptedYsmHeader(bytes)) {
                return hidden;
            }
            JsonElement parsed = JsonParser.parseString(BedrockGeoNormalizer.decodeUtf8StrippingBom(bytes));
            if (!parsed.isJsonObject()) {
                return hidden;
            }
            JsonObject root = parsed.getAsJsonObject();
            if (!root.has("animations") || !root.get("animations").isJsonObject()) {
                return hidden;
            }
            JsonObject anims = root.getAsJsonObject("animations");
            for (Map.Entry<String, JsonElement> entry : anims.entrySet()) {
                String animName = entry.getKey().toLowerCase(Locale.ROOT);
                if (!entry.getValue().isJsonObject()) {
                    continue;
                }
                boolean isPreOrIdle = animName.equals("idle")
                        || animName.startsWith("pre_parallel")
                        || animName.equals("init");
                boolean isParallel = animName.startsWith("parallel");
                if (!isPreOrIdle && !isParallel) {
                    continue;
                }
                JsonObject animObj = entry.getValue().getAsJsonObject();
                if (!animObj.has("bones") || !animObj.get("bones").isJsonObject()) {
                    continue;
                }
                JsonObject bonesObj = animObj.getAsJsonObject("bones");
                for (Map.Entry<String, JsonElement> boneEntry : bonesObj.entrySet()) {
                    if (!boneEntry.getValue().isJsonObject()) {
                        continue;
                    }
                    JsonObject boneAnim = boneEntry.getValue().getAsJsonObject();
                    if (!boneAnim.has("scale")) {
                        continue;
                    }
                    String boneNameLower = boneEntry.getKey().toLowerCase(Locale.ROOT);
                    if (isProtectedCoreBoneName(boneNameLower)) {
                        continue;
                    }
                    JsonElement scaleEl = boneAnim.get("scale");
                    if (isZeroScaleJson(scaleEl)) {
                        hidden.add(boneNameLower);
                    } else if (isParallel && isRoamingToggleScaleJson(scaleEl)) {
                        hidden.add(boneNameLower);
                    }
                }
            }
        } catch (Exception ignored) {
            // 动画探测属于纯增强步骤，失败时保留基础隐藏列表即可
        }
        return hidden;
    }

    private static boolean isProtectedCoreBoneName(String lowerName) {
        return lowerName.equals("root")
                || lowerName.equals("mroot")
                || lowerName.equals("guiroot")
                || lowerName.equals("allbody")
                || lowerName.equals("mallbody")
                || lowerName.equals("upbody")
                || lowerName.equals("mupbody")
                || lowerName.equals("upperbody")
                || lowerName.equals("mupperbody")
                || lowerName.equals("downbody")
                || lowerName.equals("head")
                || lowerName.equals("allhead")
                || lowerName.equals("mhead")
                || lowerName.equals("body")
                || lowerName.equals("torso")
                || lowerName.equals("pelvis")
                || lowerName.equals("arm")
                || lowerName.equals("leg")
                || lowerName.equals("legs")
                || lowerName.contains("leftarm")
                || lowerName.contains("rightarm")
                || lowerName.contains("leftleg")
                || lowerName.contains("rightleg")
                || lowerName.contains("leftforearm")
                || lowerName.contains("rightforearm")
                || lowerName.contains("leftlowerleg")
                || lowerName.contains("rightlowerleg");
    }

    private static boolean isZeroScaleJson(JsonElement el) {
        if (el.isJsonPrimitive()) {
            if (el.getAsJsonPrimitive().isNumber()) {
                return Math.abs(el.getAsDouble()) < 1.0E-5D;
            }
            if (el.getAsJsonPrimitive().isString()) {
                String s = el.getAsString().trim();
                return "0".equals(s) || "0.0".equals(s);
            }
        } else if (el.isJsonArray()) {
            JsonArray arr = el.getAsJsonArray();
            if (arr.size() == 3) {
                for (JsonElement item : arr) {
                    if (!isZeroScaleJson(item)) {
                        return false;
                    }
                }
                return true;
            }
        } else if (el.isJsonObject()) {
            for (Map.Entry<String, JsonElement> kf : el.getAsJsonObject().entrySet()) {
                if (isZeroScaleJson(kf.getValue())) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean isRoamingToggleScaleJson(JsonElement el) {
        if (el.isJsonPrimitive() && el.getAsJsonPrimitive().isString()) {
            String s = el.getAsString().trim().toLowerCase(Locale.ROOT);
            return s.startsWith("v.roaming.");
        }
        return false;
    }

    private static void applyHiddenBones(BakedGeoModel model, Set<String> hiddenLowerNames) {
        for (GeoBone top : model.topLevelBones()) {
            applyHiddenBonesRecursive(top, hiddenLowerNames);
        }
    }

    private static void applyHiddenBonesRecursive(GeoBone bone, Set<String> hiddenLowerNames) {
        if (hiddenLowerNames.contains(bone.getName().toLowerCase(Locale.ROOT))) {
            bone.setHidden(true);
            bone.setChildrenHidden(true);
            return;
        }
        for (GeoBone child : bone.getChildBones()) {
            applyHiddenBonesRecursive(child, hiddenLowerNames);
        }
    }

    private record NamedTextureRef(String label, String path) {
    }

    /**
     * 解析模型包声明的协议字段（兼容字符串形式 {@code "MIT"} 与 YSM 对象形式 {@code {"type": "All Rights Reserved"}}）。
     */
    private static String readLicense(JsonObject obj, String fallback) {
        if (obj == null) {
            return fallback;
        }
        String[] keys = {"license", "pack_license"};
        for (String key : keys) {
            if (!obj.has(key)) {
                continue;
            }
            JsonElement el = obj.get(key);
            if (el.isJsonPrimitive()) {
                String raw = el.getAsString().trim();
                if (!raw.isEmpty()) {
                    return raw;
                }
            } else if (el.isJsonObject()) {
                JsonObject licObj = el.getAsJsonObject();
                String type = getString(licObj, "type", getString(licObj, "name", null));
                if (type != null && !type.isBlank()) {
                    return type.trim();
                }
            }
        }
        return fallback;
    }

    private record ModelSpec(
            String modelId,
            String displayName,
            String author,
            String license,
            String description,
            String geoPath,
            String texturePath,
            @Nullable String animationPath,
            @Nullable String idleAnimationName,
            boolean softCloth,
            @Nullable GiantessModelDescriptor.HorizonPalette customPalette,
            SkeletonBoneMapper.AlignmentOverride alignmentOverride,
            Map<GiantessBoneSlot, String> boneOverrides,
            String sourceSummary,
            @Nullable String ysmHiddenProbeAnimPath
    ) {
    }

    private interface PackSource extends Closeable {
        List<String> listAllFiles();

        @Nullable
        byte[] readBytes(String normalizedPath) throws IOException;

        @Nullable
        default String findExactOrIgnoreCase(String candidate) {
            String target = candidate.toLowerCase(Locale.ROOT);
            for (String f : this.listAllFiles()) {
                if (f.toLowerCase(Locale.ROOT).equals(target)) {
                    return f;
                }
            }
            return null;
        }

        @Nullable
        default String findBySuffix(String suffix) {
            String lowerSuffix = "/" + suffix.toLowerCase(Locale.ROOT);
            String exactLower = suffix.toLowerCase(Locale.ROOT);
            for (String f : this.listAllFiles()) {
                String lf = f.toLowerCase(Locale.ROOT);
                if (lf.equals(exactLower) || lf.endsWith(lowerSuffix)) {
                    return f;
                }
            }
            return null;
        }

        @Nullable
        default String findFirstByFileName(String fileName) {
            List<String> all = this.findAllByFileName(fileName);
            return all.isEmpty() ? null : all.get(0);
        }

        default List<String> findAllByFileName(String fileName) {
            String lower = fileName.toLowerCase(Locale.ROOT);
            List<String> found = new ArrayList<>();
            for (String f : this.listAllFiles()) {
                if (baseNameOf(f).toLowerCase(Locale.ROOT).equals(lower)) {
                    found.add(f);
                }
            }
            return found;
        }

        default List<String> findAllByExtension(String ext) {
            String lowerExt = ext.toLowerCase(Locale.ROOT);
            List<String> found = new ArrayList<>();
            for (String f : this.listAllFiles()) {
                if (f.toLowerCase(Locale.ROOT).endsWith(lowerExt)) {
                    found.add(f);
                }
            }
            return found;
        }
    }

    private static final class DirectoryPackSource implements PackSource {
        private final Path rootDir;
        private final Map<String, Path> fileMap = new LinkedHashMap<>();
        private final List<String> fileList;

        DirectoryPackSource(Path rootDir) throws IOException {
            this.rootDir = rootDir;
            try (Stream<Path> walk = Files.walk(rootDir)) {
                walk.filter(Files::isRegularFile)
                        .sorted(Comparator.comparing(p -> rootDir.relativize(p).toString().toLowerCase(Locale.ROOT)))
                        .forEach(p -> {
                            String rel = rootDir.relativize(p).toString().replace('\\', '/');
                            this.fileMap.put(rel, p);
                        });
            }
            this.fileList = List.copyOf(this.fileMap.keySet());
        }

        @Override
        public List<String> listAllFiles() {
            return this.fileList;
        }

        @Override
        @Nullable
        public byte[] readBytes(String normalizedPath) throws IOException {
            Path p = this.fileMap.get(normalizedPath);
            return p != null ? Files.readAllBytes(p) : null;
        }

        @Override
        public void close() {
            // 文件夹包无需释放底层句柄
        }
    }

    private static final class ZipPackSource implements PackSource {
        private final ZipFile zipFile;
        private final Map<String, ZipEntry> entryMap = new LinkedHashMap<>();
        private final List<String> fileList;

        ZipPackSource(Path zipPath) throws IOException {
            this.zipFile = new ZipFile(zipPath.toFile(), StandardCharsets.UTF_8);
            List<String> names = new ArrayList<>();
            Enumeration<? extends ZipEntry> entries = this.zipFile.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                if (entry.isDirectory()) {
                    continue;
                }
                String norm = entry.getName().replace('\\', '/');
                while (norm.startsWith("/")) {
                    norm = norm.substring(1);
                }
                if (norm.isEmpty() || norm.startsWith("__MACOSX/")) {
                    continue;
                }
                this.entryMap.put(norm, entry);
                names.add(norm);
            }
            names.sort(Comparator.comparing(s -> s.toLowerCase(Locale.ROOT)));
            this.fileList = List.copyOf(names);
        }

        @Override
        public List<String> listAllFiles() {
            return this.fileList;
        }

        @Override
        @Nullable
        public byte[] readBytes(String normalizedPath) throws IOException {
            ZipEntry entry = this.entryMap.get(normalizedPath);
            if (entry == null) {
                return null;
            }
            try (InputStream is = this.zipFile.getInputStream(entry)) {
                return is.readAllBytes();
            }
        }

        @Override
        public void close() throws IOException {
            this.zipFile.close();
        }
    }
}
