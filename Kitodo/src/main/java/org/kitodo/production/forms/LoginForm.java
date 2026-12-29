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

import java.io.IOException;
import java.io.Serializable;
import java.util.Objects;

import jakarta.enterprise.context.SessionScoped;
import jakarta.faces.context.ExternalContext;
import jakarta.faces.context.FacesContext;
import jakarta.inject.Named;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.kitodo.config.ConfigCore;
import org.kitodo.config.enums.ParameterCore;
import org.kitodo.data.database.beans.User;
import org.kitodo.data.database.exceptions.DAOException;
import org.kitodo.production.controller.SessionClientController;
import org.kitodo.production.helper.Helper;
import org.kitodo.production.security.CustomLoginSuccessHandler;
import org.kitodo.production.services.ServiceManager;
import org.kitodo.production.services.derivation.DerivationService;
import org.kitodo.production.services.derivation.DerivationServicePhase;
import org.kitodo.production.services.security.SecurityAccessService;
import org.primefaces.PrimeFaces;

@Named("LoginForm")
@SessionScoped
public class LoginForm implements Serializable {
    private static final Logger logger = LogManager.getLogger(LoginForm.class);
    private User loggedUser;
    private boolean firstVisit = true;
    private static final String DESKTOP_VIEW = "desktop";
    private static final String SYSTEM_PAGE_TAB = "system?tabIndex=";

    /**
     * Gets current authenticated User.
     *
     * @return The user object or null if no user is authenticated.
     */
    public User getLoggedUser() {
        if (Objects.isNull(loggedUser)) {
            this.loggedUser = ServiceManager.getUserService().getAuthenticatedUser();
        }
        return this.loggedUser;
    }

    public void setLoggedUser(User myClass) {
        this.loggedUser = myClass;
    }

    /**
     * Check if user is already logged im.
     *
     * @return true or false
     */
    public boolean isAlreadyLoggedIn() {
        return false;
    }

    /**
     * Checks and returns whether this is the first time the user visits a Kitodo
     * page in the current session or not. Makes use of the fact that "LoginForm" is
     * a SessionScoped bean.
     *
     * @return whether this is the users first visit to Kitodo during the current
     *         session or not
     */
    public boolean isFirstVisit() {
        boolean visit = firstVisit;
        if (firstVisit) {
            firstVisit = false;
        }
        return visit;
    }

    /**
     * Redirect to desktop if user is already logged in.
     *
     * @return path to desktop
     */
    public String redirectToDesktop() {
        if (Objects.nonNull(this.loggedUser)) {
            return "desktop";
        } else {
            return "login";
        }
    }

    /**
     * Checks if too many derived rows are missing and if the user has multiple clients, and displays the
     * corresponding dialogs. While more derived rows are missing than allowed at login, users who can edit the
     * derivation data are redirected to the derivation data tab of the system page, and all other users cannot
     * continue, unless holding them up is switched off with {@code derivation.login.blockUsers}.
     */
    public void performPostLoginChecks() throws DAOException, IOException {
        ExternalContext context = FacesContext.getCurrentInstance().getExternalContext();
        SessionClientController controller = new SessionClientController();
        PrimeFaces.current().executeScript("PF('indexWarningDialog').hide();");

        if (ServiceManager.getSecurityAccessService().hasAuthorityToEditIndex()) {
            if (isWaitingForClientSelection(controller)) {
                return;
            }
            if (CustomLoginSuccessHandler.isDerivationDataIncomplete()) {
                context.redirect(SYSTEM_PAGE_TAB + determineDerivationTab());
            } else {
                redirect(context);
            }
        } else {
            if (ConfigCore.getBooleanParameterOrDefaultValue(ParameterCore.DERIVATION_LOGIN_BLOCK_USERS)
                    && CustomLoginSuccessHandler.isDerivationDataIncomplete()) {
                PrimeFaces.current().executeScript("PF('indexWarningDialog').show();");
            } else if (!isWaitingForClientSelection(controller)) {
                redirect(context);
            }
        }
    }

    /**
     * Sets the session client of a user with multiple clients who has none yet: without asking to the default
     * client of the user, or else by displaying the client selection dialog. Only in the latter case, the user
     * stays on the page.
     *
     * @return whether the client selection dialog is displayed, so that the user must not be redirected
     */
    private static boolean isWaitingForClientSelection(SessionClientController controller) {
        if (controller.getAvailableClientsOfCurrentUser().size() > 1
                && Objects.isNull(controller.getCurrentSessionClient())) {
            controller.showClientSelectDialog();
            return Objects.isNull(controller.getCurrentSessionClient());
        }
        return false;
    }

    /**
     * Returns whether the background service is building derivation data right now. Then the dialog that holds up
     * users while too many derived rows are missing tells them to come back later, otherwise to inform an administrator.
     *
     * @return whether a job for derivation data is running
     */
    public boolean isDerivationJobRunning() {
        return DerivationService.getInstance().getPhase() == DerivationServicePhase.RUNNING;
    }

    /**
     * Write the original error message to the log files and return a save generic error message to the user.
     * @param errorMessage the original error message
     * @return the generic error message presented to the user
     */
    public String getGenericErrorMessage(String errorMessage) {
        logger.error(errorMessage);
        return Helper.getTranslation("loginBadCredentials");
    }

    private void redirect(ExternalContext context) throws IOException {
        String originalRequest = CustomLoginSuccessHandler.getOriginalRequest(context.getSessionMap()
                .get(CustomLoginSuccessHandler.getSavedRequestString()));
        if (originalRequest.isEmpty() || originalRequest.contains("login")) {
            context.redirect(DESKTOP_VIEW);
        } else {
            context.redirect(context.getRequestContextPath() + originalRequest);
        }
    }

    /**
     * Returns the index of the derivation data tab on the system page. Tabs the user
     * may not see are not rendered and do not count.
     */
    private static int determineDerivationTab() {
        SecurityAccessService securityAccessService = ServiceManager.getSecurityAccessService();
        int derivationTabIndex = 2;
        if (!securityAccessService.hasAuthorityToViewTermsPage()) {
            derivationTabIndex -= 1;
        }
        if (!securityAccessService.hasAuthorityToViewTaskManagerPage()) {
            derivationTabIndex -= 1;
        }
        return derivationTabIndex;
    }
}
