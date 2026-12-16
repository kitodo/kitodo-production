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
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/**
 * Builds the search tokens of a process for the column
 * {@code derivation_process.tokens}, which has a FULLTEXT index on MariaDB.
 * All text is normalized to NFC, lower-cased and split at every character
 * that is neither a letter nor a digit. The underscore, which MariaDB treats
 * as part of a word and which normal words never contain, is used as a
 * marker. There are five kinds of tokens.
 *
 * <p>
 * Plain words of length 3 or more: of the process ID, project title, batch
 * titles, task titles, comments, metadata values, metadata keys and their
 * ruleset labels. Project and batch titles also give the compound of all
 * their words ({@code rarebooks} for "Rare Books"). Words connected by
 * punctuation are also added joined ({@code brien} and {@code obrien} for
 * "O'Brien"), see {@link #splitChunks(String)}.
 *
 * <p>
 * Title parts: every letter/digit group of the process title with a leading
 * underscore ({@code _pineseve}), for prefix search with {@code _pin*}.
 *
 * <p>
 * Reversed title parts: the same groups reversed, with two underscores
 * ({@code __evesenip}), for suffix search with {@code __eves*}.
 *
 * <p>
 * Metadata pseudowords: key or ruleset label, an underscore and a word of the
 * value ({@code titledocmain_berlin}).
 *
 * <p>
 * A token of underscores only, see {@link #getAllRowsToken()}, which every row
 * has, so that a search with only negated filters can use the index:
 * {@code +___ -berlin}.
 *
 * <p>
 * Tokens longer than {@value #MAX_TOKEN_LENGTH} characters are truncated, and
 * the last tokens are left out if the string exceeds {@link #MAX_BYTES} bytes;
 * both are recorded as warnings. When the token scheme changes, increase
 * {@link ProcessIndexDerivation#CURRENT_VERSION}, so that existing rows are
 * regenerated. Search queries are built with the static methods, so that
 * queries and stored tokens always agree.
 */
public final class ProcessTokens {
    private static final Logger logger = LogManager.getLogger(ProcessTokens.class);

    /**
     * Default minimum length of plain words, which is MariaDB's default
     * {@code innodb_ft_min_token_size}.
     */
    public static final int DEFAULT_MIN_WORD_LENGTH = 3;

