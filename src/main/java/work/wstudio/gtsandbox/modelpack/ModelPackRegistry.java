package work.wstudio.gtsandbox.modelpack;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.logging.LogUtils;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundEvent;
import net.minecraftforge.fml.loading.FMLPaths;
import net.minecraftforge.registries.ForgeRegistries;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;

import work.wstudio.gtsandbox.api.dialogue.GiantessDialogueLine;
import work.wstudio.gtsandbox.api.dialogue.GiantessDialogueSet;
import work.wstudio.gtsandbox.api.dialogue.GiantessDialogueTrigger;
import work.wstudio.gtsandbox.api.sound.GiantessSoundSet;
import work.wstudio.gtsandbox.api.sound.GiantessSoundSlot;
import work.wstudio.gtsandbox.model.GiantessBoneSlot;
import work.wstudio.gtsandbox.model.GiantessModelCatalog;
import work.wstudio.gtsandbox.model.GiantessModelDescriptor;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Stream;

/**
 * 纯数据模型包统一注册中心（双端安全，零客户端类引用）：
 * <ul>
 *   <li>扫描运行目录下的 {@code data/gtsandbox/models/}，同时支持 {@code .zip} 与解压文件夹；</li>
 *   <li>解析 {@code modelpack.json} 元信息、角色定义、静态台词 JSON 与音效槽位映射 JSON；</li>
 *   <li>与代码扩展包（{@code GtsandboxAddonRegistry}）职责严格分离：模型包零代码、可热重载、联机默认宽松回退。</li>
 * </ul>
 */
public final class ModelPackRegistry {

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final ModelPackRegistry INSTANCE = new ModelPackRegistry();

    /** 已加载的模型包运行记录（含只读访问器，供客户端渲染器读取几何/动画/贴图）。 */
    public record LoadedPack(ModelPackManifest manifest, ModelPackContentReader reader) {
    }

    /** 单个模型条目与其来源读取器绑定。 */
    public record LoadedModel(ModelPackManifest.ModelEntry entry, ModelPackContentReader reader) {
    }

    private volatile Map<String, LoadedPack> packsById = Collections.emptyMap();
    private volatile Map<String, LoadedModel> modelsById = Collections.emptyMap();
    private volatile Map<String, GiantessDialogueSet> dialoguesByModelId = Collections.emptyMap();
    private volatile Map<String, GiantessSoundSet> soundsByModelId = Collections.emptyMap();

    private ModelPackRegistry() {
    }

    public static ModelPackRegistry getInstance() {
        return INSTANCE;
    }

    /**
     * 获取纯数据模型包目录（{@code <gameDir>/data/gtsandbox/models/}）。
     */
    public static Path getModelPacksDirectory() {
        return FMLPaths.GAMEDIR.get().resolve("data").resolve("gtsandbox").resolve("models");
    }

