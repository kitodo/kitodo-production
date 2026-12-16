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

package org.kitodo.production.enums;

import org.kitodo.data.database.beans.Authority;
import org.kitodo.data.database.beans.BaseBean;
import org.kitodo.data.database.beans.Batch;
import org.kitodo.data.database.beans.Client;
import org.kitodo.data.database.beans.Comment;
import org.kitodo.data.database.beans.DataEditorSetting;
import org.kitodo.data.database.beans.Docket;
import org.kitodo.data.database.beans.Filter;
import org.kitodo.data.database.beans.Folder;
import org.kitodo.data.database.beans.ImportConfiguration;
import org.kitodo.data.database.beans.LdapGroup;
import org.kitodo.data.database.beans.LdapServer;
import org.kitodo.data.database.beans.LtpValidationConfiguration;
import org.kitodo.data.database.beans.MappingFile;
import org.kitodo.data.database.beans.Process;
import org.kitodo.data.database.beans.Project;
import org.kitodo.data.database.beans.Property;
import org.kitodo.data.database.beans.Role;
import org.kitodo.data.database.beans.Ruleset;
import org.kitodo.data.database.beans.Task;
import org.kitodo.data.database.beans.Template;
import org.kitodo.data.database.beans.User;
import org.kitodo.data.database.beans.Workflow;
import org.kitodo.production.helper.Helper;

public enum ObjectType {
    AUTHORITY("authority", "authorities", Authority.class),
    CLIENT("client", "clients", Client.class),
    BATCH("batch", "batches", Batch.class),
    DATAEDITORSETTING("dataEditorSetting", "dataEditorSettings", DataEditorSetting.class),
    DOCKET("docket", "dockets", Docket.class),
    FOLDER("folder", "folders", Folder.class),
    LDAP_GROUP("ldapGroup", "ldapGroups", LdapGroup.class),
    LDAP_SERVER("ldapServer", "ldapServers", LdapServer.class),
    LTP_VALIDATION_CONFIGURATION("ltpValidation.configuration", "ltpValidation.configurations",
            LtpValidationConfiguration.class),
    PROCESS("process", "processes", Process.class),
    PROJECT("project", "projects", Project.class),
    PROPERTY("property", "properties", Property.class),
    RULESET("ruleset", "rulesets", Ruleset.class),
    TASK("task", "tasks", Task.class),
    TEMPLATE("template", "template", Template.class),
    USER("user", "users", User.class),
    ROLE("role", "roles", Role.class),
    WORKFLOW("workflow", "workflows", Workflow.class),
    FILTER("filter", "filters", Filter.class),
    IMPORT_CONFIGURATION("importConfig.configuration", "importConfig.configurations", ImportConfiguration.class),
    MAPPING_FILE("mappingFile.file", "mappingFile.files", MappingFile.class),
    COMMENT("comment", "comments", Comment.class),
    NONE("", "", BaseBean.class);

    private final String messageKeySingular;

    private final String messageKeyPlural;

    private final Class<? extends BaseBean> beanClass;

    /**
     * Constructor setting the message key of the object type, used to retrieve
     * it's translation from the messages resource bundle.
     *
     * @param messageKeySingular
     *            used for translating the object types name
     * @param messageKeyPlural
     *            used for translating the object types name
     * @param beanClass
     *            bean class of the object type
     */
    ObjectType(String messageKeySingular, String messageKeyPlural, Class<? extends BaseBean> beanClass) {
        this.messageKeySingular = messageKeySingular;
        this.messageKeyPlural = messageKeyPlural;
        this.beanClass = beanClass;
    }

    /**
     * Retrieve and return the translation of the object type for singular object.
     *
     * @return singular translation of this object type
     */
    public String getTranslationSingular() {
        return Helper.getTranslation(messageKeySingular);
    }

    /**
     * Retrieve and return the translation of the object type for plural object.
     *
     * @return plural translation of this object type
     */
    public String getTranslationPlural() {
        return Helper.getTranslation(messageKeyPlural);
    }

    /**
     * Returns the bean class indicated by the constant.
     *
     * @return the bean class
     */
    public Class<? extends BaseBean> getBeanClass() {
        return beanClass;
    }
}
