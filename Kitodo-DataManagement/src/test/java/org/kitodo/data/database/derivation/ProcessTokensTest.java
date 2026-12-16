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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;

public class ProcessTokensTest {

    @Test
    public void shouldCreatePrefixAndReversedTokensForTitleGroups() {
        ProcessTokens tokens = new ProcessTokens(1);
        tokens.addTitle("PineSeve_313539383");
        assertEquals(Set.of("_pineseve", "__evesenip", "_313539383", "__383935313"), tokens.getTokenSet());
    }

    @Test
    public void shouldBuildSearchTokensMatchingStoredTitleTokens() {
        // "pin*" finds the start of a group, "eves*" on the reversed group finds the
        // end "seve"
        assertEquals("_pin", ProcessTokens.titlePrefix("pin"));
        assertEquals("__eves", ProcessTokens.titleSuffix("seve"));
        assertTrue("_pineseve".startsWith(ProcessTokens.titlePrefix("pin")));
        assertTrue("__evesenip".startsWith(ProcessTokens.titleSuffix("seve")));
    }

    @Test
    public void shouldSplitAtEveryCharacterThatIsNeitherLetterNorDigit() {
        assertEquals(
            List.of("berlin", "dresden", "tab", "separated", "müller", "lüdenscheid", "zitat", "und", "halb", "urn",
                "nbn", "bsz", "qucosa", "12345"),
            ProcessTokens.splitLongWords("Berlin\nDresden Tab\tseparated Müller–Lüdenscheid „Zitat“ und ‚halb‘ "
                    + "urn:nbn:de:bsz:14-qucosa-12345"));
    }

    @Test
    public void shouldKeepCombiningMarksInsideWords() {
        // Devanagari vowel signs and virama, Thai upper vowels, Arabic and Hebrew vowel points
        assertEquals(List.of("विश्वविद्यालय", "किताब", "หนังสือ", "كِتَاب", "סֵפֶר"),
            ProcessTokens.splitLongWords("विश्वविद्यालय किताब หนังสือ كِتَاب סֵפֶר"));
        // a mark without a precomposed letter stays, one with a precomposed letter is composed
        assertEquals(List.of("x\u0304yz", "m\u00FCller"), ProcessTokens.splitLongWords("x\u0304yz Mu\u0308ller"));
        assertEquals("किताब", ProcessTokens.normalizeKey("कि-ताब"));
    }

    @Test
    public void shouldApplyTheConfiguredMinimumWordLength() {
        assertEquals("___", ProcessTokens.getAllRowsToken());
        ProcessTokens.setMinWordLength(4);
        try {
            assertEquals(List.of("atlas"), ProcessTokens.splitLongWords("Map Atlas"));
            ProcessTokens tokens = new ProcessTokens(1);
            tokens.addWords("Map Atlas");
            assertEquals(Set.of("atlas"), tokens.getTokenSet());
            // the token of all rows must be long enough to be indexed
            assertEquals("____", ProcessTokens.getAllRowsToken());
            assertEquals("____ atlas", tokens.getTokens());

            ProcessTokens.setMinWordLength(2);
            assertEquals(List.of("ab", "map"), ProcessTokens.splitLongWords("a ab Map"));
            assertEquals("___", ProcessTokens.getAllRowsToken());
            assertThrows(IllegalArgumentException.class, () -> ProcessTokens.setMinWordLength(17));
            assertThrows(IllegalArgumentException.class, () -> ProcessTokens.setMinWordLength(-1));
        } finally {
            ProcessTokens.setMinWordLength(ProcessTokens.DEFAULT_MIN_WORD_LENGTH);
        }
    }

    @Test
    public void shouldSplitChunksAtWhitespaceOnly() {
        // line break, tab, non-breaking space and line separator end a chunk, punctuation does not
        List<List<String>> chunks = ProcessTokens
                .splitChunks("Berlin\nDresden\tO'Brien\u00A0AT&T\u2028(Leipzig), -- Müller–Lüdenscheid");
        assertEquals(List.of(List.of("berlin"), List.of("dresden"), List.of("o", "brien"), List.of("at", "t"),
            List.of("leipzig"), List.of("müller", "lüdenscheid")), chunks);
    }

