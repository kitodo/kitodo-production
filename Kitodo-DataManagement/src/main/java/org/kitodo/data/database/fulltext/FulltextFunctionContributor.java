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

import org.hibernate.boot.model.FunctionContributions;
import org.hibernate.boot.model.FunctionContributor;
import org.hibernate.dialect.MySQLDialect;
import org.hibernate.type.BasicType;
import org.hibernate.type.StandardBasicTypes;

/**
 * Registers the HQL function {@code fulltext_match(column, 'query')} for
 * searching in a column of space-separated tokens, such as
 * {@code derivation_process.tokens}. It returns a boolean and is used as a
 * predicate: {@code WHERE fulltext_match(d.tokens, '+(berlin _berl*) -hamburg')}
 * finds rows with the token "berlin" or a token starting with "_berl", but
 * without the token "hamburg". The syntax is described at
 * {@link BooleanModeParser}.
 *
 * <p>
 * On MariaDB and MySQL, it is rendered as
 * {@code (MATCH(column) AGAINST('query' IN BOOLEAN MODE) > 0)}, which uses the
 * FULLTEXT index, if all conditions on the column are in one query. On other
 * databases, it is rendered as LIKE conditions, which give the same results,
 * but slower. The query must be a string literal, as it is parsed when the SQL
 * is rendered; queries that do not follow the syntax are rejected, so they
 * cannot inject SQL.
 *
 * <p>
 * Registered via
 * {@code META-INF/services/org.hibernate.boot.model.FunctionContributor}.
 */
public class FulltextFunctionContributor implements FunctionContributor {

    /**
     * Name of the function that searches with a fulltext query.
     */
    public static final String FULLTEXT_MATCH = "fulltext_match";

    /**
     * Builds the HQL function call for a fulltext query. The query is put in as
     * a string literal, as the function needs it when the SQL is rendered. It
     * must consist of tokens of letters, numbers and '_' only; the function
     * rejects anything that is not a valid query.
     *
     * @param column
     *            the HQL path of the token column, for example
     *            {@code d.tokens}
     * @param query
     *            the fulltext query in boolean mode
     * @return the function call
     */
    public static String getFulltextMatchHql(String column, String query) {
        return FULLTEXT_MATCH + '(' + column + ", '" + query + "')";
    }

    @Override
    public void contributeFunctions(FunctionContributions contributions) {
        boolean fulltextIndex = contributions.getDialect() instanceof MySQLDialect;
        String dialect = contributions.getDialect().getClass().getSimpleName();
        BasicType<Boolean> booleanType = contributions.getTypeConfiguration().getBasicTypeRegistry()
                .resolve(StandardBasicTypes.BOOLEAN);
        contributions.getFunctionRegistry().register(FULLTEXT_MATCH,
            new FulltextMatchFunction(fulltextIndex, dialect, booleanType));
    }
}
