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

package org.kitodo.data.database.derived;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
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
 * Builds the search tokens of a process for the column
 * {@code derived_process.tokens}, which has a FULLTEXT index on MariaDB.
 *
 * <p>
 * Token scheme. All text is normalized to NFC, lower-cased and split at every
 * character that is neither a letter nor a digit. The underscore is the only
 * other character that MariaDB's fulltext parser treats as part of a word, and
 * since normal words can never contain it, it is used as a marker. There are
 * five kinds of tokens.
 *
 * <p>
 * Plain words: words of length 3 or more of the process ID, project title,
 * batch titles, task titles, comments, metadata values, metadata keys and their
 * ruleset labels; for project and batch titles also the compound of all their
 * words, for example {@code rarebooks} for the project title "Rare Books".
 * Words that are connected by punctuation instead of whitespace may be one word
 * or several, so they are added both ways, see {@link #splitChunks(String)}:
 * "O'Brien" gives {@code brien} and the joined form {@code obrien}. The same is done for
 * the value words of the metadata pseudowords. Process titles are not treated
 * this way, their parts are found by prefix and suffix.
 *
 * <p>
 * Title parts: every letter/digit group of the process title, marked with a
 * leading underscore, for example {@code _pineseve}, for prefix search with
 * {@code _pin*}.
 *
 * <p>
 * Reversed title parts: the same groups reversed, marked with two underscores,
 * for example {@code __evesenip}, for suffix search with {@code __eves*} (which
 * finds titles ending in "seve").
 *
 * <p>
 * Metadata pseudowords: key or ruleset label, an underscore and a word of the
 * value, for example {@code titledocmain_berlin} and {@code maintitle_berlin}.
 *
 * <p>
 * The token {@value #ALL_ROWS}, which every row has. A fulltext query in boolean
 * mode with only excluded terms finds nothing, so a search with only negated
 * filters requires this token, for example {@code +___ -berlin}. Unlike
 * {@code NOT MATCH(...)}, such a query can use the FULLTEXT index.
 *
 * <p>
 * Limits. MariaDB does not index tokens longer than 84 characters, so longer
 * tokens are truncated to 84 characters (marker included). The whole string is
 * limited to {@link #MAX_BYTES} bytes; if it is longer, the last tokens are left
 * out. Both are recorded as warnings: the row is complete within the limits of
 * the index, and deriving it again would not change it. The token
 * {@value #ALL_ROWS} comes first, then the title tokens, the metadata last.
 *
 * <p>
 * When the token scheme changes, increase
 * {@link org.kitodo.data.database.beans.DerivedProcess#CURRENT_VERSION}, so
 * that existing rows are regenerated.
 *
 * <p>
 * The static methods for single tokens are meant to be used when building
 * search queries, so that queries and stored tokens always agree.
 */
public final class ProcessTokens {
    private static final Logger logger = LogManager.getLogger(ProcessTokens.class);

    /**
     * Minimum length of plain words. Matches MariaDB's default
     * {@code innodb_ft_min_token_size}, which must not be raised.
     */
    public static final int MIN_WORD_LENGTH = 3;

    /**
     * Maximum token length in characters. This is a hard limit of MariaDB's InnoDB
     * fulltext index ({@code innodb_ft_max_token_size} cannot be set higher).
     */
    public static final int MAX_TOKEN_LENGTH = 84;

    /**
     * Maximum length of the token string in bytes (UTF-8). A MEDIUMTEXT column
     * holds up to 16 MiB - 1 bytes, but the whole INSERT or UPDATE statement must
     * fit in MariaDB's default {@code max_allowed_packet} of 16 MiB, so some room
     * is left for the rest of the statement.
     */
    public static final int MAX_BYTES = 16_000_000;

    /**
     * The token that every row has, so that a fulltext query can require it when
     * it only excludes other tokens. It consists of underscores only, which no
     * other token does, and it is as long as the minimum word length, so that
     * MariaDB indexes it.
     */
    public static final String ALL_ROWS = "___";

    static final String TITLE_MARKER = "_";
    static final String REVERSED_TITLE_MARKER = "__";
    static final String KEY_VALUE_SEPARATOR = "_";
    public static final int MAX_JOINED_WORDS = 4;

    private static final Pattern WORD_SEPARATOR = Pattern.compile("[^\\p{L}\\p{N}]+");
    private static final Pattern WHITESPACE = Pattern.compile("[\\s\\p{Z}\\p{Cc}]+");
    private static final Pattern NOT_LETTER_OR_DIGIT = Pattern.compile("[^\\p{L}\\p{N}]");

    private static final String ANY_METADATA_MARKER = "mdWrap";
    private static final Pattern METADATA_SECTIONS_PATTERN = Pattern
            .compile("<mets:dmdSec.*?o(?: (?:xmlns|version)\\S+)*?>(.*?)</kitodo:k", Pattern.DOTALL);
    private static final Pattern METADATA_PATTERN = Pattern.compile("name=\"([^\"]+)\">([^<]*)<", Pattern.DOTALL);
    private static final Pattern RULESET_KEY_PATTERN = Pattern.compile("key id=\"([^\"]+)\"[^>]*>(.*?)</key>",
        Pattern.DOTALL);
    private static final Pattern RULESET_LABEL_PATTERN = Pattern.compile("<label[^>]*>([^<]+)", Pattern.DOTALL);
    private static final Pattern OPTION_PATTERN = Pattern.compile("<option [^>]*>.*?</option>", Pattern.DOTALL);
    private static final Pattern XML_ENTITY_PATTERN = Pattern.compile("&(#x[0-9a-fA-F]+|#[0-9]+|[a-z]+);");

    private static final String PLACE_TITLE = "title";
    private static final String PLACE_TEXT = "text";
    private static final String PLACE_METADATA = "metadata ";
    private static final String THE_WORD_ITSELF = "";

    private static final Map<Path, RulesetLabels> rulesetCache = new ConcurrentHashMap<>();

    private final Integer processId;
    private final Set<String> tokens = new LinkedHashSet<>();
    private final List<String> errors = new ArrayList<>();
    private final List<String> warnings = new ArrayList<>();

    /**
     * Where the truncated tokens of each word come from, so that truncation is
     * reported once per word: for each word, the places, such as
     * {@value #PLACE_TITLE} or {@code metadata TitleDocMain}, and for each place
     * the keys and labels whose pseudowords were truncated. An empty string
     * stands for the word itself.
     */
    private final Map<String, Map<String, Set<String>>> truncationsByWord = new LinkedHashMap<>();
    private Long metaXmlMtime;
    private String joinedTokens;

    /**
     * Creates an empty token collection. Use {@link #of(ProcessTokenSource)} to
     * create the tokens of a process.
     *
     * @param processId
     *            ID of the process, only used in log messages
     */
    ProcessTokens(Integer processId) {
        this.processId = processId;
    }

    /**
     * Creates the search tokens of a process. The meta.xml file and the ruleset are
     * read from disk. If they cannot be read, the tokens are created without
     * metadata.
     *
     * @param source
     *            data of the process
     * @return the tokens
     */
    public static ProcessTokens of(ProcessTokenSource source) {
        ProcessTokens result = new ProcessTokens(source.id());
        result.addTitle(source.title());
        if (Objects.nonNull(source.id())) {
            result.tokens.add(source.id().toString());
        }
        result.addCompound(source.projectTitle());
        for (String batchTitle : source.batchTitles()) {
            result.addCompound(batchTitle);
        }
        for (String taskTitle : source.taskTitles()) {
            result.addWords(taskTitle);
        }
        for (String comment : source.comments()) {
            result.addWords(comment);
        }
        if (Objects.nonNull(source.id())) {
            result.addMetadataFromFile(source.rulesetFile());
        }
        return result;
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
     * Returns the last modification time of a file in milliseconds since the epoch,
     * or {@code null} if the file does not exist or cannot be read. This works the
     * same way on all operating systems.
     *
     * @param path
     *            file to check
     * @return modification time, or {@code null}
     */
    public static Long getModificationTime(Path path) {
        try {
            return Files.getLastModifiedTime(path).toMillis();
        } catch (IOException e) {
            return null;
        }
    }

    /**
     * Normalizes a text and splits it into words. Words shorter than the minimum
     * length are left out.
     *
     * @param text
     *            text to split, may be {@code null}
     * @return the words, lower case
     */
    public static List<String> splitLongWords(String text) {
        List<String> words = new ArrayList<>();
        for (String word : splitWords(text)) {
            if (word.codePointCount(0, word.length()) >= MIN_WORD_LENGTH) {
                words.add(word);
            }
        }
        return words;
    }

    /**
     * Normalizes a text and splits it into words of any length, like
     * {@link #splitLongWords(String)}, but without the minimum length. Used for the values
     * of metadata pseudowords, which are created for words of any length.
     *
     * @param text
     *            text to split, may be {@code null}
     * @return the words, lower case
     */
    public static List<String> splitWords(String text) {
        List<String> words = new ArrayList<>();
        for (String word : WORD_SEPARATOR.split(normalizeText(text))) {
            if (!word.isEmpty()) {
                words.add(word);
            }
        }
        return words;
    }

    /**
     * Normalizes a text and splits it at whitespace into chunks, and each chunk
     * into its words of any length, at everything that is neither a letter nor a
     * digit. "O'Brien" is a chunk with the words {@code o} and {@code brien},
     * "Berlin," a chunk with only the word {@code berlin}. Whitespace is any
     * Unicode space or line separator, such as a non-breaking space, and any
     * control character. Chunks without letters and digits are left out.
     *
     * <p>
     * Whether a chunk is one word or several cannot be told in general, so a
     * chunk of several words is also searchable as one, in its
     * {@linkplain #joinWords(List) joined form}: {@code obrien}.
     *
     * @param text
     *            text to split, may be {@code null}
     * @return the chunks, each a list of at least one word, lower case
     */
    public static List<List<String>> splitChunks(String text) {
        List<List<String>> chunks = new ArrayList<>();
        for (String chunk : WHITESPACE.split(normalizeText(text))) {
            List<String> words = new ArrayList<>();
            for (String word : WORD_SEPARATOR.split(chunk)) {
                if (!word.isEmpty()) {
                    words.add(word);
                }
            }
            if (!words.isEmpty()) {
                chunks.add(words);
            }
        }
        return chunks;
    }

    /**
     * Returns the words of a chunk written together, for example {@code obrien}
     * for "O'Brien" and {@code att} for "AT&amp;T". There is no joined form for a
     * single word, for more than {@value #MAX_JOINED_WORDS} words, such as an
     * internet address, or if it would be longer than a token can be.
     *
     * @param chunkWords
     *            the words of one chunk, as returned by
     *            {@link #splitChunks(String)}
     * @return the joined form, or {@code null} if there is none
     */
    public static String joinWords(List<String> chunkWords) {
        if (chunkWords.size() < 2 || chunkWords.size() > MAX_JOINED_WORDS) {
            return null;
        }
        String joined = String.join("", chunkWords);
        return joined.codePointCount(0, joined.length()) <= MAX_TOKEN_LENGTH ? joined : null;
    }

    /**
     * Normalizes a text and splits it into words of any length, like
     * {@link #splitWords(String)}, and adds the joined form of each chunk that has
     * one, see {@link #joinWords(List)}. "O'Brien, Berlin" gives
     * {@code o}, {@code brien}, {@code obrien} and {@code berlin}. These are the
     * words that a running text, such as a comment or a metadata value, can be
     * found with.
     *
     * @param text
     *            text to split, may be {@code null}
     * @return the words and joined forms, lower case
     */
    public static List<String> splitWordsWithJoinedForms(String text) {
        List<String> words = new ArrayList<>();
        for (List<String> chunkWords : splitChunks(text)) {
            words.addAll(chunkWords);
            String joinedForm = joinWords(chunkWords);
            if (Objects.nonNull(joinedForm)) {
                words.add(joinedForm);
            }
        }
        return words;
    }

    /**
     * Normalizes a metadata key or label: lower case, with everything removed that
     * is neither a letter nor a digit. "Main title" becomes {@code maintitle}.
     *
     * @param key
     *            key or label
     * @return normalized key, may be empty
     */
    public static String normalizeKey(String key) {
        return NOT_LETTER_OR_DIGIT.matcher(normalizeText(key)).replaceAll("");
    }

    /**
     * Returns the token for a prefix search in the process title. The caller
     * appends the wildcard.
     *
     * @param word
     *            normalized word
     * @return the token, for example {@code _pin}
     */
    public static String titlePrefix(String word) {
        return TITLE_MARKER + word;
    }

    /**
     * Returns the token for a suffix search in the process title. The caller
     * appends the wildcard.
     *
     * @param word
     *            normalized word
     * @return the token, for example {@code __eves} for words ending in
     *         {@code seve}
     */
    public static String titleSuffix(String word) {
        return REVERSED_TITLE_MARKER + reverseWord(word);
    }

    /**
     * Returns the pseudoword for a metadata key and a word of its value.
     *
     * @param normalizedKey
     *            key or label, as returned by {@link #normalizeKey(String)}
     * @param word
     *            normalized word of the value
     * @return the pseudoword, for example {@code titledocmain_berlin}
     */
    public static String metadataPseudoword(String normalizedKey, String word) {
        return normalizedKey + KEY_VALUE_SEPARATOR + word;
    }

    /**
     * Truncates a token to the maximum token length.
     *
     * @param token
     *            token to truncate
     * @return the token, at most {@link #MAX_TOKEN_LENGTH} characters long
     */
    public static String truncateToken(String token) {
        if (token.codePointCount(0, token.length()) <= MAX_TOKEN_LENGTH) {
            return token;
        }
        return token.substring(0, token.offsetByCodePoints(0, MAX_TOKEN_LENGTH));
    }

    /**
     * Adds the tokens for a process title: each letter/digit group as prefix token
     * and as reversed suffix token. Groups of any length are added; the minimum
     * length is applied to the search terms.
     */
    void addTitle(String title) {
        for (String group : splitWords(title)) {
            addToken(titlePrefix(group), group, PLACE_TITLE, THE_WORD_ITSELF);
            addToken(titleSuffix(group), group, PLACE_TITLE, THE_WORD_ITSELF);
        }
    }

    /**
     * Adds the plain words of a text, such as a task title or a comment, as
     * search tokens, with the joined forms of words connected by punctuation,
     * for example {@code brien} and {@code obrien} for "O'Brien".
     */
    void addWords(String text) {
        for (String word : splitWordsWithJoinedForms(text)) {
            if (word.codePointCount(0, word.length()) >= MIN_WORD_LENGTH) {
                addToken(word, word, PLACE_TEXT, THE_WORD_ITSELF);
            }
        }
    }

    /**
     * Adds the plain words of a text, such as a project title, as search
     * tokens, and the compound of all its words, for example {@code rarebooks}
     * for "Rare Books".
     */
    void addCompound(String text) {
        addWords(text);
        String compound = String.join("", splitWords(text));
        if (compound.codePointCount(0, compound.length()) >= MIN_WORD_LENGTH) {
            addToken(compound, compound, PLACE_TEXT, THE_WORD_ITSELF);
        }
    }

    /**
     * Adds the tokens for one metadata entry: the plain words of the value, the key
     * and its labels as plain words, and the pseudowords of key and labels with
     * each word of the value. Words connected by punctuation are also added in
     * their joined form, as in {@link #addWords(String)}. Pseudowords are created
     * for value words of any length, so that searches like {@code volume:2} are
     * possible.
     */
    void addMetadata(String key, String value, Collection<String> labels) {
        List<String> keys = new ArrayList<>();
        keys.add(normalizeKey(key));
        keys.addAll(labels);
        keys.removeIf(String::isEmpty);
        String place = PLACE_METADATA + key;
        List<String> valueWords = splitWordsWithJoinedForms(value);
        for (String word : valueWords) {
            if (word.codePointCount(0, word.length()) >= MIN_WORD_LENGTH) {
                addToken(word, word, place, THE_WORD_ITSELF);
            }
        }
        for (String normalizedKey : keys) {
            if (normalizedKey.codePointCount(0, normalizedKey.length()) >= MIN_WORD_LENGTH) {
                addToken(normalizedKey, normalizedKey, place, THE_WORD_ITSELF);
            }
            for (String word : valueWords) {
                addToken(metadataPseudoword(normalizedKey, word), word, place, normalizedKey);
            }
        }
    }

    /**
     * Adds a token, truncated to the maximum token length; truncation is
     * recorded as a warning of the process, once for each word, see
     * {@link #getWarnings()}.
     *
     * @param token
     *            the token
     * @param word
     *            the word of the text that the token was made from, such as the
     *            value word of a pseudoword
     * @param place
     *            where the word comes from, such as {@value #PLACE_TITLE} or
     *            {@code metadata TitleDocMain}
     * @param key
     *            the key or label of a pseudoword, or {@link #THE_WORD_ITSELF}
     */
    private void addToken(String token, String word, String place, String key) {
        String truncated = truncateToken(token);
        if (truncated.length() < token.length()) {
            logger.debug("Search token of process {} is longer than {} characters ({}) and was truncated", processId,
                MAX_TOKEN_LENGTH, token.length());
            truncationsByWord.computeIfAbsent(word, unused -> new LinkedHashMap<>())
                    .computeIfAbsent(place, unused -> new LinkedHashSet<>()).add(key);
        }
        tokens.add(truncated);
    }

    /**
     * Adds the tokens of the metadata in the meta.xml file of the process, with
     * the labels of the keys from the ruleset. Errors reading the files are
     * recorded, not thrown.
     */
    private void addMetadataFromFile(String rulesetFile) {
        Path path = null;
        try {
            path = getMetaXmlPath(processId);
            // read the time stamp before the file, so a concurrent change is
            // detected later
            metaXmlMtime = getModificationTime(path);
            if (Objects.isNull(metaXmlMtime)) {
                // a warning, not an error: the fingerprint check derives the row
                // again when the file appears
                logger.debug("No metadata file for process {}: {}", processId, path);
                warnings.add("no meta.xml file: " + path);
                return;
            }
            String metaXml = Files.readString(path, StandardCharsets.UTF_8);
            if (!metaXml.contains(ANY_METADATA_MARKER)) {
                return;
            }
            RulesetLabels ruleset = getRulesetLabels(rulesetFile);
            if (!ruleset.readable()) {
                errors.add("cannot read ruleset " + rulesetFile + ", so metadata labels are missing");
            }
            Map<String, Collection<String>> labels = ruleset.labels();
            Matcher sections = METADATA_SECTIONS_PATTERN.matcher(metaXml);
            while (sections.find()) {
                Matcher entries = METADATA_PATTERN.matcher(sections.group(1));
                while (entries.find()) {
                    String key = decodeXml(entries.group(1));
                    addMetadata(key, decodeXml(entries.group(2)),
                        labels.getOrDefault(normalizeKey(key), Collections.emptyList()));
                }
            }
        } catch (IOException | RuntimeException e) {
            logger.debug("Cannot read metadata of process {} from {}", processId, path, e);
            errors.add("cannot read meta.xml " + path + ": " + e.getClass().getSimpleName() + " " + e.getMessage());
        }
    }

    /**
     * Returns the tokens as a space-separated string of at most {@link #MAX_BYTES}
     * bytes, starting with the token {@value #ALL_ROWS} that every row has. If the
     * tokens are too long, the last ones are left out and this is recorded as a
     * warning.
     *
     * @return the tokens
     */
    public String getTokens() {
        if (Objects.nonNull(joinedTokens)) {
            return joinedTokens;
        }
        StringBuilder result = new StringBuilder(ALL_ROWS);
        int bytes = ALL_ROWS.length();
        int written = 0;
        for (String token : tokens) {
            int tokenBytes = token.getBytes(StandardCharsets.UTF_8).length + 1;
            if (bytes + tokenBytes > MAX_BYTES) {
                logger.debug("Search tokens of process {} exceed {} bytes; {} of {} tokens were left out", processId,
                    MAX_BYTES, tokens.size() - written, tokens.size());
                warnings.add("search tokens exceed " + MAX_BYTES + " bytes; " + (tokens.size() - written) + " of "
                        + tokens.size() + " tokens were left out");
                break;
            }
            result.append(' ').append(token);
            bytes += tokenBytes;
            written++;
        }
        joinedTokens = result.toString();
        return joinedTokens;
    }

    /**
     * Returns the errors found while creating the tokens, which may go away
     * when the tokens are created again, for example an unreadable meta.xml
     * file or ruleset. If there are any, the tokens are incomplete.
     *
     * @return the errors, may be empty
     */
    public List<String> getErrors() {
        getTokens();
        return Collections.unmodifiableList(errors);
    }

    /**
     * Returns the known limits of the tokens, which creating them again would
     * not change: truncated tokens, tokens left out because of the size limit,
     * or a missing meta.xml file. The tokens are complete within these limits.
     *
     * @return the warnings, may be empty
     */
    public List<String> getWarnings() {
        getTokens();
        List<String> allWarnings = new ArrayList<>(truncationsByWord.size() + warnings.size());
        truncationsByWord.forEach((word, places) -> allWarnings.add(formatTruncationWarning(word, places)));
        allWarnings.addAll(warnings);
        return Collections.unmodifiableList(allWarnings);
    }

    /**
     * Describes the truncated tokens of a word in one line, with the word itself
     * shortened to the maximum token length, for example "search tokens
     * truncated to 84 characters for the word donau…: metadata TitleDocMain with
     * the keys titledocmain, maintitle".
     */
    private static String formatTruncationWarning(String word, Map<String, Set<String>> places) {
        String shownWord = truncateToken(word);
        if (shownWord.length() < word.length()) {
            shownWord += "\u2026";
        }
        List<String> descriptions = new ArrayList<>(places.size());
        places.forEach((place, keys) -> {
            List<String> parts = new ArrayList<>(2);
            if (keys.contains(THE_WORD_ITSELF)) {
                parts.add("as word");
            }
            List<String> pseudowordKeys = keys.stream().filter(key -> !key.equals(THE_WORD_ITSELF)).toList();
            if (!pseudowordKeys.isEmpty()) {
                parts.add((pseudowordKeys.size() == 1 ? "with the key " : "with the keys ")
                        + String.join(", ", pseudowordKeys));
            }
            descriptions.add(place + (parts.isEmpty() || place.equals(PLACE_TITLE) || place.equals(PLACE_TEXT) ? ""
                    : " " + String.join(" and ", parts)));
        });
        return "search tokens truncated to " + MAX_TOKEN_LENGTH + " characters for the word " + shownWord + ": "
                + String.join("; ", descriptions);
    }

    /**
     * Returns the modification time of meta.xml as seen when the tokens were
     * created.
     *
     * @return modification time in milliseconds since the epoch, or {@code null} if
     *         there was no file
     */
    public Long getMetaXmlMtime() {
        return metaXmlMtime;
    }

    /**
     * Returns the tokens as a set, for tests.
     */
    Set<String> getTokenSet() {
        return Collections.unmodifiableSet(tokens);
    }

    /**
     * Returns the text in Unicode normal form NFC and lower case; {@code null}
     * becomes an empty string.
     */
    private static String normalizeText(String text) {
        return Normalizer.normalize(Objects.toString(text, ""), Normalizer.Form.NFC).toLowerCase(Locale.ROOT);
    }

    /**
     * Returns the word with its characters in reverse order, for suffix tokens.
     */
    private static String reverseWord(String word) {
        return new StringBuilder(word).reverse().toString();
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
     * Returns the labels of the ruleset keys, normalized like keys. The result is
     * cached and reloaded when the ruleset file changes.
     */
    private static RulesetLabels getRulesetLabels(String file) {
        if (StringUtils.isBlank(file)) {
            return new RulesetLabels(null, Collections.emptyMap(), true);
        }
        Path path = Paths.get(KitodoConfig.getParameter("directory.rulesets"), file);
        Long mtime = getModificationTime(path);
        RulesetLabels cached = rulesetCache.get(path);
        if (Objects.nonNull(cached) && Objects.equals(cached.mtime(), mtime)) {
            return cached;
        }
        Map<String, Collection<String>> labels = new ConcurrentHashMap<>();
        boolean readable = true;
        try {
            String ruleset = Files.readString(path, StandardCharsets.UTF_8);
            Matcher keys = RULESET_KEY_PATTERN.matcher(ruleset);
            while (keys.find()) {
                String content = OPTION_PATTERN.matcher(keys.group(2)).replaceAll("");
                Matcher labelMatcher = RULESET_LABEL_PATTERN.matcher(content);
                Set<String> keyLabels = new HashSet<>();
                while (labelMatcher.find()) {
                    String label = normalizeKey(decodeXml(labelMatcher.group(1)));
                    if (!label.isEmpty()) {
                        keyLabels.add(label);
                    }
                }
                labels.put(normalizeKey(decodeXml(keys.group(1))), keyLabels);
            }
        } catch (IOException | RuntimeException e) {
            logger.debug("Cannot read ruleset {}", path, e);
            readable = false;
        }
        RulesetLabels result = new RulesetLabels(mtime, labels, readable);
        rulesetCache.put(path, result);
        return result;
    }
}
