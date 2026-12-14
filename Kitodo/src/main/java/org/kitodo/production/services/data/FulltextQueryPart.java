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

package org.kitodo.production.services.data;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.stream.Collectors;

import org.kitodo.data.database.derived.ProcessTokens;

/**
 * A portion of the filter entered by the user that is resolved through the
 * fulltext column {@code derived_process.tokens}. The search words are
 * normalized in the same way as the stored tokens, see {@link ProcessTokens}.
 *
 * <p>
 * Free search: each word must be a word of the process, or the beginning or end
 * of a part of the process title.
 *
 * <p>
 * Title search ({@code process:} or {@code prozess:}): each word must be the
 * beginning or end of a part of the process title.
 *
 * <p>
 * Metadata search ({@code key:value}): each word of the value must occur in the
 * metadata with that key, or with a ruleset label of that key. Without a value,
 * the process must have metadata with that key.
 *
 * <p>
 * All words of one part must match. If the part is negated, none of the
 * processes found by it is a hit. How several parts are combined is described
 * at {@link BeanQuery#applyFulltextRestriction(String)}.
 */
class FulltextQueryPart implements UserSpecifiedFilter {

    private final FilterField filterField;
    private final String key;
    private final List<String> words;
    private final boolean operand;

    /**
     * Creates a free search or title search part.
     *
     * @param filterField
     *            {@link FilterField#SEARCH} or {@link FilterField#PROCESS_TITLE}
     * @param values
     *            search words entered by the user
     * @param operand
     *            whether the search must match, {@code false} if negated
     */
    FulltextQueryPart(FilterField filterField, String values, boolean operand) {
        this.filterField = filterField;
        this.key = null;
        this.words = ProcessTokens.splitLongWords(values);
        this.operand = operand;
    }

    /**
     * Creates a metadata search part.
     *
     * @param key
     *            metadata key or ruleset label entered by the user
     * @param filterField
     *            {@link FilterField#SEARCH}
     * @param values
     *            search words entered by the user
     * @param operand
     *            whether the search must match, {@code false} if negated
     */
    FulltextQueryPart(String key, FilterField filterField, String values, boolean operand) {
        this.filterField = filterField;
        this.key = ProcessTokens.normalizeKey(key);
        this.words = ProcessTokens.splitWords(values);
        this.operand = operand;
    }

    @Override
    public FilterField getFilterField() {
        return filterField;
    }

    /**
     * Returns whether the part is negated, so that the processes found by it are
     * excluded.
     *
     * @return whether the part is negated
     */
    boolean isNegated() {
        return !operand;
    }

    /**
     * Returns the group of alternatives this part belongs to. Positive parts for
     * the same field, or for the same metadata key, are alternatives: one of them
     * must match. Free search parts and negated parts belong to no group, each
     * of them must match on its own.
     *
     * @return the group, or {@code null} if the part must match on its own
     */
    String getAlternativesGroup() {
        if (!operand) {
            return null;
        }
        if (Objects.nonNull(key)) {
            return "key:" + key;
        }
        return filterField == FilterField.SEARCH ? null : filterField.name();
    }

    /**
     * Returns whether this is a metadata search that cannot be expressed as a
     * fulltext query, so that it cannot match any process: the key has no
     * letters or digits, or the key is too short to be found on its own and no
     * value is given.
     *
     * @return whether the part cannot match
     */
    boolean matchesNothing() {
        if (Objects.isNull(key)) {
            return false;
        }
        return key.isEmpty() || words.isEmpty() && key.codePointCount(0, key.length()) < ProcessTokens.MIN_WORD_LENGTH;
    }

    /**
     * Builds the fulltext query in boolean mode for this part, without its
     * negation, which {@link BeanQuery} adds when it combines the parts. The
     * result is a single term or a group in parentheses, so that an operator
     * can be put in front of it.
     *
     * <p>
     * For example, the free search for "Berlin" gives
     * {@code (berlin _berlin* __nilreb*)}: the word, or a part of the title
     * starting or ending with it. The metadata search for "TitleDocMain:Berlin 2"
     * gives {@code (+titledocmain_berlin +titledocmain_2)}.
     *
     * @return the query, or {@code null} if there is nothing to search for, for
     *         example because all words are too short, or if the part
     *         {@linkplain #matchesNothing() matches nothing}
     */
    String buildQuery() {
        if (matchesNothing()) {
            return null;
        }
        List<String> wordQueries = new ArrayList<>();
        if (Objects.nonNull(key)) {
            if (words.isEmpty()) {
                wordQueries.add(ProcessTokens.truncateToken(key));
            }
            for (String word : words) {
                wordQueries.add(ProcessTokens.truncateToken(ProcessTokens.metadataPseudoword(key, word)));
            }
        } else {
            boolean free = filterField != FilterField.PROCESS_TITLE;
            for (String word : words) {
                List<String> alternatives = new ArrayList<>();
                if (free) {
                    alternatives.add(ProcessTokens.truncateToken(word));
                }
                // in boolean mode, a trailing '*' makes the token a prefix
                alternatives.add(ProcessTokens.truncateToken(ProcessTokens.titlePrefix(word)) + '*');
                alternatives.add(ProcessTokens.truncateToken(ProcessTokens.titleSuffix(word)) + '*');
                wordQueries.add('(' + String.join(" ", alternatives) + ')');
            }
        }
        if (wordQueries.isEmpty()) {
            return null;
        }
        if (wordQueries.size() == 1) {
            return wordQueries.getFirst();
        }
        return wordQueries.stream().map(wordQuery -> "+" + wordQuery).collect(Collectors.joining(" ", "(", ")"));
    }

    @Override
    public String toString() {
        return (operand ? "~" : "-~") + (key != null ? key + ':' : "") + filterField + '(' + String.join(" ", words)
                + ")~";
    }
}
