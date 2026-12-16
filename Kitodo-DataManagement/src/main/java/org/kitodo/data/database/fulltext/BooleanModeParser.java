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

package org.kitodo.data.database.fulltext;

import java.util.ArrayList;
import java.util.List;

/**
 * Parses the part of the boolean mode syntax of MariaDB fulltext queries that
 * Kitodo uses:
 *
 * <pre>
 * query  = clause { " " clause }
 * clause = [ "+" | "-" ] ( word [ "*" ] | "(" query ")" )
 * word   = letter, number or "_", at least one
 * </pre>
 *
 * <p>
 * Anything else, such as quotes, other operators or other characters, is
 * rejected. Because of that, a query that was parsed can be put into SQL as a
 * string literal without escaping.
 */
public final class BooleanModeParser {

    private final String query;
    private int position;

    /**
     * Creates a parser for a query, see {@link #parse(String)}.
     */
    private BooleanModeParser(String query) {
        this.query = query;
    }

    /**
     * Parses a query.
     *
     * @param query
     *            the query, for example {@code +(berlin _berlin*) -hamburg}
     * @return the query as a group of clauses
     * @throws IllegalArgumentException
     *             if the query is empty or does not follow the syntax
     */
    public static BooleanModeNode.Group parse(String query) {
        BooleanModeParser parser = new BooleanModeParser(query);
        BooleanModeNode.Group group = parser.parseGroup();
        if (parser.position < query.length()) {
            throw parser.createSyntaxError("unexpected ')'");
        }
        return group;
    }

    /**
     * Parses a group: clauses separated by single spaces, up to the end of the
     * query or a closing parenthesis.
     */
    private BooleanModeNode.Group parseGroup() {
        List<BooleanModeNode.Clause> clauses = new ArrayList<>();
        while (true) {
            clauses.add(parseClause());
            if (position < query.length() && query.charAt(position) == ' ') {
                position++;
            } else {
                break;
            }
        }
        return new BooleanModeNode.Group(clauses);
    }

    /**
     * Parses an optional operator {@code +} or {@code -}, followed by a term or
     * by a group in parentheses.
     */
    private BooleanModeNode.Clause parseClause() {
        BooleanModeNode.Operator operator = BooleanModeNode.Operator.OPTIONAL;
        if (position < query.length() && query.charAt(position) == '+') {
            operator = BooleanModeNode.Operator.REQUIRED;
            position++;
        } else if (position < query.length() && query.charAt(position) == '-') {
            operator = BooleanModeNode.Operator.EXCLUDED;
            position++;
        }
        if (position < query.length() && query.charAt(position) == '(') {
            position++;
            BooleanModeNode.Group group = parseGroup();
            if (position >= query.length() || query.charAt(position) != ')') {
                throw createSyntaxError("missing ')'");
            }
            position++;
            return new BooleanModeNode.Clause(operator, group);
        }
        return new BooleanModeNode.Clause(operator, parseTerm());
    }

    /**
     * Parses a word, optionally followed by the prefix wildcard {@code *}.
     */
    private BooleanModeNode.Term parseTerm() {
        int start = position;
        while (position < query.length()) {
            int codePoint = query.codePointAt(position);
            if (!isWordCharacter(codePoint)) {
                break;
            }
            position += Character.charCount(codePoint);
        }
        if (position == start) {
            throw createSyntaxError("word expected");
        }
        String word = query.substring(start, position);
        boolean prefix = position < query.length() && query.charAt(position) == '*';
        if (prefix) {
            position++;
        }
        return new BooleanModeNode.Term(word, prefix);
    }

    /**
     * Returns whether a character can be part of a word: letters, numbers and
     * unicode combining marks as {@code \p{L}}, {@code \p{N}} and {@code \p{M}}
     * in the tokenizer, and the underscore that marks title parts and separates
     * metadata keys from values.
     */
    private static boolean isWordCharacter(int codePoint) {
        if (codePoint == '_' || Character.isLetter(codePoint)) {
            return true;
        }
        int type = Character.getType(codePoint);
        return type == Character.NON_SPACING_MARK || type == Character.COMBINING_SPACING_MARK
                || type == Character.ENCLOSING_MARK || type == Character.DECIMAL_DIGIT_NUMBER
                || type == Character.LETTER_NUMBER || type == Character.OTHER_NUMBER;
    }

    /**
     * Creates the exception for a syntax error at the current parse position in
     * the query.
     */
    private IllegalArgumentException createSyntaxError(String problem) {
        return new IllegalArgumentException(
                "Invalid fulltext query \"" + query + "\" at position " + position + ": " + problem);
    }
}