    /**
     * 重新扫描并加载 {@code data/gtsandbox/models/} 下全部纯数据模型包。
     */
    public synchronized void reload() {
        Path rootDir = getModelPacksDirectory();
        try {
            if (!Files.exists(rootDir)) {
                Files.createDirectories(rootDir);
            }
        } catch (IOException ex) {
            LOGGER.warn("[GTSandbox][ModelPack] 创建模型包目录失败: {}", rootDir, ex);
            return;
        }
        // 自动释放随模组打包的官方内置模型包（仅缺失时复制，不覆盖玩家本地修改）
        DefaultModelPackExtractor.ensureExtracted(rootDir);

        List<Path> candidates = new ArrayList<>();
        try (Stream<Path> stream = Files.list(rootDir)) {
            stream.forEach(candidates::add);
        } catch (IOException ex) {
            LOGGER.error("[GTSandbox][ModelPack] 扫描模型包目录失败: {}", rootDir, ex);
            return;
        }
        candidates.sort(Comparator.comparing(path -> path.getFileName().toString().toLowerCase(Locale.ROOT)));

        Map<String, LoadedPack> nextPacks = new LinkedHashMap<>();
        Map<String, LoadedModel> nextModels = new LinkedHashMap<>();
        Map<String, GiantessDialogueSet> nextDialogues = new LinkedHashMap<>();
        Map<String, GiantessSoundSet> nextSounds = new LinkedHashMap<>();
        Map<String, String> nextAliases = new LinkedHashMap<>();
        List<GiantessModelDescriptor> nextDescriptors = new ArrayList<>();

        for (Path candidate : candidates) {
            try {
                ModelPackContentReader reader = ModelPackContentReader.open(candidate);
                if (reader == null) {
                    continue;
                }
                ModelPackManifest manifest = null;
                if (reader.exists(ModelPackManifest.MANIFEST_FILE_NAME)) {
                    String rawManifest = reader.readUtf8(ModelPackManifest.MANIFEST_FILE_NAME);
                    if (rawManifest != null && !rawManifest.isBlank()) {
                        manifest = parseManifest(rawManifest, reader, candidate);
                    }
                } else {
                    // 无 modelpack.json 时自动尝试按开源（明文）YSM 文件夹/ZIP 适配，严禁解密 YSGP
                    manifest = OpenYsmPackAdapter.tryParse(reader, candidate);
                }
                if (manifest == null) {
                    continue;
                }
                if (nextPacks.containsKey(manifest.packId())) {
                    LOGGER.warn("[GTSandbox][ModelPack] 发现重复 packId={}，忽略 {}", manifest.packId(), candidate.getFileName());
                    continue;
                }
                nextPacks.put(manifest.packId(), new LoadedPack(manifest, reader));
                nextAliases.putAll(manifest.aliases());
                boolean isOfficialBuiltin = DefaultModelPackExtractor.isBuiltinPackId(manifest.packId());

                for (ModelPackManifest.ModelEntry entry : manifest.models()) {
                    if (GiantessModelCatalog.isCoreBuiltin(entry.modelId())) {
                        LOGGER.warn("[GTSandbox][ModelPack] 忽略与核心兜底模型冲突的模型 ID: {}", entry.modelId());
                        continue;
                    }
                    nextModels.put(entry.modelId(), new LoadedModel(entry, reader));
                    nextDescriptors.add(entry.toDescriptor(isOfficialBuiltin));

                    GiantessDialogueSet dialogueSet = parseDialogueSet(reader, entry);
                    if (dialogueSet != null && dialogueSet.getTotalLineCount() > 0) {
                        nextDialogues.put(entry.modelId(), dialogueSet);
                    }
                    GiantessSoundSet soundSet = parseSoundSet(reader, entry);
                    if (soundSet != null && !soundSet.getOverrides().isEmpty()) {
                        nextSounds.put(entry.modelId(), soundSet);
                    }
                }
            } catch (Exception ex) {
                LOGGER.error("[GTSandbox][ModelPack] 解析模型包失败: {}", candidate.getFileName(), ex);
            }
        }

        this.packsById = Collections.unmodifiableMap(nextPacks);
        this.modelsById = Collections.unmodifiableMap(nextModels);
        this.dialoguesByModelId = Collections.unmodifiableMap(nextDialogues);
        this.soundsByModelId = Collections.unmodifiableMap(nextSounds);

        GiantessModelCatalog.setModelPackDescriptors(nextDescriptors, nextAliases);
        LOGGER.info("[GTSandbox][ModelPack] 模型包加载完成: 包={}, 模型={}, 台词集={}, 音效集={}, 别名={}",
                nextPacks.size(),
                nextModels.size(),
                nextDialogues.size(),
                nextSounds.size(),
                nextAliases.size());
    }

    public List<LoadedPack> getLoadedPacks() {
        return List.copyOf(this.packsById.values());
    }

    public List<LoadedModel> getLoadedModels() {
        return List.copyOf(this.modelsById.values());
    }

    @Nullable
    public LoadedModel getLoadedModel(@Nullable String modelId) {
        if (modelId == null || modelId.isBlank()) {
            return null;
        }
        return this.modelsById.get(GiantessModelCatalog.normalizeModelId(modelId));
    }

    public List<ModelPackManifest.ModelEntry> getModelsForPack(@Nullable String packId) {
        if (packId == null || packId.isBlank()) {
            return List.of();
        }
        LoadedPack pack = this.packsById.get(packId.trim().toLowerCase(Locale.ROOT));
        return pack != null ? pack.manifest().models() : List.of();
    }

