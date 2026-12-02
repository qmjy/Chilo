/*
 * Copyright (c) 2023 QMJY.
 *
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *
 *        https://www.apache.org/licenses/LICENSE-2.0
 *
 *   Unless required by applicable law or agreed to in writing, software
 *   distributed under the License is distributed on an "AS IS" BASIS,
 *   WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *   See the License for the specific language governing permissions and
 *   limitations under the License.
 */

package io.github.qmjy.mapserver.service;

import io.github.qmjy.mapserver.MapServerDataCenter;
import io.github.qmjy.mapserver.config.AppConfig;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.core.io.support.ResourcePatternResolver;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.springframework.web.multipart.MultipartFile;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * 地图字形（glyph PBF）字体库管理。
 *
 * <p>字体库有两类来源：</p>
 * <ul>
 *     <li>发行包内置：classpath:/static/fonts/&lt;字体名&gt;/&lt;start&gt;-&lt;end&gt;.pbf</li>
 *     <li>数据目录：--dataPath/assets/fonts/&lt;字体名&gt;/&lt;start&gt;-&lt;end&gt;.pbf
 *     （兼容旧版 --dataPath/fonts 布局）</li>
 * </ul>
 * 数据目录中的同名字体优先于内置字体，上传的新字体即时注册到 {@link MapServerDataCenter}，
 * 因此无需重启即可通过 /api/fonts/{fontstack}/{range}.pbf 提供给 MapLibre / Mapbox GL 使用。
 */
@Service
public class FontLibraryService {
    private static final Logger logger = LoggerFactory.getLogger(FontLibraryService.class);

    /** 单个上传文件上限（256 MB）。 */
    public static final long MAX_UPLOAD_FILE_BYTES = 256L * 1024 * 1024;
    /** 解压后累计写入上限（512 MB），防止 zip 炸弹。 */
    public static final long MAX_EXPANDED_BYTES = 512L * 1024 * 1024;
    /** 单个 .pbf 上限（16 MB）。 */
    public static final long MAX_SINGLE_PBF_BYTES = 16L * 1024 * 1024;
    /** 压缩包内条目上限。 */
    public static final int MAX_ZIP_ENTRIES = 4096;

    private static final Pattern RANGE_FILE_PATTERN = Pattern.compile("^(\\d{1,5})-(\\d{1,5})\\.pbf$");
    private static final String BUILTIN_MARKER = "/fonts/";
    private static final ResourcePatternResolver RESOURCE_RESOLVER = new PathMatchingResourcePatternResolver();

    private final AppConfig appConfig;
    private final MapServerDataCenter dataCenter;

    /** 内置字体在发行包内不会变化，启动时扫描一次即可。 */
    private final Map<String, FontInfo> builtinFonts = new LinkedHashMap<>();

    public FontLibraryService(AppConfig appConfig, MapServerDataCenter dataCenter) {
        this.appConfig = appConfig;
        this.dataCenter = dataCenter;
    }

    @PostConstruct
    public void scanBuiltinFonts() {
        try {
            Resource[] resources = RESOURCE_RESOLVER.getResources("classpath*:/static/fonts/*/*.pbf");
            for (Resource resource : resources) {
                String name = extractFontName(resource);
                if (name == null) {
                    continue;
                }
                long length = 0;
                try {
                    length = resource.contentLength();
                } catch (IOException e) {
                    logger.warn("无法读取内置字体文件大小: {}", resource);
                }
                FontInfo info = builtinFonts.computeIfAbsent(name,
                        key -> new FontInfo(key, "built-in", "classpath:/static/fonts/" + key));
                info.pbfCount++;
                info.sizeBytes += Math.max(0, length);
            }
            logger.info("扫描到 {} 个内置字体库", builtinFonts.size());
        } catch (IOException e) {
            logger.error("扫描内置字体库失败", e);
        }
    }

    /**
     * 全量字体名称（内置 + 数据目录），供 /api/fonts 兼容接口使用。
     *
     * @return 排序后的字体名称集合
     */
    public Set<String> listFontNames() {
        Set<String> names = new TreeSet<>(builtinFonts.keySet());
        scanDataFonts().forEach(info -> names.add(info.name));
        names.addAll(dataCenter.getFontsMap().keySet());
        return names;
    }