    @Test
    public void shouldJoinWordsConnectedByPunctuation() {
        assertEquals("obrien", ProcessTokens.joinWords(List.of("o", "brien")));
        assertNull(ProcessTokens.joinWords(List.of("berlin")), "a single word has no joined form");
        assertEquals("abcd", ProcessTokens.joinWords(List.of("a", "b", "c", "d")));
        assertNull(ProcessTokens.joinWords(List.of("http", "example", "org", "a", "b")),
            "long chains of words must not be joined");
        assertNull(ProcessTokens.joinWords(List.of("a".repeat(50), "b".repeat(35))),
            "a joined form longer than a token must be left out");
    }

    @Test
    public void shouldAddJoinedFormsOfTextAsTokens() {
        ProcessTokens tokens = new ProcessTokens(1);
        tokens.addWords("AT&T and O'Brien in Berlin;Leipzig");
        assertEquals(Set.of("att", "and", "brien", "obrien", "berlin", "leipzig", "berlinleipzig"),
            tokens.getTokenSet());
    }

    @Test
    public void shouldAddJoinedFormsOfMetadataValuesAsPseudowords() {
        ProcessTokens tokens = new ProcessTokens(1);
        tokens.addMetadata("Publisher", "AT&T", List.of());
        assertEquals(Set.of("att", "publisher", "publisher_at", "publisher_t", "publisher_att"),
            tokens.getTokenSet());
    }

    @Test
    public void shouldDropWordsShorterThanThreeCharacters() {
        assertEquals(List.of("abc", "東京大学"), ProcessTokens.splitLongWords("a ab abc 中文 東京大学"));
    }

    @Test
    public void shouldNormalizeToComposedCharacters() {
        // "u" followed by a combining diaeresis must give the same word as "ü"
        assertEquals(List.of("müller"), ProcessTokens.splitLongWords("Müller"));
    }

    @Test
    public void shouldAddCompoundOfProjectOrBatchTitle() {
        ProcessTokens tokens = new ProcessTokens(1);
        tokens.addCompound("Rare Books");
        assertEquals(Set.of("rare", "books", "rarebooks"), tokens.getTokenSet());
    }

    @Test
    public void shouldCreateMetadataWordsKeysAndPseudowords() {
        ProcessTokens tokens = new ProcessTokens(1);
        tokens.addMetadata("TitleDocMain", "Berlin, Charlottenburg", List.of("maintitle", "hauptsachtitel"));
        assertEquals(Set.of("berlin", "charlottenburg", "titledocmain", "titledocmain_berlin",
            "titledocmain_charlottenburg", "maintitle", "maintitle_berlin", "maintitle_charlottenburg",
            "hauptsachtitel", "hauptsachtitel_berlin", "hauptsachtitel_charlottenburg"), tokens.getTokenSet());
    }

    @Test
    public void shouldCreatePseudowordsForShortValues() {
        ProcessTokens tokens = new ProcessTokens(1);
        tokens.addMetadata("Volume", "2", Collections.emptyList());
        assertEquals(Set.of("volume", "volume_2"), tokens.getTokenSet());
    }

    @Test
    public void shouldNormalizeKeys() {
        assertEquals("maintitle", ProcessTokens.normalizeKey("Main title"));
        assertEquals("titledocmain_berlin",
            ProcessTokens.metadataPseudoword(ProcessTokens.normalizeKey("TitleDocMain"), "berlin"));
    }

    @Test
    public void shouldTruncateLongTokensTo84Characters() {
        String longWord = "a".repeat(100);
        ProcessTokens tokens = new ProcessTokens(1);
        tokens.addWords(longWord);
        String stored = tokens.getTokenSet().iterator().next();
        assertEquals(ProcessTokens.MAX_TOKEN_LENGTH, stored.length());
        assertEquals(stored, ProcessTokens.truncateToken(longWord));
    }