    @Nullable
    public GiantessDialogueSet getDialogueSetForModel(@Nullable String modelId) {
        if (modelId == null || modelId.isBlank()) {
            return null;
        }
        return this.dialoguesByModelId.get(GiantessModelCatalog.normalizeModelId(modelId));
    }

    @Nullable
    public GiantessSoundSet getSoundSetForModel(@Nullable String modelId) {
        if (modelId == null || modelId.isBlank()) {
            return null;
        }
        return this.soundsByModelId.get(GiantessModelCatalog.normalizeModelId(modelId));
    }

    @Nullable
    private static ModelPackManifest parseManifest(
            String rawJson,
            ModelPackContentReader reader,
            Path sourcePath
    ) {
        JsonObject root = JsonParser.parseString(rawJson).getAsJsonObject();
        int formatVersion = getInt(root, "formatVersion", ModelPackManifest.CURRENT_FORMAT_VERSION);
        if (formatVersion > ModelPackManifest.CURRENT_FORMAT_VERSION) {
            LOGGER.warn("[GTSandbox][ModelPack] {} 声明格式版本 {} 高于当前支持版本 {}，仍尝试兼容解析",
                    sourcePath.getFileName(), formatVersion, ModelPackManifest.CURRENT_FORMAT_VERSION);
        }

        String rawPackId = getString(root, "packId", null);
        if (rawPackId == null || rawPackId.isBlank()) {
            rawPackId = stripZipExtension(sourcePath.getFileName().toString());
        }
        String packId = GiantessModelCatalog.sanitizeIdSegment(rawPackId, "pack");
        String displayName = getString(root, "displayName", packId);
        String version = getString(root, "version", "1.0.0");
        String author = getString(root, "author", "未知作者");
        String license = getString(root, "license", "未声明");
        String description = getString(root, "description", "");

        List<ModelPackManifest.ModelEntry> models = new ArrayList<>();
        Map<String, String> aliases = new LinkedHashMap<>();

        if (root.has("models") && root.get("models").isJsonArray()) {
            JsonArray arr = root.getAsJsonArray("models");
            for (JsonElement element : arr) {
                if (!element.isJsonObject()) {
                    continue;
                }
                ModelPackManifest.ModelEntry entry = parseModelEntry(
                        element.getAsJsonObject(),
                        packId,
                        author,
                        license,
                        reader,
                        aliases
                );
                if (entry != null) {
                    models.add(entry);
                }
            }
        }

        if (models.isEmpty()) {
            LOGGER.warn("[GTSandbox][ModelPack] {} 未声明任何有效模型，跳过", sourcePath.getFileName());
            return null;
        }

        if (root.has("aliases") && root.get("aliases").isJsonObject()) {
            JsonObject aliasObj = root.getAsJsonObject("aliases");
            for (Map.Entry<String, JsonElement> e : aliasObj.entrySet()) {
                if (e.getValue().isJsonPrimitive()) {
                    aliases.put(e.getKey(), e.getValue().getAsString());
                }
            }
        }

        String sha256 = reader.computeSha256();
        return new ModelPackManifest(
                formatVersion,
                packId,
                displayName,
                version,
                author,
                license,
                description,
                sha256,
                List.copyOf(models),
                Collections.unmodifiableMap(aliases)
        );
    }

