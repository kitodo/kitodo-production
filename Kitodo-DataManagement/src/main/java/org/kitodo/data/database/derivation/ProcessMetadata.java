/*
 * (c) Kitodo. Key to digital objects e. V. <contact@kitodo.org>
 *
 * This file is part of the Kitodo project.
 *
 * It is licensed under GNU General Public License version 3 or later.
 *
 * For the full copyright and license information, please read the
 * GPL3-License.txt file that was distributed with this source code.
 */

package org.kitodo.data.database.derivation;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.apache.commons.lang3.StringUtils;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.kitodo.config.KitodoConfig;

/**
 * Loads the metadata of a process for the derivation of its search data: the
 * metadata entries from the meta.xml file of the process, and the labels of
 * the metadata keys from its ruleset file. The files are not read with an XML
 * parser, but searched with regular expressions, which is much faster and
 * sufficient to get the keys, values and labels.
 */
public final class ProcessMetadata {
    private static final Logger logger = LogManager.getLogger(ProcessMetadata.class);

    private static final String ANY_METADATA_MARKER = "mdWrap";
    private static final Pattern METADATA_SECTIONS_PATTERN = Pattern
            .compile("<mets:dmdSec.*?o(?: (?:xmlns|version)\\S+)*?>(.*?)</kitodo:k", Pattern.DOTALL);
    private static final Pattern METADATA_PATTERN = Pattern.compile("name=\"([^\"]+)\">([^<]*)<", Pattern.DOTALL);
    private static final Pattern RULESET_KEY_PATTERN = Pattern.compile("key id=\"([^\"]+)\"[^>]*>(.*?)</key>",
        Pattern.DOTALL);
    private static final Pattern RULESET_LABEL_PATTERN = Pattern.compile("<label[^>]*>([^<]+)", Pattern.DOTALL);
    private static final Pattern OPTION_PATTERN = Pattern.compile("<option [^>]*>.*?</option>", Pattern.DOTALL);
    private static final Pattern XML_ENTITY_PATTERN = Pattern.compile("&(#x[0-9a-fA-F]+|#[0-9]+|[a-z]+);");

    private static final Map<Path, RulesetLabels> rulesetCache = new ConcurrentHashMap<>();

    private ProcessMetadata() {
    }

    /**
     * Returns the path of the meta.xml file of a process.
     *
     * @param processId
     *            ID of the process
     * @return path of the meta.xml file
     */
    public static Path getMetaXmlPath(Integer processId) {
        return Paths.get(KitodoConfig.getKitodoDataDirectory(), processId.toString(), "meta.xml");
    }

    /**
     * Returns the last modification time of the meta.xml file of a process in
     * milliseconds since the epoch, or {@code null} if the process has no
     * meta.xml file. A file that cannot be accessed is not a missing file, see
     * {@link #getModificationTimeOfFileInDirectory(Path, Path)}.
     *
     * @param processId
     *            ID of the process
     * @return modification time, or {@code null} if there is no file
     * @throws IOException
     *             if it cannot be determined whether the file exists
     */
    public static Long getMetaXmlModificationTime(Integer processId) throws IOException {
        return getModificationTimeOfFileInDirectory(getMetaXmlPath(processId),
            Paths.get(KitodoConfig.getKitodoDataDirectory()));
    }

    /**
     * Returns the last modification time of a file in milliseconds since the
     * epoch, or {@code null} if the file does not exist. The file is only
     * considered missing if the base directory it belongs to exists and can be
     * read. Otherwise the directory itself is not available, for example
     * because a network drive is not mounted, and nothing can be said about the
     * file.
     *
     * @param file
     *            file to check
     * @param baseDirectory
     *            directory that the file is in, directly or in a subdirectory
     * @return modification time, or {@code null} if there is no file
     * @throws IOException
     *             if the file or the base directory cannot be accessed
     */
    static Long getModificationTimeOfFileInDirectory(Path file, Path baseDirectory) throws IOException {
        try {
            return Files.getLastModifiedTime(file).toMillis();
        } catch (NoSuchFileException e) {
            if (!Files.isDirectory(baseDirectory) || !Files.isReadable(baseDirectory)) {
                throw new IOException("directory does not exist or cannot be read: " + baseDirectory, e);
            }
            return null;
        }
    }

    /**
     * Reads the content of a meta.xml file, see
     * {@link #readTextTolerantOfInvalidUtf8(Path, String, Collection)}.
     *
     * @param path
     *            path of the meta.xml file
     * @param warnings
     *            collection that a warning is added to if the file is not
     *            valid UTF-8
     * @return the content of the file
     * @throws IOException
     *             if the file cannot be read
     */
    static String readMetaXmlContent(Path path, Collection<String> warnings) throws IOException {
        return readTextTolerantOfInvalidUtf8(path, "meta.xml", warnings);
    }

