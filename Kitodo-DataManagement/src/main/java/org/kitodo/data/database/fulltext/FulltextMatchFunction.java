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
import java.util.concurrent.atomic.AtomicBoolean;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.hibernate.query.ReturnableType;
import org.hibernate.query.sqm.function.AbstractSqmSelfRenderingFunctionDescriptor;
import org.hibernate.query.sqm.produce.function.StandardArgumentsValidators;
import org.hibernate.query.sqm.produce.function.StandardFunctionReturnTypeResolvers;
import org.hibernate.sql.ast.SqlAstTranslator;
import org.hibernate.sql.ast.spi.SqlAppender;
import org.hibernate.sql.ast.tree.SqlAstNode;
import org.hibernate.sql.ast.tree.expression.Literal;
import org.hibernate.type.BasicType;

/**
 * The HQL function {@code fulltext_match(column, 'query')}, which searches a
 * column of space-separated tokens with a fulltext query in boolean mode. See
 * {@link FulltextFunctionContributor}.
 */
class FulltextMatchFunction extends AbstractSqmSelfRenderingFunctionDescriptor {
    private static final Logger logger = LogManager.getLogger(FulltextMatchFunction.class);

    /**
     * Whether the warning about the slow LIKE fallback has been logged. It is
     * logged only once per runtime, when the fallback is first used.
     */
    private static final AtomicBoolean likeFallbackWarned = new AtomicBoolean();

    private final boolean fulltextIndex;
    private final String dialect;

    /**
     * Creates the function.
     *
     * @param fulltextIndex
     *            whether the database has a FULLTEXT index, that is, whether it
     *            is MariaDB or MySQL
     * @param dialect
     *            name of the database dialect, for the warning about the
     *            fallback
     * @param booleanType
     *            the boolean type, which the function returns
     */
    FulltextMatchFunction(boolean fulltextIndex, String dialect, BasicType<Boolean> booleanType) {
        super(FulltextFunctionContributor.FULLTEXT_MATCH, StandardArgumentsValidators.exactly(2),
                StandardFunctionReturnTypeResolvers.invariant(booleanType), null);
        this.fulltextIndex = fulltextIndex;
        this.dialect = dialect;
    }

    @Override
    public void render(SqlAppender sql, List<? extends SqlAstNode> arguments, ReturnableType<?> returnType, SqlAstTranslator<?> walker) {
        SqlAstNode column = arguments.get(0);
        if (!(arguments.get(1) instanceof Literal literal && literal.getLiteralValue() instanceof String query)) {
            throw new IllegalArgumentException("The query of " + FulltextFunctionContributor.FULLTEXT_MATCH
                    + " must be a string literal, as it is parsed when the SQL is rendered");
        }
        // parsing also checks that the query can be put into SQL as it is
        BooleanModeNode.Group parsed = BooleanModeParser.parse(query);
        if (fulltextIndex) {
            renderFulltextMatch(sql, column, query, walker);
        } else {
            renderLike(sql, column, parsed, walker);
        }
    }

    /**
     * Renders the function as MATCH ... AGAINST, which uses the FULLTEXT index of
     * MariaDB and MySQL. The comparison turns the relevance, a float, into a
     * boolean.
     *
     * <pre>
     * (MATCH(column) AGAINST ('query' IN BOOLEAN MODE) > 0)
     * </pre>
     */
    private static void renderFulltextMatch(SqlAppender sql, SqlAstNode column, String query, SqlAstTranslator<?> walker) {
        sql.append("(MATCH(");
        column.accept(walker);
        sql.append(") AGAINST ('");
        sql.append(query);
        sql.append("' IN BOOLEAN MODE) > 0)");
    }