    @Nullable
    private static ModelPackManifest.ModelEntry parseModelEntry(
            JsonObject obj,
            String packId,
            String defaultAuthor,
            String defaultLicense,
            ModelPackContentReader reader,
            Map<String, String> aliasesOut
    ) {
        String rawName = getString(obj, "name", getString(obj, "id", null));
        if (rawName == null || rawName.isBlank()) {
            return null;
        }
        String modelName = GiantessModelCatalog.sanitizeIdSegment(rawName, "model");
        String modelId = GiantessModelCatalog.MODEL_PACK_PREFIX + packId + "/" + modelName;

        String geoPath = ModelPackContentReader.normalizeRelativePath(getString(obj, "geo", null));
        String texturePath = ModelPackContentReader.normalizeRelativePath(getString(obj, "texture", null));
        if (geoPath == null || texturePath == null) {
            LOGGER.warn("[GTSandbox][ModelPack] 模型 {} 缺少 geo 或 texture 路径，跳过", modelId);
            return null;
        }
        if (!reader.exists(geoPath) || !reader.exists(texturePath)) {
            LOGGER.warn("[GTSandbox][ModelPack] 模型 {} 的资源文件不存在: geo={}, texture={}",
                    modelId, geoPath, texturePath);
            return null;
        }

        String animationPath = ModelPackContentReader.normalizeRelativePath(getString(obj, "animation", null));
        if (animationPath != null && !reader.exists(animationPath)) {
            LOGGER.warn("[GTSandbox][ModelPack] 模型 {} 的动画文件不存在（将回退程序化 IK）: {}", modelId, animationPath);
            animationPath = null;
        }
        String dialoguePath = ModelPackContentReader.normalizeRelativePath(getString(obj, "dialogues", null));
        String soundPath = ModelPackContentReader.normalizeRelativePath(getString(obj, "sounds", null));

        String displayName = getString(obj, "displayName", modelName);
        String author = getString(obj, "author", defaultAuthor);
        String license = getString(obj, "license", defaultLicense);
        String description = getString(obj, "description", "");
        boolean softClothStyle = getBoolean(obj, "softClothStyle", true);
        String idleAnimation = getString(obj, "idleAnimation", null);
        String rigSummary = getString(obj, "rigSummary", "纯数据模型包");

        Map<GiantessBoneSlot, String> boneOverrides = parseBoneOverrides(obj);
        ModelPackManifest.AlignmentConfig alignment = parseAlignment(obj);
        GiantessModelDescriptor.HorizonPalette palette = parsePalette(obj);

        if (obj.has("aliases") && obj.get("aliases").isJsonArray()) {
            for (JsonElement aliasEl : obj.getAsJsonArray("aliases")) {
                if (aliasEl.isJsonPrimitive()) {
                    aliasesOut.put(aliasEl.getAsString(), modelId);
                }
            }
        }

        return new ModelPackManifest.ModelEntry(
                modelId,
                packId,
                modelName,
                displayName,
                author,
                license,
                description,
                softClothStyle,
                geoPath,
                texturePath,
                animationPath,
                idleAnimation,
                dialoguePath,
                soundPath,
                boneOverrides,
                alignment,
                palette,
                rigSummary
        );
    }

    private static Map<GiantessBoneSlot, String> parseBoneOverrides(JsonObject obj) {
        if (!obj.has("boneOverrides") || !obj.get("boneOverrides").isJsonObject()) {
            return Map.of();
        }
        EnumMap<GiantessBoneSlot, String> map = new EnumMap<>(GiantessBoneSlot.class);
        JsonObject boneObj = obj.getAsJsonObject("boneOverrides");
        for (Map.Entry<String, JsonElement> entry : boneObj.entrySet()) {
            if (!entry.getValue().isJsonPrimitive()) {
                continue;
            }
            GiantessBoneSlot slot = parseBoneSlot(entry.getKey());
            if (slot != null) {
                map.put(slot, entry.getValue().getAsString());
            }
        }
        return Collections.unmodifiableMap(map);
    }

    @Nullable
    private static GiantessBoneSlot parseBoneSlot(String rawName) {
        String normalized = rawName.trim().toUpperCase(Locale.ROOT);
        for (GiantessBoneSlot slot : GiantessBoneSlot.values()) {
            if (slot.name().equals(normalized)) {
                return slot;
            }
        }
        return null;
    }

    private static ModelPackManifest.AlignmentConfig parseAlignment(JsonObject obj) {
        if (!obj.has("alignment") || !obj.get("alignment").isJsonObject()) {
            return ModelPackManifest.AlignmentConfig.DEFAULT;
        }
        JsonObject alignObj = obj.getAsJsonObject("alignment");
        boolean autoNormalize = getBoolean(alignObj, "autoNormalize", true);
        Float scaleOverride = alignObj.has("scaleOverride") && alignObj.get("scaleOverride").isJsonPrimitive()
                ? alignObj.get("scaleOverride").getAsFloat()
                : null;
        float yOffsetPx = getFloat(alignObj, "yOffsetPx", 0.0F);
        boolean forwardFlip180 = getBoolean(alignObj, "forwardFlip180", false);
        return new ModelPackManifest.AlignmentConfig(autoNormalize, scaleOverride, yOffsetPx, forwardFlip180);
    }

