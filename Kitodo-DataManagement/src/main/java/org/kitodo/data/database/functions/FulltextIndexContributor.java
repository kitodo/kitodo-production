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

import org.hibernate.boot.ResourceStreamLocator;
import org.hibernate.boot.model.relational.AuxiliaryDatabaseObject;
import org.hibernate.boot.model.relational.SqlStringGenerationContext;
import org.hibernate.boot.spi.AdditionalMappingContributions;
import org.hibernate.boot.spi.AdditionalMappingContributor;
import org.hibernate.boot.spi.InFlightMetadataCollector;
import org.hibernate.boot.spi.MetadataBuildingContext;
import org.hibernate.dialect.Dialect;
import org.hibernate.dialect.MySQLDialect;

/**
 * Adds the FULLTEXT index of {@code derived_process.tokens} to the schema that
 * Hibernate creates itself, if {@code hbm2ddl.auto} is {@code create},
 * {@code create-drop} or {@code update}, as in the tests. In production, the
 * schema is created by the Flyway migrations, which create the same index.
 *
 * <p>
 * The index is only created on MariaDB and MySQL, where
 * {@link FulltextFunctionContributor} renders the search as
 * {@code MATCH ... AGAINST}, which requires it. Other databases, such as H2,
 * use the {@code LIKE} fallback and need no index.
 *
 * <p>
 * Registered via
 * {@code META-INF/services/org.hibernate.boot.spi.AdditionalMappingContributor}.
 */
public class FulltextIndexContributor implements AdditionalMappingContributor {

    /**
     * Name of the FULLTEXT index, as in the Flyway migration.
     */
    static final String INDEX_NAME = "ft_derived_process_tokens";

    @Override
    public String getContributorName() {
        return "kitodo-fulltext-index";
    }

    @Override
    public void contribute(AdditionalMappingContributions contributions, InFlightMetadataCollector metadata,
            ResourceStreamLocator resourceStreamLocator, MetadataBuildingContext buildingContext) {
        contributions.contributeAuxiliaryDatabaseObject(new FulltextIndex());
    }

    /**
     * The FULLTEXT index as an auxiliary database object, which Hibernate
     * creates after the tables.
     */
    static class FulltextIndex implements AuxiliaryDatabaseObject {

        @Override
        public String getExportIdentifier() {
            return INDEX_NAME;
        }

        @Override
        public boolean appliesToDialect(Dialect dialect) {
            // same condition as for rendering MATCH ... AGAINST; includes MariaDBDialect
            return dialect instanceof MySQLDialect;
        }

        @Override
        public boolean beforeTablesOnCreation() {
            return false;
        }

        /**
         * Creates the index if it does not exist yet. With {@code update},
         * Hibernate runs these statements on every start, and MySQL, unlike
         * MariaDB, has no {@code CREATE INDEX IF NOT EXISTS}. The statements run
         * one after the other on the same connection, so the user variable is
         * kept.
         */
        @Override
        public String[] sqlCreateStrings(SqlStringGenerationContext context) {
            return new String[] {
                "SET @kitodo_fulltext_index = IF((SELECT COUNT(*) FROM information_schema.statistics"
                        + " WHERE table_schema = DATABASE() AND table_name = 'derived_process'"
                        + " AND index_name = '" + INDEX_NAME + "') = 0,"
                        + " 'CREATE FULLTEXT INDEX " + INDEX_NAME + " ON derived_process (tokens)', 'DO 0')",
                "PREPARE kitodo_fulltext_index FROM @kitodo_fulltext_index",
                "EXECUTE kitodo_fulltext_index",
                "DEALLOCATE PREPARE kitodo_fulltext_index"
            };
        }

        /**
         * Nothing to drop: dropping the table drops its index.
         */
        @Override
        public String[] sqlDropStrings(SqlStringGenerationContext context) {
            return new String[0];
        }
    }
}
