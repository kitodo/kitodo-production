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

-- Table "derived_process" holds data derived from a process, its database
-- relations and its meta.xml file. Kitodo.Production regenerates it at any
-- time, so administrators may empty it (TRUNCATE) and let it be rebuilt.

CREATE TABLE derived_process (
  process_id INT(11) NOT NULL,
  tokens MEDIUMTEXT NOT NULL,
  meta_xml_mtime BIGINT(20) DEFAULT NULL,
  derived_version INT(11) NOT NULL,
  derived_stale TINYINT(1) NOT NULL DEFAULT 0 COMMENT '1 if source data changed and row is now stale',
  derived_status VARCHAR(255) NOT NULL DEFAULT 'OK' COMMENT 'OK, DEGRADED or FAILED',
  derived_error VARCHAR(1000) DEFAULT NULL COMMENT 'problems for administrators, if not OK',
  derived_warning VARCHAR(1000) DEFAULT NULL COMMENT 'known limits for administrators, also if OK',
  derived_at DATETIME DEFAULT NULL,
  PRIMARY KEY (process_id),
  CONSTRAINT FK_derived_process_process_id FOREIGN KEY (process_id) REFERENCES process (id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE FULLTEXT INDEX ft_derived_process_tokens ON derived_process (tokens);
CREATE INDEX idx_derived_process_status_version ON derived_process (derived_status, derived_version);
CREATE INDEX idx_derived_process_stale ON derived_process (derived_stale);
CREATE INDEX idx_derived_process_version ON derived_process (derived_version);
CREATE INDEX idx_derived_process_warning ON derived_process (derived_warning(1));