    private static GiantessModelDescriptor.HorizonPalette parsePalette(JsonObject obj) {
        if (!obj.has("horizonPalette") || !obj.get("horizonPalette").isJsonObject()) {
            return GiantessModelDescriptor.HorizonPalette.ANIME_DEFAULT;
        }
        JsonObject p = obj.getAsJsonObject("horizonPalette");
        GiantessModelDescriptor.HorizonPalette def = GiantessModelDescriptor.HorizonPalette.ANIME_DEFAULT;
        float[] leg = readRgb(p, "leg", def.legR(), def.legG(), def.legB());
        float[] skirt = readRgb(p, "skirt", def.skirtR(), def.skirtG(), def.skirtB());
        float[] torso = readRgb(p, "torso", def.torsoR(), def.torsoG(), def.torsoB());
        float[] arm = readRgb(p, "arm", def.armR(), def.armG(), def.armB());
        float[] head = readRgb(p, "head", def.headR(), def.headG(), def.headB());
        float[] hair = readRgb(p, "hair", def.hairR(), def.hairG(), def.hairB());
        boolean animeSilhouette = getBoolean(p, "animeSilhouette", true);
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

    private static float[] readRgb(JsonObject obj, String key, float defR, float defG, float defB) {
        if (!obj.has(key) || !obj.get(key).isJsonArray()) {
            return new float[]{defR, defG, defB};
        }
        JsonArray arr = obj.getAsJsonArray(key);
        if (arr.size() < 3) {
            return new float[]{defR, defG, defB};
        }
        return new float[]{
                clamp01(arr.get(0).getAsFloat()),
                clamp01(arr.get(1).getAsFloat()),
                clamp01(arr.get(2).getAsFloat())
        };
    }

    private static float clamp01(float value) {
        return Math.max(0.0F, Math.min(1.0F, value));
    }

    @Nullable
    private static GiantessDialogueSet parseDialogueSet(
            ModelPackContentReader reader,
            ModelPackManifest.ModelEntry entry
    ) throws IOException {
        if (entry.dialoguePath() == null) {
            return null;
        }
        String rawJson = reader.readUtf8(entry.dialoguePath());
        if (rawJson == null || rawJson.isBlank()) {
            return null;
        }
        JsonObject root = JsonParser.parseString(rawJson).getAsJsonObject();
        GiantessDialogueSet.Builder builder = GiantessDialogueSet.builder(entry.packId(), entry.name() + "_dialogue");
        builder.cooldownTicks(getInt(root, "cooldownTicks", 60));

        JsonObject linesObj = root.has("lines") && root.get("lines").isJsonObject()
                ? root.getAsJsonObject("lines")
                : root;
        for (Map.Entry<String, JsonElement> triggerEntry : linesObj.entrySet()) {
            if (!triggerEntry.getValue().isJsonArray()) {
                continue;
            }
            // 未知或属于未安装扩展包的触发槽位静默跳过，保证模型包跨版本/跨扩展兼容
            GiantessDialogueTrigger trigger = GiantessDialogueTrigger.fromId(triggerEntry.getKey());
            if (trigger == null) {
                LOGGER.debug("[GTSandbox][ModelPack] 模型 {} 跳过未知台词触发槽位: {}",
                        entry.modelId(), triggerEntry.getKey());
                continue;
            }
            for (JsonElement lineEl : triggerEntry.getValue().getAsJsonArray()) {
                GiantessDialogueLine line = parseDialogueLine(lineEl);
                if (line != null) {
                    builder.addLine(trigger, line);
                }
            }
        }
        return builder.build();
    }

    @Nullable
    private static GiantessDialogueLine parseDialogueLine(JsonElement element) {
        if (element.isJsonPrimitive()) {
            String text = element.getAsString();
            return text.isBlank() ? null : GiantessDialogueLine.literal(text, null);
        }
        if (!element.isJsonObject()) {
            return null;
        }
        JsonObject obj = element.getAsJsonObject();
        String key = getString(obj, "key", null);
        String text = getString(obj, "text", null);
        boolean translatable = key != null && !key.isBlank();
        String content = translatable ? key : text;
        if (content == null || content.isBlank()) {
            return null;
        }
        SoundEvent voice = resolveSoundEvent(getString(obj, "voiceSound", null));
        float volume = getFloat(obj, "voiceVolume", 1.0F);
        float pitch = getFloat(obj, "voicePitch", 1.0F);
        int weight = Math.max(1, getInt(obj, "weight", 1));
        boolean sendToChat = getBoolean(obj, "sendToChat", false);
        return new GiantessDialogueLine(content, translatable, voice, volume, pitch, weight, sendToChat);
    }

    @Nullable
    private static GiantessSoundSet parseSoundSet(
            ModelPackContentReader reader,
            ModelPackManifest.ModelEntry entry
    ) throws IOException {
        if (entry.soundPath() == null) {
            return null;
        }
        String rawJson = reader.readUtf8(entry.soundPath());
        if (rawJson == null || rawJson.isBlank()) {
            return null;
        }
        JsonObject root = JsonParser.parseString(rawJson).getAsJsonObject();
        JsonObject slotsObj = root.has("slots") && root.get("slots").isJsonObject()
                ? root.getAsJsonObject("slots")
                : root;
        GiantessSoundSet.Builder builder = GiantessSoundSet.builder(entry.packId(), entry.name() + "_sound");

        for (Map.Entry<String, JsonElement> slotEntry : slotsObj.entrySet()) {
            GiantessSoundSlot slot = GiantessSoundSlot.fromId(slotEntry.getKey());
            if (slot == null) {
                LOGGER.debug("[GTSandbox][ModelPack] 模型 {} 跳过未知音效槽位: {}",
                        entry.modelId(), slotEntry.getKey());
                continue;
            }
            if (slotEntry.getValue().isJsonPrimitive()) {
                SoundEvent sound = resolveSoundEvent(slotEntry.getValue().getAsString());
                if (sound != null) {
                    builder.override(slot, sound);
                }
                continue;
            }
            if (!slotEntry.getValue().isJsonObject()) {
                continue;
            }
            JsonObject obj = slotEntry.getValue().getAsJsonObject();
            SoundEvent sound = resolveSoundEvent(getString(obj, "sound", null));
            if (sound == null) {
                continue;
            }
            float volume = getFloat(obj, "volumeMultiplier", 1.0F);
            float pitch = getFloat(obj, "pitchMultiplier", 1.0F);
            boolean keepFallback = getBoolean(obj, "keepFallbackLayer", false);
            builder.override(slot, sound, volume, pitch, keepFallback);
        }
        return builder.build();
    }

    @Nullable
    private static SoundEvent resolveSoundEvent(@Nullable String rawId) {
        if (rawId == null || rawId.isBlank()) {
            return null;
        }
        ResourceLocation location = ResourceLocation.tryParse(rawId.trim());
        if (location == null) {
            return null;
        }
        return ForgeRegistries.SOUND_EVENTS.getValue(location);
    }

    private static String stripZipExtension(String fileName) {
        if (fileName.toLowerCase(Locale.ROOT).endsWith(".zip")) {
            return fileName.substring(0, fileName.length() - 4);
        }
        return fileName;
    }

    @Nullable
    private static String getString(JsonObject obj, String key, @Nullable String fallback) {
        if (obj.has(key) && obj.get(key).isJsonPrimitive()) {
            return obj.get(key).getAsString();
        }
        return fallback;
    }

    private static int getInt(JsonObject obj, String key, int fallback) {
        if (obj.has(key) && obj.get(key).isJsonPrimitive()) {
            try {
                return obj.get(key).getAsInt();
            } catch (NumberFormatException ignored) {
                // 非法数值回退默认值，防止单个坏配置拖垮全部模型包
                return fallback;
            }
        }
        return fallback;
    }

    private static float getFloat(JsonObject obj, String key, float fallback) {
        if (obj.has(key) && obj.get(key).isJsonPrimitive()) {
            try {
                return obj.get(key).getAsFloat();
            } catch (NumberFormatException ignored) {
                // 非法浮点回退默认值
                return fallback;
            }
        }
        return fallback;
    }

    private static boolean getBoolean(JsonObject obj, String key, boolean fallback) {
        if (obj.has(key) && obj.get(key).isJsonPrimitive()) {
            return obj.get(key).getAsBoolean();
        }
        return fallback;
    }
}
