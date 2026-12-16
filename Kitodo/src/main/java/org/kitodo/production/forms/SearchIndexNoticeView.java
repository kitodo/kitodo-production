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

package org.kitodo.production.forms;

import java.text.MessageFormat;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;

import jakarta.enterprise.context.RequestScoped;
import jakarta.faces.application.FacesMessage;
import jakarta.faces.context.FacesContext;
import jakarta.inject.Named;

import org.kitodo.production.helper.Helper;
import org.kitodo.production.services.derivation.SearchIndexHealth;
import org.kitodo.production.services.derivation.SearchIndexHealthMonitor;

/**
 * Tells users on the list pages when search results may be incomplete, because
 * the search index has errors or is being updated. It is added again on every 
 * request. Status counts are cached and only updated after changes.
 */
@Named("SearchIndexNoticeView")
@RequestScoped
public class SearchIndexNoticeView {

    private final SearchIndexHealth health = SearchIndexHealthMonitor.getInstance().getCurrentHealth();

    private boolean added;

    /**
     * Adds the notice to the messages of the page, if search results may be
     * incomplete. Called before the page is rendered; adds it only once per
     * request.
     */
    public void addNoticeMessage() {
        FacesContext context = FacesContext.getCurrentInstance();
        if (added || Objects.isNull(context)) {
            return;
        }
        Locale locale = Objects.nonNull(context.getViewRoot()) ? context.getViewRoot().getLocale() : Locale.ENGLISH;
        Optional<String> notice = formatNotice(health, locale);
        if (notice.isPresent()) {
            context.addMessage(null, new FacesMessage(FacesMessage.SEVERITY_WARN, notice.get(), null));
            added = true;
        }
    }

    /**
     * Formats the notice. Errors need an administrator, so they are told before
     * an update in progress. The numbers are passed as numbers, so that the
     * messages can choose between singular and plural.
     *
     * @param health
     *            the counts
     * @param locale
     *            language of the user
     * @return the notice, or empty if there is nothing to tell
     */
    static Optional<String> formatNotice(SearchIndexHealth health, Locale locale) {
        if (health.hasErrors()) {
            return Optional.of(new MessageFormat(Helper.getString(locale, "searchIndex.errors"), locale)
                    .format(new Object[] {health.errorCount() }));
        }
        if (health.isUpdating()) {
            return Optional.of(new MessageFormat(Helper.getString(locale, "searchIndex.updating"), locale)
                    .format(new Object[] {health.getCurrentPercent() }));
        }
        return Optional.empty();
    }
}
