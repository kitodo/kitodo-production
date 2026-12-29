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

import java.util.List;

/**
 * A part of a fulltext query in boolean mode: a single term or a group of
 * clauses in parentheses. The types of the query are nested here, as they
 * only carry data.
 */
public sealed interface BooleanModeNode permits BooleanModeNode.Term, BooleanModeNode.Group {

    /**
     * A term, for example {@code berlin} or, as a prefix, {@code _berl*}.
     *
     * @param word
     *            the word, consisting of letters, digits and underscores
     * @param prefix
     *            whether the word is a prefix, written with a trailing asterisk
     */
    record Term(String word, boolean prefix) implements BooleanModeNode {
    }

    /**
     * A group of clauses. The whole query is a group, and parentheses form
     * nested groups.
     *
     * <p>
     * A group matches if all its required clauses match and none of its
     * excluded clauses. If it has no required clauses, at least one of its
     * optional clauses must match as well. A group with only excluded clauses
     * matches nothing, as in MariaDB.
     *
     * @param clauses
     *            the clauses of the group
     */
    record Group(List<Clause> clauses) implements BooleanModeNode {
    }

    /**
     * A term or a group with its operator, for example
     * {@code +(berlin _berlin*)}.
     *
     * @param operator
     *            whether the clause is required, excluded or optional
     * @param node
     *            the term or group
     */
    record Clause(Operator operator, BooleanModeNode node) {
    }

    /**
     * The operator in front of a clause.
     */
    enum Operator {
        /**
         * Written as {@code +}: the clause must match.
         */
        REQUIRED,

        /**
         * Written as {@code -}: the clause must not match.
         */
        EXCLUDED,

        /**
         * Written without an operator: if the group has no required clauses, at
         * least one of its optional clauses must match. Otherwise, optional
         * clauses only affect the relevance, which is not used here.
         */
        OPTIONAL
    }
}
