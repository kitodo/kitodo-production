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
 * FULLTEXT index. The comparison {@code > 0} makes the result a real boolean,
 * so that a comparison like {@code = true} still gives the right result (but
 * does not use the index, so don't write it). On all other databases, which in
 * practice means H2 in the tests, they are rendered as a {@code LIKE} on the
 * space-padded column. That gives the same results, as both the column and the
 * token are normalized, but it is slow.
 *
 * <p>
 * Registered via
 * {@code META-INF/services/org.hibernate.boot.model.FunctionContributor}.
 */
public class FulltextFunctionContributor implements FunctionContributor {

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
        BasicType<Boolean> booleanType = contributions.getTypeConfiguration().getBasicTypeRegistry()
                .resolve(StandardBasicTypes.BOOLEAN);
        contributions.getFunctionRegistry().register(FULLTEXT_MATCH,
            new TokenFunction(FULLTEXT_MATCH, false, fulltextIndex, booleanType));
        contributions.getFunctionRegistry().register(FULLTEXT_PREFIX,
            new TokenFunction(FULLTEXT_PREFIX, true, fulltextIndex, booleanType));
    }

    /**
     * Renders one of the two functions for the current database.
     */
    static class TokenFunction extends AbstractSqmSelfRenderingFunctionDescriptor {
        private final boolean prefix;
        private final boolean fulltextIndex;

        TokenFunction(String name, boolean prefix, boolean fulltextIndex, BasicType<Boolean> booleanType) {
            super(name, StandardArgumentsValidators.exactly(2),
                    StandardFunctionReturnTypeResolvers.invariant(booleanType), null);
            this.prefix = prefix;
            this.fulltextIndex = fulltextIndex;
        }

        @Override
        public void render(SqlAppender sql, List<? extends SqlAstNode> arguments, ReturnableType<?> returnType,
                SqlAstTranslator<?> walker) {
            SqlAstNode column = arguments.get(0);
            SqlAstNode token = arguments.get(1);
            if (fulltextIndex) {
                // (match(column) against (? in boolean mode) > 0)
                // (match(column) against (concat(?, '*') in boolean mode) > 0)
                sql.append("(match(");
                column.accept(walker);
                sql.append(") against (");
                if (prefix) {
                    sql.append("concat(");
                    token.accept(walker);
                    sql.append(", '*')");
                } else {
                    token.accept(walker);
                }
                sql.append(" in boolean mode) > 0)");
            } else {
                // (concat(' ', coalesce(column, ''), ' ') like concat('% ', escaped(?), ' %')
                // escape '\')
                // (concat(' ', coalesce(column, '')) like concat('% ', escaped(?), '%') escape
                // '\')
                sql.append("(concat(' ', coalesce(");
                column.accept(walker);
                sql.append(", '')");
                if (!prefix) {
                    sql.append(", ' '");
                }
                sql.append(") like concat('% ', replace(replace(replace(");
                token.accept(walker);
                sql.append(", '\\', '\\\\'), '%', '\\%'), '_', '\\_'), '");
                sql.append(prefix ? "%" : " %");
                sql.append("') escape '\\')");
            }
        }
    }
}