    /**
     * 字体库清单，包含来源、路径、文件数、体积及访问地址。
     *
     * @return 给前端页面使用的数据结构
     */
    public Map<String, Object> catalog() {
        List<FontInfo> dataFonts = scanDataFonts();
        Set<String> dataFontNames = new LinkedHashSet<>();
        for (FontInfo info : dataFonts) {
            dataFontNames.add(info.name);
        }

        List<Map<String, Object>> items = new ArrayList<>();
        for (FontInfo info : builtinFonts.values()) {
            Map<String, Object> item = wrapItem(info);
            item.put("shadowed", dataFontNames.contains(info.name));
            items.add(item);
        }
        for (FontInfo info : dataFonts) {
            Map<String, Object> item = wrapItem(info);
            item.put("shadowed", builtinFonts.containsKey(info.name));
            items.add(item);
        }
        items.sort((left, right) -> String.valueOf(left.get("name")).compareToIgnoreCase(String.valueOf(right.get("name"))));

        String dataPath = appConfig.getDataPath();
        boolean configured = StringUtils.hasLength(dataPath);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("dataPathConfigured", configured);
        data.put("dataPath", configured ? dataPath : "");
        data.put("fontRoot", configured ? fontRoot().toString() : "");
        data.put("glyphUrlTemplate", "/api/fonts/{fontstack}/{range}.pbf");
        data.put("builtinCount", builtinFonts.size());
        data.put("datapathCount", dataFonts.size());
        data.put("items", items);
        data.put("limits", limits());
        return data;
    }

