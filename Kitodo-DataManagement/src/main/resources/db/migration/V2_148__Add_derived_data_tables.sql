--
-- (c) Kitodo. Key to digital objects e. V. <contact@kitodo.org>
--
-- This file is part of the Kitodo project.
--
-- It is licensed under GNU General Public License version 3 or later.
--
-- For the full copyright and license information, please read the
-- GPL3-License.txt file that was distributed with this source code.
--

-- Table "derivation_state" holds what Kitodo.Production keeps about derived
-- data: for every derivation (such as the fulltext search data of the
-- processes) and every source (such as a process), which version of the
-- derivation logic derived the data, whether it is complete, and whether the
-- source has changed since. The derived data itself is stored elsewhere, for
-- example in "derived_process_index". Administrators may empty this table
-- (TRUNCATE); then all derived data is derived again. The table is small and
-- should be part of backups.

CREATE TABLE derivation_state (
  derivation_type TINYINT NOT NULL COMMENT 'ID of the derivation: 1 = process index',
  source_id INT(11) NOT NULL COMMENT 'ID of the source, such as the process ID',
  version INT(11) NOT NULL COMMENT 'version of the derivation logic',
  stale TINYINT(1) NOT NULL DEFAULT 0 COMMENT '1 if the source changed and the derived data is now stale',
  status VARCHAR(255) NOT NULL DEFAULT 'OK' COMMENT 'OK, DEGRADED or FAILED',
  error VARCHAR(1000) DEFAULT NULL COMMENT 'problems for administrators, if not OK',
  warning VARCHAR(1000) DEFAULT NULL COMMENT 'known limits for administrators, also if OK',
  derived_at DATETIME DEFAULT NULL,
  PRIMARY KEY (derivation_type, source_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE INDEX idx_derivation_state_status_version ON derivation_state (derivation_type, status, version);
CREATE INDEX idx_derivation_state_stale ON derivation_state (derivation_type, stale);
CREATE INDEX idx_derivation_state_version ON derivation_state (derivation_type, version);
CREATE INDEX idx_derivation_state_warning ON derivation_state (derivation_type, warning(1));

-- Table "derived_process_index" holds the data for the fulltext search of the
-- processes, derived from a process, its database relations and its
-- meta.xml file. Kitodo.Production regenerates it at any time, so
-- administrators may leave its content out of backups, or empty it
-- (TRUNCATE): the next check of the derived data notices that rows are
-- missing which "derivation_state" says were derived, and derives them again.

CREATE TABLE derived_process_index (
  process_id INT(11) NOT NULL,
  tokens MEDIUMTEXT NOT NULL,
  meta_xml_mtime BIGINT DEFAULT NULL COMMENT 'modification time of meta.xml when derived, in milliseconds',
  PRIMARY KEY (process_id),
  CONSTRAINT FK_derived_process_index_process_id FOREIGN KEY (process_id) REFERENCES process (id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE FULLTEXT INDEX ft_derived_process_index_tokens ON derived_process_index (tokens);