    /**
     * Renders the function as LIKE conditions on the space-padded column, for
     * databases without a FULLTEXT index (H2 in the tests). Slow, but gives the
     * same results. Each term becomes a LIKE, and the groups become AND, OR and
     * NOT, as MariaDB evaluates them.
     *
     * <p>
     * For example, {@code +(berlin _berl*) -hamburg} becomes:
     *
     * <pre>
     * (((CONCAT(' ', COALESCE(column, ''), ' ') LIKE '% berlin %' ESCAPE '!'
     *     OR CONCAT(' ', COALESCE(column, '')) LIKE '% !_berl%' ESCAPE '!'))
     *   AND NOT (CONCAT(' ', COALESCE(column, ''), ' ') LIKE '% hamburg %' ESCAPE '!'))
     * </pre>
     */
    private void renderLike(SqlAppender sql, SqlAstNode column, BooleanModeNode.Group query, SqlAstTranslator<?> walker) {
        if (likeFallbackWarned.compareAndSet(false, true)) {
            logger.warn("Fulltext search uses a slow LIKE fallback instead of a FULLTEXT index, because the "
                    + "database dialect {} is not MariaDB or MySQL. Searching for processes may be slow with "
                    + "many processes. Use MariaDB or MySQL for fast fulltext search.", dialect);
        }
        renderLikeNode(sql, column, query, walker);
    }

    /**
     * Renders a boolean mode node as one or multiple LIKE conditions.
     * 
     * <p>This is the start of the render recursion.
     */
    private static void renderLikeNode(SqlAppender sql, SqlAstNode column, BooleanModeNode node, SqlAstTranslator<?> walker) {
        if (node instanceof BooleanModeNode.Term term) {
            renderLikeTerm(sql, column, term, walker);
        } else if (node instanceof BooleanModeNode.Group group) {
            renderLikeGroup(sql, column, group, walker);
        }
    }

    /**
     * Renders a boolean mode group as combination of several LIKE conditions.
     */
    private static void renderLikeGroup(SqlAppender sql, SqlAstNode column, BooleanModeNode.Group group, SqlAstTranslator<?> walker) {
        List<BooleanModeNode> required = new ArrayList<>();
        List<BooleanModeNode> optional = new ArrayList<>();
        List<BooleanModeNode> excluded = new ArrayList<>();
        for (BooleanModeNode.Clause clause : group.clauses()) {
            switch (clause.operator()) {
                case REQUIRED -> required.add(clause.node());
                case EXCLUDED -> excluded.add(clause.node());
                default -> optional.add(clause.node());
            }
        }
        sql.append('(');
        if (!required.isEmpty()) {
            renderLikeCombined(sql, column, required, " AND ", walker);
        } else if (!optional.isEmpty()) {
            sql.append('(');
            renderLikeCombined(sql, column, optional, " OR ", walker);
            sql.append(')');
        } else {
            sql.append("1 = 0");
        }
        for (BooleanModeNode node : excluded) {
            sql.append(" AND NOT ");
            renderLikeNode(sql, column, node, walker);
        }
        sql.append(')');
    }

    /**
     * Renders the nodes as LIKE conditions combined by a logical operator.
     */
    private static void renderLikeCombined(SqlAppender sql, SqlAstNode column, List<BooleanModeNode> nodes,
            String logicalOperator, SqlAstTranslator<?> walker) {
        for (int i = 0; i < nodes.size(); i++) {
            if (i > 0) {
                sql.append(logicalOperator);
            }
            renderLikeNode(sql, column, nodes.get(i), walker);
        }
    }

    /**
     * Renders a term as LIKE. 
     * 
     * <p>The column is padded with a space in front, and behind for a whole word, so that 
     * every token is enclosed by spaces. In the pattern, '_' is a wildcard, and the tokens 
     * contain it as title marker and as separator of metadata keys and values, so it is 
     * escaped with '!'. 
     * 
     * <p>The words contain only letters, numbers and '_', as checked by the parser, so
     * nothing else needs escaping.
     */
    private static void renderLikeTerm(SqlAppender sql, SqlAstNode column, BooleanModeNode.Term term, SqlAstTranslator<?> walker) {
        sql.append("(CONCAT(' ', COALESCE(");
        column.accept(walker);
        sql.append(", '')");
        if (!term.prefix()) {
            sql.append(", ' '");
        }
        sql.append(") LIKE '% ");
        sql.append(term.word().replace("_", "!_"));
        sql.append(term.prefix() ? "%'" : " %'");
        sql.append(" ESCAPE '!')");
    }
}
