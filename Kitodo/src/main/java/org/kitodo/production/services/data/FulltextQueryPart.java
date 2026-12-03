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
import java.util.function.UnaryOperator;

import org.kitodo.data.database.derived.ProcessTokens;
import org.kitodo.data.database.functions.FulltextFunctionContributor;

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

    private static final String MATCH = FulltextFunctionContributor.FULLTEXT_MATCH;
    private static final String PREFIX = FulltextFunctionContributor.FULLTEXT_PREFIX;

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
        this.words = ProcessTokens.words(values);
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
     * Forms the HQL condition for this part.
     *
     * @param column
     *            the tokens column in HQL, for example
     *            {@code derivedProcess.tokens}
     * @param parameter
     *            adds a query parameter with the given value and returns its
     *            placeholder, for example {@code :fulltext2}
     * @return the condition, or {@code null} if there is nothing to search for, for
     *         example because all words are too short
     */
    String formCondition(String column, UnaryOperator<String> parameter) {
        List<String> conditions = new ArrayList<>();
        if (key != null) {
            if (words.isEmpty() && key.codePointCount(0, key.length()) >= ProcessTokens.MIN_WORD_LENGTH) {
                conditions.add(function(MATCH, column, parameter, key));
            }
            for (String word : words) {
                conditions.add(function(MATCH, column, parameter, ProcessTokens.keyValue(key, word)));
            }
        } else {
            boolean free = filterField != FilterField.PROCESS_TITLE;
            for (String word : words) {
                List<String> alternatives = new ArrayList<>();
                if (free) {
                    alternatives.add(function(MATCH, column, parameter, word));
                }
                alternatives.add(function(PREFIX, column, parameter, ProcessTokens.titlePrefix(word)));
                alternatives.add(function(PREFIX, column, parameter, ProcessTokens.titleSuffix(word)));
                conditions.add('(' + String.join(" OR ", alternatives) + ')');
            }
        }
        if (conditions.isEmpty()) {
            return null;
        }
        String condition = conditions.size() == 1 ? conditions.getFirst()
                : '(' + String.join(" AND ", conditions) + ')';
        return operand ? condition : "NOT " + condition;
    }

    private static String function(String function, String column, UnaryOperator<String> parameter, String token) {
        return function + '(' + column + ", " + parameter.apply(ProcessTokens.truncate(token)) + ')';
    }

    @Override
    public String toString() {
        return (operand ? "~" : "-~") + (key != null ? key + ':' : "") + filterField + '(' + String.join(" ", words)
                + ")~";
    }
}
