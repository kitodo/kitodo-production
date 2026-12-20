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

SET SQL_SAFE_UPDATES = 0;

-- add authorities/permission change the order of media in the metadata editor
INSERT IGNORE INTO authority (title) VALUES ('moveMedia_clientAssignable');

-- keep previous behavior: grant new authority to all roles that were able to move media before, i.e. roles that
-- could edit the process structure (drag'n'drop in structure trees) or edit process images (drag'n'drop in gallery)
INSERT IGNORE INTO role_x_authority (role_id, authority_id)
SELECT DISTINCT rxa.role_id, (SELECT id FROM authority WHERE title = 'moveMedia_clientAssignable')
FROM role_x_authority rxa
JOIN authority a ON a.id = rxa.authority_id
WHERE a.title IN ('editProcessStructureData_clientAssignable', 'editProcessImages_clientAssignable');

SET SQL_SAFE_UPDATES = 1;