    /**
     * Reads a text file as UTF-8. If the file is not valid UTF-8, for example
     * because it was saved in another encoding, this is recorded as a warning
     * and the invalid bytes are replaced by the replacement character, so that
     * the rest of the text can still be used.
     *
     * @param path
     *            path of the file
     * @param description
     *            what the file is, for the warning
     * @param warnings
     *            collection that a warning is added to if the file is not
     *            valid UTF-8
     * @return the content of the file
     * @throws IOException
     *             if the file cannot be read
     */
    static String readTextTolerantOfInvalidUtf8(Path path, String description, Collection<String> warnings)
            throws IOException {
        byte[] bytes = Files.readAllBytes(path);
        try {
            return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException e) {
            logger.debug("File is not valid UTF-8, invalid bytes are replaced: {}", path);
            warnings.add(description + " is not valid UTF-8, invalid characters were replaced: " + path);
            return new String(bytes, StandardCharsets.UTF_8);
        }
    }

    /**
     * Returns whether the content of a meta.xml file can have metadata entries.
     * This is a quick check that spares parsing files without metadata.
     *
     * @param metaXml
     *            content of the meta.xml file
     * @return whether there can be metadata entries
     */
    static boolean containsMetadata(String metaXml) {
        return metaXml.contains(ANY_METADATA_MARKER);
    }

    /**
     * Returns the metadata entries in the content of a meta.xml file, with XML
     * entities decoded.
     *
     * @param metaXml
     *            content of the meta.xml file
     * @return the metadata entries, with the metadata key as key, in the order
     *         of the file
     */
    static List<Map.Entry<String, String>> parseMetadataEntries(String metaXml) {
        List<Map.Entry<String, String>> metadataEntries = new ArrayList<>();
        Matcher sections = METADATA_SECTIONS_PATTERN.matcher(metaXml);
        while (sections.find()) {
            Matcher entries = METADATA_PATTERN.matcher(sections.group(1));
            while (entries.find()) {
                metadataEntries.add(Map.entry(decodeXml(entries.group(1)), decodeXml(entries.group(2))));
            }
        }
        return metadataEntries;
    }

    /**
     * Decodes the five predefined XML entities and numeric character references.
     */
    static String decodeXml(String text) {
        if (!text.contains("&")) {
            return text;
        }
        Matcher matcher = XML_ENTITY_PATTERN.matcher(text);
        StringBuilder result = new StringBuilder();
        while (matcher.find()) {
            String entity = matcher.group(1);
            String replacement = switch (entity) {
                case "amp" -> "&";
                case "lt" -> "<";
                case "gt" -> ">";
                case "quot" -> "\"";
                case "apos" -> "'";
                default -> decodeNumericReference(entity, matcher.group());
            };
            matcher.appendReplacement(result, Matcher.quoteReplacement(replacement));
        }
        matcher.appendTail(result);
        return result.toString();
    }

    /**
     * Decodes a numeric character reference such as {@code #228} or
     * {@code #xE4}; returns the original text if it is not a valid one.
     */
    private static String decodeNumericReference(String entity, String original) {
        try {
            if (entity.startsWith("#x")) {
                return Character.toString(Integer.parseInt(entity.substring(2), 16));
            } else if (entity.startsWith("#")) {
                return Character.toString(Integer.parseInt(entity.substring(1)));
            }
        } catch (IllegalArgumentException e) {
            // not a valid code point, keep as is
        }
        return original;
    }



    /**
     * Returns the last modification time of a file in milliseconds since the epoch,
     * or {@code null} if the file does not exist or cannot be read. This works the
     * same way on all operating systems.
     *
     * @param path
     *            file to check
     * @return modification time, or {@code null}
     */
    private static Long getModificationTime(Path path) {
        try {
            return Files.getLastModifiedTime(path).toMillis();
        } catch (IOException e) {
            return null;
        }
    }

    /**
     * Returns the labels of the ruleset keys, normalized like keys. The result is
     * cached and reloaded when the ruleset file changes.
     */
    static RulesetLabels getRulesetLabels(String file) {
        if (StringUtils.isBlank(file)) {
            return new RulesetLabels(null, Map.of(), true, List.of());
        }
        Path path = Paths.get(KitodoConfig.getParameter("directory.rulesets"), file);
        Long mtime = getModificationTime(path);
        RulesetLabels cached = rulesetCache.get(path);
        if (Objects.nonNull(cached) && Objects.equals(cached.mtime(), mtime)) {
            return cached;
        }
        Map<String, Collection<String>> labels = new ConcurrentHashMap<>();
        List<String> warnings = new ArrayList<>();
        boolean readable = true;
        try {
            String ruleset = readTextTolerantOfInvalidUtf8(path, "ruleset", warnings);
            Matcher keys = RULESET_KEY_PATTERN.matcher(ruleset);
            while (keys.find()) {
                String content = OPTION_PATTERN.matcher(keys.group(2)).replaceAll("");
                Matcher labelMatcher = RULESET_LABEL_PATTERN.matcher(content);
                Set<String> keyLabels = new HashSet<>();
                while (labelMatcher.find()) {
                    String label = ProcessTokens.normalizeKey(decodeXml(labelMatcher.group(1)));
                    if (!label.isEmpty()) {
                        keyLabels.add(label);
                    }
                }
                labels.put(ProcessTokens.normalizeKey(decodeXml(keys.group(1))), keyLabels);
            }
        } catch (IOException | RuntimeException e) {
            logger.debug("Cannot read ruleset {}", path, e);
            readable = false;
        }
        RulesetLabels result = new RulesetLabels(mtime, labels, readable, List.copyOf(warnings));
        rulesetCache.put(path, result);
        return result;
    }
}
