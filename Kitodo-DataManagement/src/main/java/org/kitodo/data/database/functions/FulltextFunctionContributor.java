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

package org.kitodo.data.database.functions;

import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.hibernate.boot.model.FunctionContributions;
import org.hibernate.boot.model.FunctionContributor;
import org.hibernate.dialect.MySQLDialect;
import org.hibernate.query.ReturnableType;
import org.hibernate.query.sqm.function.AbstractSqmSelfRenderingFunctionDescriptor;
import org.hibernate.query.sqm.produce.function.StandardArgumentsValidators;
import org.hibernate.query.sqm.produce.function.StandardFunctionReturnTypeResolvers;
import org.hibernate.sql.ast.SqlAstTranslator;
import org.hibernate.sql.ast.spi.SqlAppender;
import org.hibernate.sql.ast.tree.SqlAstNode;
import org.hibernate.type.BasicType;
import org.hibernate.type.StandardBasicTypes;

/**
 * Registers two HQL functions for searching in a column of space-separated
 * tokens, such as {@code derived_process.tokens}.
 *
 * <p>
 * {@code fulltext_match(column, token)}: the column contains the token.
 *
 * <p>
 * {@code fulltext_prefix(column, prefix)}: the column contains a token that
 * starts with the prefix.
 *
 * <p>
 * Both take exactly one token, which is passed as a query parameter. The
 * functions return a boolean and are used as predicates, for example
 * {@code WHERE fulltext_match(d.tokens, :token)} or
 * {@code WHERE NOT fulltext_match(d.tokens, :token)}.
 *
 * <p>
 * On MariaDB (and MySQL), they are rendered as
 * {@code (MATCH(column) AGAINST(? IN BOOLEAN MODE) > 0)}, which uses the
 * FULLTEXT index. On all other databases, they are rendered as a {@code LIKE}.
 * That gives the same results, as both the column and token are normalized,
 * but it is slower.
 *
 * <p>
 * Registered via
 * {@code META-INF/services/org.hibernate.boot.model.FunctionContributor}.
 */
public class FulltextFunctionContributor implements FunctionContributor {
    private static final Logger logger = LogManager.getLogger(FulltextFunctionContributor.class);

    /**
     * Whether the warning about the slow LIKE fallback has been logged. It is
     * logged only once per runtime, when the fallback is first used.
     */
    private static final AtomicBoolean likeFallbackWarned = new AtomicBoolean();

    /**
     * Name of the function that checks for a token.
     */
    public static final String FULLTEXT_MATCH = "fulltext_match";

    /**
     * Name of the function that checks for a token prefix.
     */
    public static final String FULLTEXT_PREFIX = "fulltext_prefix";

    @Override
    public void contributeFunctions(FunctionContributions contributions) {
        boolean fulltextIndex = contributions.getDialect() instanceof MySQLDialect;
        String dialect = contributions.getDialect().getClass().getSimpleName();
        BasicType<Boolean> booleanType = contributions.getTypeConfiguration().getBasicTypeRegistry()
                .resolve(StandardBasicTypes.BOOLEAN);
        contributions.getFunctionRegistry().register(FULLTEXT_MATCH,
            new TokenFunction(FULLTEXT_MATCH, false, fulltextIndex, dialect, booleanType));
        contributions.getFunctionRegistry().register(FULLTEXT_PREFIX,
            new TokenFunction(FULLTEXT_PREFIX, true, fulltextIndex, dialect, booleanType));
    }

    /**
     * Renders one of the two functions for the current database.
     */
    static class TokenFunction extends AbstractSqmSelfRenderingFunctionDescriptor {
        private final boolean prefix;
        private final boolean fulltextIndex;
        private final String dialect;

        TokenFunction(String name, boolean prefix, boolean fulltextIndex, String dialect,
                BasicType<Boolean> booleanType) {
            super(name, StandardArgumentsValidators.exactly(2),
                    StandardFunctionReturnTypeResolvers.invariant(booleanType), null);
            this.prefix = prefix;
            this.fulltextIndex = fulltextIndex;
            this.dialect = dialect;
        }

        @Override
        public void render(SqlAppender sql, List<? extends SqlAstNode> arguments, ReturnableType<?> returnType,
                SqlAstTranslator<?> walker) {
            SqlAstNode column = arguments.get(0);
            SqlAstNode token = arguments.get(1);
            if (fulltextIndex) {
                renderFulltextMatch(sql, column, token, walker);
            } else {
                renderLike(sql, column, token, walker);
            }
        }

        /**
         * Renders the function as MATCH ... AGAINST, which uses the FULLTEXT
         * index of MariaDB and MySQL.
         *
         * <pre>
         * (match(column) against (query in boolean mode) > 0)
         * (match(column) against (concat(query, '*') in boolean mode) > 0)
         * </pre>
         */
        private void renderFulltextMatch(SqlAppender sql, SqlAstNode column, SqlAstNode token,
                SqlAstTranslator<?> walker) {
            sql.append("(match(");
            column.accept(walker);
            sql.append(") against (");

            if (prefix) {
                // in boolean mode, a trailing '*' makes the token a prefix
                sql.append("concat(");
                token.accept(walker);
                sql.append(", '*')");
            } else {
                // otherwise do exact token search
                token.accept(walker);
            }

            // turns the relevance score (a float) into a real boolean statement
            sql.append(" in boolean mode) > 0)");
        }

        /**
         * Renders the function as LIKE on the space-padded column, for
         * databases without a FULLTEXT index (H2 in the tests). Slow, but gives
         * the same results.
         *
         * <p>For Example:
         * <pre>
         * (concat(' ', coalesce(column, ''), ' ')
         *     like concat('% ', escaped(query), ' %') escape '!')
         * (concat(' ', coalesce(column, ''))
         *     like concat('% ', escaped(query), '%') escape '!')
         * </pre>
         */
        private void renderLike(SqlAppender sql, SqlAstNode column, SqlAstNode token,
                SqlAstTranslator<?> walker) {
            if (likeFallbackWarned.compareAndSet(false, true)) {
                logger.warn("Fulltext search uses a slow LIKE fallback instead of a FULLTEXT index, because the "
                        + "database dialect {} is not MariaDB or MySQL. Searching for processes may be slow with "
                        + "many processes. Use MariaDB or MySQL for fast fulltext search.", dialect);
            }

            // pad the column with a space in front (and behind for a whole
            // token), so that every token is enclosed by spaces
            sql.append("(concat(' ', coalesce(");
            column.accept(walker);
            sql.append(", '')");
            if (!prefix) {
                sql.append(", ' '");
            }

            // the token is inserted into the LIKE pattern, where '%' and '_' are wildcards
            // tokens contain '_' (prefix and suffix markers,key/value separator), which need to be escaped
            // every special character is escaped via '!'
            sql.append(") like concat('% ', replace(replace(replace(");
            token.accept(walker);
            sql.append(", '!', '!!')"); // escape the escape character: ! -> !!
            sql.append(", '%', '!%')"); // literal percent sign: % -> !%
            sql.append(", '_', '!_')"); // literal underscore: _ -> !_

            // a whole token must end with a space, a prefix may go on
            sql.append(prefix ? ", '%')" : ", ' %')");

            // declare '!' as escape character
            sql.append(" escape '!')");
        }
    }
}