    @Test
    public void shouldNotSplitSurrogatePairsWhenTruncating() {
        // U+1D400 MATHEMATICAL BOLD CAPITAL A is a letter outside the BMP
        String word = "𝐀".repeat(90);
        String truncated = ProcessTokens.truncateToken(word);
        assertEquals(ProcessTokens.MAX_TOKEN_LENGTH, truncated.codePointCount(0, truncated.length()));
        assertFalse(Character.isHighSurrogate(truncated.charAt(truncated.length() - 1)));
    }

    @Test
    public void shouldLimitTokensToMaxBytes() {
        ProcessTokens tokens = new ProcessTokens(1);
        tokens.addTitle("Important_Title");
        addLongWordsBeyondMaxBytes(tokens);
        String result = tokens.getTokens();
        assertTrue(result.getBytes(StandardCharsets.UTF_8).length <= ProcessTokens.MAX_BYTES);
        assertTrue(result.startsWith("___ _important __tnatropmi _title __eltit "));
        assertFalse(result.endsWith(" "));
    }

    @Test
    public void shouldJoinTokensWithSpaces() {
        ProcessTokens tokens = new ProcessTokens(1);
        tokens.addWords("one two three");
        assertEquals("___ one two three", tokens.getTokens());
    }

    @Test
    public void shouldHaveNoProblemsForNormalTokens() {
        ProcessTokens tokens = new ProcessTokens(1);
        tokens.addTitle("PineSeve_313539383");
        tokens.addWords("Berlin Dresden");
        assertTrue(tokens.getErrors().isEmpty());
        assertTrue(tokens.getWarnings().isEmpty());
    }

    @Test
    public void shouldRecordTruncatedTokensAsWarning() {
        ProcessTokens tokens = new ProcessTokens(1);
        tokens.addWords("a".repeat(100));
        assertTrue(tokens.getErrors().isEmpty());
        assertEquals(List.of("search tokens truncated to 84 characters for the word " + "a".repeat(84) + "\u2026: text"),
            tokens.getWarnings());
    }

    @Test
    public void shouldRecordTruncationOnceForEachWordWithItsKeys() {
        ProcessTokens tokens = new ProcessTokens(1);
        String longWord = "b".repeat(90);
        // the plain word and the pseudowords of the key and both labels, twice
        tokens.addMetadata("TitleDocMain", "short " + longWord, List.of("maintitle", "haupttitel"));
        tokens.addMetadata("TitleDocMain", longWord, List.of("maintitle", "haupttitel"));
        assertEquals(List.of("search tokens truncated to 84 characters for the word " + "b".repeat(84)
                + "\u2026: metadata TitleDocMain as word and with the keys titledocmain, maintitle, haupttitel"),
            tokens.getWarnings());
    }

    @Test
    public void shouldNameOnlyTheKeysWhosePseudowordsAreTooLong() {
        ProcessTokens tokens = new ProcessTokens(1);
        // fits as a word and as "maintitle_" pseudoword (84 characters), but not with the longer keys
        String word = "c".repeat(74);
        tokens.addMetadata("TitleDocMain", word, List.of("maintitle", "haupttitel"));
        tokens.addMetadata("PlaceOfPublication", word, List.of());
        assertEquals(List.of("search tokens truncated to 84 characters for the word " + word
                + ": metadata TitleDocMain with the keys titledocmain, haupttitel; metadata PlaceOfPublication with the key placeofpublication"),
            tokens.getWarnings());
    }

    @Test
    public void shouldRecordExceededSizeAsWarningOnce() {
        ProcessTokens tokens = new ProcessTokens(1);
        addLongWordsBeyondMaxBytes(tokens);
        tokens.getTokens();
        tokens.getTokens();
        assertTrue(tokens.getErrors().isEmpty());
        assertEquals(1, tokens.getWarnings().size());
        assertTrue(tokens.getWarnings().get(0).startsWith("search tokens exceed " + ProcessTokens.MAX_BYTES + " bytes"));
    }

    /**
     * Adds distinct words of 80 characters until their total length exceeds
     * {@link ProcessTokens#MAX_BYTES}.
     */
    private static void addLongWordsBeyondMaxBytes(ProcessTokens tokens) {
        String padding = "w".repeat(70);
        for (int i = 0; i <= ProcessTokens.MAX_BYTES / 80; i++) {
            tokens.addWords(padding + String.format("%010d", i));
        }
    }
}