    /**
     * 上传 .zip 字体包或单个 .pbf 字形文件。
     *
     * @param file         上传文件
     * @param fontNameRaw  字体名称，可为空（由压缩包目录名/文件名推导）
     * @param overwrite    是否覆盖已存在的同名 range 文件
     * @return 上传结果统计
     * @throws FontUploadException 参数或内容不符合字体规范
     * @throws IOException         写入数据目录失败
     */
    public Map<String, Object> upload(MultipartFile file, String fontNameRaw, boolean overwrite)
            throws FontUploadException, IOException {
        if (file == null || file.isEmpty()) {
            throw new FontUploadException("请选择要上传的字体文件");
        }
        if (file.getSize() > MAX_UPLOAD_FILE_BYTES) {
            throw new FontUploadException("文件超过 " + formatSize(MAX_UPLOAD_FILE_BYTES) + " 上限");
        }
        String dataPath = appConfig.getDataPath();
        if (!StringUtils.hasLength(dataPath)) {
            throw new FontUploadException("服务未配置 --dataPath，无法保存字体；请先在启动参数中设置数据目录");
        }

        String originalName = file.getOriginalFilename();
        String fileName = originalName == null ? "" : originalName.replace('\\', '/');
        fileName = fileName.contains("/") ? fileName.substring(fileName.lastIndexOf('/') + 1) : fileName;
        String lowerName = fileName.toLowerCase();
        if (!lowerName.endsWith(".zip") && !lowerName.endsWith(".pbf")) {
            throw new FontUploadException("仅支持 .zip 字体包或 .pbf 字形文件，不支持 ttf/otf/woff 等原始字体");
        }

        String fontName = fontNameRaw == null ? "" : fontNameRaw.trim();
        if (!fontName.isEmpty() && !isValidFontName(fontName)) {
            throw new FontUploadException("字体名称不合法：不能包含路径分隔符或 : * ? \" < > | 等字符，长度需在 1-100 之间");
        }

        Path root = fontRoot();
        Files.createDirectories(root);
        UploadStat stat = new UploadStat();
        if (lowerName.endsWith(".zip")) {
            unzipFontPack(file, fileName, fontName, overwrite, root, stat);
        } else {
            if (fontName.isEmpty()) {
                throw new FontUploadException("上传单个 .pbf 时必须填写字体名称");
            }
            if (!isValidRangeFileName(fileName)) {
                throw new FontUploadException("字形文件名不符合规范：" + fileName + "，应为 0-255.pbf 这类 256 码位区间命名");
            }
            writeGlyph(root, fontName, fileName, file.getInputStream(), overwrite, stat);
        }

        if (stat.pbfCount == 0) {
            throw new FontUploadException("未找到有效的 .pbf 字形文件，请检查压缩包内容");
        }
        // 让 /api/fonts/{fontstack}/{range}.pbf 立即可以命中新字体（无需重启）
        for (String name : stat.fontNames) {
            dataCenter.initFontsFile(root.resolve(name).toFile());
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("fontNames", new ArrayList<>(stat.fontNames));
        result.put("pbfCount", stat.pbfCount);
        result.put("written", stat.written);
        result.put("overwritten", stat.overwritten);
        result.put("skipped", stat.skipped);
        result.put("ignored", stat.ignored);
        result.put("totalBytes", stat.totalBytes);
        result.put("fontRoot", root.toString());
        return result;
    }

    /**
     * 校验字形 range 文件名：start 必须是 256 的整数倍，end = start + 255，且不超过 65535。
     */
    public static boolean isValidRangeFileName(String fileName) {
        if (fileName == null) {
            return false;
        }
        Matcher matcher = RANGE_FILE_PATTERN.matcher(fileName);
        if (!matcher.matches()) {
            return false;
        }
        try {
            int start = Integer.parseInt(matcher.group(1));
            int end = Integer.parseInt(matcher.group(2));
            return start % 256 == 0 && end == start + 255 && end <= 65535;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    /**
     * 校验字体库目录名，防止路径穿越与非法文件名。
     */
    public static boolean isValidFontName(String fontName) {
        if (fontName == null || fontName.isEmpty() || fontName.length() > 100) {
            return false;
        }
        if (fontName.startsWith(".") || fontName.contains("..")
                || fontName.endsWith(".") || fontName.endsWith(" ")) {
            return false;
        }
        // Windows 保留设备名无法作为目录名
        String stem = fontName.split("\\.", 2)[0].toUpperCase(Locale.ROOT);
        if (stem.matches("CON|PRN|AUX|NUL|COM[1-9]|LPT[1-9]")) {
            return false;
        }
        if (fontName.contains("/") || fontName.contains("\\") || fontName.contains(":")
                || fontName.contains("*") || fontName.contains("?") || fontName.contains("\"")
                || fontName.contains("<") || fontName.contains(">") || fontName.contains("|")) {
            return false;
        }
        for (int i = 0; i < fontName.length(); i++) {
            if (Character.isISOControl(fontName.charAt(i))) {
                return false;
            }
        }
        return true;
    }

    private void unzipFontPack(MultipartFile file, String zipFileName, String requestedFontName,
                               boolean overwrite, Path root, UploadStat stat) throws IOException {
        String fallbackName = zipFileName.substring(0, zipFileName.length() - 4).trim();
        ZipInputStream zipInputStream = null;
        try {
            zipInputStream = new ZipInputStream(new BufferedInputStream(file.getInputStream()), StandardCharsets.UTF_8);
            ZipEntry entry;
            int entries = 0;
            while ((entry = zipInputStream.getNextEntry()) != null) {
                if (++entries > MAX_ZIP_ENTRIES) {
                    throw new FontUploadException("压缩包条目超过 " + MAX_ZIP_ENTRIES + " 个，请拆分后上传");
                }
                if (entry.isDirectory()) {
                    continue;
                }
                String rawName = entry.getName().replace('\\', '/');
                String[] segments = rawName.split("/");
                if (rawName.startsWith("/") || Arrays.asList(segments).contains("..")) {
                    throw new FontUploadException("压缩包包含非法路径：" + rawName);
                }
                String baseName = segments[segments.length - 1];
                if (baseName.startsWith(".") || rawName.startsWith("__MACOSX/")) {
                    stat.ignored++;
                    continue;
                }
                if (!baseName.toLowerCase().endsWith(".pbf")) {
                    // LICENSE / README / ttf 源文件等不影响字形服务，忽略并计数提醒用户
                    stat.ignored++;
                    continue;
                }
                if (!isValidRangeFileName(baseName)) {
                    throw new FontUploadException("压缩包内字形文件命名不符合规范：" + rawName
                            + "，应为 0-255.pbf 这类 256 码位区间命名");
                }
                if (entry.getSize() == 0 || entry.getSize() > MAX_SINGLE_PBF_BYTES) {
                    throw new FontUploadException("字形文件大小异常：" + rawName);
                }

                String fontName = requestedFontName;
                if (fontName.isEmpty()) {
                    fontName = segments.length >= 2 ? segments[segments.length - 2] : fallbackName;
                }
                if (!isValidFontName(fontName)) {
                    throw new FontUploadException("无法从压缩包推导合法的字体名称（" + fontName
                            + "），请在页面填写字体名称后重试");
                }
                writeGlyph(root, fontName, baseName, zipInputStream, overwrite, stat);
            }
        } finally {
            if (zipInputStream != null) {
                zipInputStream.close();
            }
        }
    }

    private void writeGlyph(Path root, String fontName, String rangeFileName, InputStream inputStream,
                            boolean overwrite, UploadStat stat) throws IOException {
        stat.pbfCount++;
        Path target = root.resolve(fontName).resolve(rangeFileName).toAbsolutePath().normalize();
        if (!target.startsWith(root)) {
            throw new FontUploadException("非法的字体目标路径");
        }
        boolean existed = Files.exists(target);
        if (existed && !overwrite) {
            stat.skipped++;
            stat.fontNames.add(fontName);
            return;
        }
        Files.createDirectories(target.getParent());
        Path temp = Files.createTempFile(target.getParent(), ".glyph-", ".tmp");
        long size;
        try {
            try (OutputStream outputStream = Files.newOutputStream(temp)) {
                size = copyLimited(inputStream, outputStream, MAX_SINGLE_PBF_BYTES);
            }
            if (size == 0) {
                throw new FontUploadException("字形文件为空：" + rangeFileName);
            }
            if (stat.totalBytes + size > MAX_EXPANDED_BYTES) {
                throw new FontUploadException("解压内容超过 " + formatSize(MAX_EXPANDED_BYTES) + " 上限，请拆分后上传");
            }
            Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temp);
        }
        stat.totalBytes += size;
        stat.written++;
        if (existed) {
            stat.overwritten++;
        }
        stat.fontNames.add(fontName);
    }

    private static long copyLimited(InputStream inputStream, OutputStream outputStream, long limit) throws IOException {
        byte[] buffer = new byte[8192];
        long total = 0;
        int read;
        while ((read = inputStream.read(buffer)) != -1) {
            total += read;
            if (total > limit) {
                throw new FontUploadException("单个字形文件超过 " + formatSize(limit) + " 上限");
            }
            outputStream.write(buffer, 0, read);
        }
        return total;
    }

    private List<FontInfo> scanDataFonts() {
        List<FontInfo> result = new ArrayList<>();
        String dataPath = appConfig.getDataPath();
        if (!StringUtils.hasLength(dataPath)) {
            return result;
        }
        // assets/fonts 为当前规范目录；fonts 为旧版数据目录，继续兼容读取
        Path[] roots = {Paths.get(dataPath, "assets", "fonts"), Paths.get(dataPath, "fonts")};
        Set<String> seen = new LinkedHashSet<>();
        for (Path root : roots) {
            if (!Files.isDirectory(root)) {
                continue;
            }
            File[] dirs = root.toFile().listFiles(File::isDirectory);
            if (dirs == null) {
                continue;
            }
            for (File dir : dirs) {
                if (!seen.add(dir.getName()) || !isValidFontName(dir.getName())) {
                    continue;
                }
                FontInfo info = new FontInfo(dir.getName(), "datapath", dir.getAbsolutePath());
                File[] pbfs = dir.listFiles((folder, name) -> name.endsWith(".pbf"));
                if (pbfs != null) {
                    for (File pbf : pbfs) {
                        info.pbfCount++;
                        info.sizeBytes += pbf.length();
                    }
                }
                if (info.pbfCount > 0) {
                    result.add(info);
                    // 兼容旧布局 / 运行期新增目录：登记后即可通过 glyph API 访问
                    dataCenter.initFontsFile(dir);
                }
            }
        }
        return result;
    }

    private Path fontRoot() {
        return Paths.get(appConfig.getDataPath(), "assets", "fonts").toAbsolutePath().normalize();
    }

    private static String extractFontName(Resource resource) throws IOException {
        String path = URLDecoder.decode(resource.getURL().getPath(), StandardCharsets.UTF_8);
        int marker = path.lastIndexOf(BUILTIN_MARKER);
        if (marker < 0) {
            return null;
        }
        String remainder = path.substring(marker + BUILTIN_MARKER.length());
        int slash = remainder.lastIndexOf('/');
        if (slash <= 0) {
            return null;
        }
        String fontName = remainder.substring(0, slash);
        return isValidFontName(fontName) ? fontName : null;
    }

    private static Map<String, Object> wrapItem(FontInfo info) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("name", info.name);
        item.put("source", info.source);
        item.put("location", info.location);
        item.put("pbfCount", info.pbfCount);
        item.put("sizeBytes", info.sizeBytes);
        item.put("glyphUrl", "/api/fonts/" + info.name + "/{range}.pbf");
        item.put("sampleUrl", "/api/fonts/" + info.name + "/0-255.pbf");
        return item;
    }

    private static Map<String, Object> limits() {
        Map<String, Object> limits = new LinkedHashMap<>();
        limits.put("maxUploadFileBytes", MAX_UPLOAD_FILE_BYTES);
        limits.put("maxExpandedBytes", MAX_EXPANDED_BYTES);
        limits.put("maxSinglePbfBytes", MAX_SINGLE_PBF_BYTES);
        limits.put("maxZipEntries", MAX_ZIP_ENTRIES);
        return limits;
    }

    public static String formatSize(long bytes) {
        if (bytes < 1024) {
            return bytes + " B";
        }
        if (bytes < 1024 * 1024) {
            return String.format("%.1f KB", bytes / 1024.0);
        }
        return String.format("%.1f MB", bytes / 1024.0 / 1024.0);
    }

    private static final class FontInfo {
        private final String name;
        private final String source;
        private final String location;
        private int pbfCount;
        private long sizeBytes;

        private FontInfo(String name, String source, String location) {
            this.name = name;
            this.source = source;
            this.location = location;
        }
    }

    private static final class UploadStat {
        private final Set<String> fontNames = new LinkedHashSet<>();
        private int pbfCount;
        private int written;
        private int overwritten;
        private int skipped;
        private int ignored;
        private long totalBytes;
    }

    /**
     * 上传内容不符合字体规范时抛出，由 Controller 转成 400 响应。
     */
    public static class FontUploadException extends RuntimeException {
        public FontUploadException(String message) {
            super(message);
        }
    }
}
