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

package org.kitodo.data.database.persistence;

import java.sql.ResultSet;
import java.sql.Statement;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.regex.Pattern;

import jakarta.persistence.PersistenceException;

import org.hibernate.Session;
import org.hibernate.dialect.MySQLDialect;
import org.hibernate.engine.spi.SessionFactoryImplementor;
import org.kitodo.data.database.exceptions.DAOException;

/**
 * Reads settings and sizes from MariaDB or MySQL, the databases with an InnoDB
 * storage engine, that affect the fulltext search. On other databases, such as
 * H2 in the tests, nothing is known.
 */
public final class InnoDbStatus {

    /**
     * Table names that can be put into a statement as they are.
     */
    private static final Pattern PLAIN_TABLE_NAME = Pattern.compile("\\w+");

    /**
     * Private constructor to hide the implicit public one.
     */
    private InnoDbStatus() {
    }

    /**
     * Returns whether InnoDB leaves out the words of its built-in stopword list,
     * such as "the", "for", "with" and "und", when it builds a FULLTEXT index.
     * These words cannot be found then. This is the case if the global setting
     * {@code innodb_ft_enable_stopword} is on and no stopword table of the server
     * or the user is configured. An administrator who configured a stopword table
     * chose the stopwords deliberately.
     *
     * <p>
     * The setting is read as it is now. A FULLTEXT index keeps the setting it
     * was built with; changing it takes effect only when the index is built
     * again.
     *
     * @return whether the built-in stopword list is used, or empty if the
     *         database is not MariaDB or MySQL
     * @throws DAOException
     *             if the database cannot be accessed
     */
    public static Optional<Boolean> usesBuiltInStopwords() throws DAOException {
        OptionalLong used = queryNumber("SELECT @@global.innodb_ft_enable_stopword = 1 "
                + "AND @@global.innodb_ft_server_stopword_table IS NULL "
                + "AND @@global.innodb_ft_user_stopword_table IS NULL", null);
        return used.isPresent() ? Optional.of(used.getAsLong() != 0) : Optional.empty();
    }

    /**
     * Returns the size of the InnoDB buffer pool, the memory in which the database
     * keeps table and index pages.
     *
     * @return size in bytes, or empty if the database is not MariaDB or MySQL
     * @throws DAOException
     *             if the database cannot be accessed
     */
    public static OptionalLong getBufferPoolSize() throws DAOException {
        return queryNumber("SELECT @@innodb_buffer_pool_size", null);
    }

    /**
     * Returns the size of a table of the current database, with its indexes. The
     * auxiliary tables of a FULLTEXT index are not included, as their size can
     * only be read with the PROCESS privilege. The size is taken from the table
     * statistics, which the database updates from time to time, so it is an
     * estimate.
     *
     * @param tableName
     *            name of the table
     * @return size in bytes, or empty if the database is not MariaDB or MySQL, or
     *         if the table does not exist
     * @throws DAOException
     *             if the database cannot be accessed
     */
    public static OptionalLong getTableSize(String tableName) throws DAOException {
        return queryNumber("SELECT data_length + index_length FROM information_schema.tables "
                + "WHERE table_schema = DATABASE() AND table_name = :tableName", tableName);
    }

    /**
     * Returns whether a table of the current database has a FULLTEXT index.
     *
     * @param tableName
     *            name of the table
     * @return whether it has one; {@code false} if the database is not MariaDB or
     *         MySQL
     * @throws DAOException
     *             if the database cannot be accessed
     */
    public static boolean hasFulltextIndex(String tableName) throws DAOException {
        OptionalLong indexes = queryNumber("SELECT COUNT(*) FROM information_schema.statistics "
                + "WHERE table_schema = DATABASE() AND table_name = :tableName AND index_type = 'FULLTEXT'",
            tableName);
        return indexes.isPresent() && indexes.getAsLong() > 0;
    }

    /**
     * Rebuilds a table and its indexes with {@code OPTIMIZE TABLE}. This is what
     * cleans up a FULLTEXT index: when an indexed text is changed or deleted,
     * InnoDB only notes that the old entries of the row are no longer valid, and
     * adds the new ones. The old entries stay in the index until the table is
     * optimized. After many changes, most of the index is such entries, and both
     * writing and searching get slower.
     *
     * <p>
     * While the table is rebuilt, it can be read, but writes wait until the end.
     * Only call this on MariaDB or MySQL.
     *
     * @param tableName
     *            name of the table
     * @throws DAOException
     *             if the database cannot be accessed, or reports an error
     */
    public static void optimizeTable(String tableName) throws DAOException {
        if (!PLAIN_TABLE_NAME.matcher(tableName).matches()) {
            throw new DAOException("not a plain table name: " + tableName);
        }
        try (Session session = HibernateUtil.getSession()) {
            String error = session.doReturningWork(connection -> {
                // the statement returns its outcome as rows of table, operation, message type and message text
                try (Statement statement = connection.createStatement();
                        ResultSet messages = statement.executeQuery("OPTIMIZE TABLE " + tableName)) {
                    while (messages.next()) {
                        if ("error".equalsIgnoreCase(messages.getString(3))) {
                            return messages.getString(4);
                        }
                    }
                    return null;
                }
            });
            if (Objects.nonNull(error)) {
                throw new DAOException("OPTIMIZE TABLE " + tableName + " failed: " + error);
            }
        } catch (PersistenceException e) {
            throw new DAOException(e);
        }
    }

    /**
     * Runs a native query for a number on MariaDB or MySQL. The table name is
     * set as parameter {@code tableName} if it is not {@code null}.
     */
    private static OptionalLong queryNumber(String sql, String tableName) throws DAOException {
        try (Session session = HibernateUtil.getSession()) {
            if (!(session.getSessionFactory().unwrap(SessionFactoryImplementor.class).getJdbcServices()
                    .getDialect() instanceof MySQLDialect)) {
                return OptionalLong.empty();
            }
            var query = session.createNativeQuery(sql, Object.class);
            if (Objects.nonNull(tableName)) {
                query.setParameter("tableName", tableName);
            }
            // the JDBC driver returns BigInteger or Long, depending on the type
            return query.uniqueResult() instanceof Number size ? OptionalLong.of(size.longValue())
                    : OptionalLong.empty();
        } catch (PersistenceException e) {
            throw new DAOException(e);
        }
    }
}