    /**
     * Largest minimum length of plain words that can be set, which is the
     * largest value of MariaDB's {@code innodb_ft_min_token_size}.
     */
    public static final int MAX_MIN_WORD_LENGTH = 16;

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
     * Shortest form of the token that every row has, see
     * {@link #getAllRowsToken()}.
     */
    private static final String SHORTEST_ALL_ROWS_TOKEN = "___";

    static final String TITLE_MARKER = "_";
    static final String REVERSED_TITLE_MARKER = "__";
    static final String KEY_VALUE_SEPARATOR = "_";
    public static final int MAX_JOINED_WORDS = 4;

    /*
     * Word characters are letters, numbers and unicode combining marks. 
     */
    private static final Pattern WORD_SEPARATOR = Pattern.compile("[^\\p{L}\\p{M}\\p{N}]+");
    private static final Pattern WHITESPACE = Pattern.compile("[\\s\\p{Z}\\p{Cc}]+");
    private static final Pattern NOT_WORD_CHARACTER = Pattern.compile("[^\\p{L}\\p{M}\\p{N}]");

    private static final String PLACE_TITLE = "title";
    private static final String PLACE_TEXT = "text";
    private static final String PLACE_METADATA = "metadata ";
    private static final String THE_WORD_ITSELF = "";

    private static volatile int minWordLength = DEFAULT_MIN_WORD_LENGTH;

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
     * read from disk. If the process has no meta.xml file, or if the files
     * cannot be read, the tokens are created without metadata.
     *
     * @param source
     *            data of the process
     * @return the tokens
     * @throws UncheckedIOException
     *             if it cannot be determined whether the process has a meta.xml
     *             file, for example because the data directory is not available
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
     * Normalizes a text and splits it into words. Words shorter than the minimum
     * length are left out.
     *
     * @param text
     *            text to split, may be {@code null}
     * @return the words, lower case
     */
    public static List<String> splitLongWords(String text) {
        return splitWords(text).stream().filter(ProcessTokens::hasMinWordLength).toList();
    }

    /**
     * Returns the minimum length of plain words. Shorter words are neither
     * stored as tokens nor searched for.
     *
     * @return the minimum length in characters
     */
    public static int getMinWordLength() {
        return minWordLength;
    }

    /**
     * Sets the minimum length of plain words. It must be the value of the
     * setting {@code innodb_ft_min_token_size} of the database, which leaves
     * shorter tokens out of the fulltext index. Tokens stored before keep the
     * length they were created with, so the tokens of all processes must be
     * derived again after a change.
     *
     * @param length
     *            the minimum length in characters, from 0 to
     *            {@value #MAX_MIN_WORD_LENGTH}
     * @throws IllegalArgumentException
     *             if the length is out of range
     */
    public static void setMinWordLength(int length) {
        if (length < 0 || length > MAX_MIN_WORD_LENGTH) {
            throw new IllegalArgumentException(
                    "minimum word length must be between 0 and " + MAX_MIN_WORD_LENGTH + ": " + length);
        }
        minWordLength = length;
    }

    /**
     * Returns the token that every row has, so that a fulltext query can require
     * it when it only excludes other tokens. It consists of underscores only,
     * which no other token does, and it is at least as long as the minimum word
     * length, so that the database indexes it.
     *
     * @return the token, {@code ___} with the default minimum word length
     */
    public static String getAllRowsToken() {
        int length = Math.max(SHORTEST_ALL_ROWS_TOKEN.length(), minWordLength);
        return "_".repeat(length);
    }

    /**
     * Returns whether a word is long enough to be a plain word.
     *
     * @param word
     *            normalized word
     * @return whether it has at least the minimum word length, see
     *         {@link #getMinWordLength()}
     */
    public static boolean hasMinWordLength(String word) {
        return word.codePointCount(0, word.length()) >= minWordLength;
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
        return splitChunks(text).stream().flatMap(List::stream).toList();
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
        return NOT_WORD_CHARACTER.matcher(normalizeText(key)).replaceAll("");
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
            if (hasMinWordLength(word)) {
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
        if (hasMinWordLength(compound)) {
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
            if (hasMinWordLength(word)) {
                addToken(word, word, place, THE_WORD_ITSELF);
            }
        }
        for (String normalizedKey : keys) {
            if (hasMinWordLength(normalizedKey)) {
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
     * the labels of the keys from the ruleset. Errors reading the content of
     * the files are recorded, not thrown.
     *
     * @throws UncheckedIOException
     *             if it cannot be determined whether there is a meta.xml file.
     *             Tokens without metadata would then replace those of a process
     *             that has metadata.
     */
    private void addMetadataFromFile(String rulesetFile) {
        Path path;
        try {
            path = ProcessMetadata.getMetaXmlPath(processId);
        } catch (RuntimeException e) {
            // not a temporary problem, for example the data directory is not configured
            logger.debug("Cannot locate metadata file of process {}", processId, e);
            errors.add("cannot read meta.xml: " + e.getClass().getSimpleName() + " " + e.getMessage());
            return;
        }
        try {
            // read the time stamp before the file, so a concurrent change is
            // detected later
            metaXmlMtime = ProcessMetadata.getMetaXmlModificationTime(processId);
        } catch (IOException e) {
            logger.debug("Cannot access metadata file of process {}: {}", processId, e.toString());
            throw new UncheckedIOException("cannot access meta.xml " + path + ": " + e.getClass().getSimpleName() + " "
                    + e.getMessage(), e);
        }
        if (Objects.isNull(metaXmlMtime)) {
            // a warning, not an error: the check for changed files derives the row
            // again when the file appears
            logger.debug("No metadata file for process {}: {}", processId, path);
            warnings.add("no meta.xml file: " + path);
            return;
        }
        try {
            String metaXml = ProcessMetadata.readTextTolerantOfInvalidEncoding(path, "meta.xml", warnings);
            if (!ProcessMetadata.containsMetadata(metaXml)) {
                return;
            }
            RulesetLabels ruleset = ProcessMetadata.getRulesetLabels(rulesetFile);
            warnings.addAll(ruleset.warnings());
            if (!ruleset.readable()) {
                errors.add("cannot read ruleset " + rulesetFile + ", so metadata labels are missing");
            }
            Map<String, Collection<String>> labels = ruleset.labels();
            for (Map.Entry<String, String> entry : ProcessMetadata.parseMetadataEntries(metaXml)) {
                addMetadata(entry.getKey(), entry.getValue(),
                    labels.getOrDefault(normalizeKey(entry.getKey()), Collections.emptyList()));
            }
        } catch (IOException | RuntimeException e) {
            logger.debug("Cannot read metadata of process {} from {}", processId, path, e);
            errors.add("cannot read meta.xml " + path + ": " + e.getClass().getSimpleName() + " " + e.getMessage());
        }
    }

    /**
     * Returns the tokens as a space-separated string of at most {@link #MAX_BYTES}
     * bytes, starting with the token that every row has. If the
     * tokens are too long, the last ones are left out and this is recorded as a
     * warning.
     *
     * @return the tokens
     */
    public String getTokens() {
        if (Objects.nonNull(joinedTokens)) {
            return joinedTokens;
        }
        String allRowsToken = getAllRowsToken();
        StringBuilder result = new StringBuilder(allRowsToken);
        int bytes = allRowsToken.length();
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
}
