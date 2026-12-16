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

package org.kitodo.production.security;

import java.io.IOException;
import java.util.Arrays;
import java.util.Objects;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.kitodo.data.database.exceptions.DAOException;
import org.kitodo.production.controller.SessionClientController;
import org.kitodo.production.services.derivation.DerivationService;
import org.springframework.security.core.Authentication;
import org.springframework.security.web.DefaultRedirectStrategy;
import org.springframework.security.web.RedirectStrategy;
import org.springframework.security.web.authentication.AuthenticationSuccessHandler;
import org.springframework.security.web.savedrequest.DefaultSavedRequest;
import org.springframework.stereotype.Component;

@Component
public class CustomLoginSuccessHandler implements AuthenticationSuccessHandler {

    private static final Logger logger = LogManager.getLogger(CustomLoginSuccessHandler.class);
    private static final String DESKTOP_LANDING_PAGE = "/pages/desktop";
    private static final String EMPTY_LANDING_PAGE = "/pages/checks";
    private static final String SAVED_REQUEST = "SPRING_SECURITY_SAVED_REQUEST";
    private static final String OMNIFACES_EVENT = "omnifaces.event";
    private final RedirectStrategy redirectStrategy = new DefaultRedirectStrategy();

    @Override
    public void onAuthenticationSuccess(HttpServletRequest httpServletRequest, HttpServletResponse httpServletResponse,
                                        Authentication authentication) throws IOException {

        SessionClientController controller = new SessionClientController();
        if (isDerivationDataIncomplete() || (controller.getAvailableClientsOfCurrentUser().size() > 1
                && Objects.isNull(controller.getDefaultClientOfCurrentUser()))) {
            // redirect to empty landing page, where dialogs are displayed depending on both checks,
            // or from where users who can edit the derivation data are sent to the system page
            redirectStrategy.sendRedirect(httpServletRequest, httpServletResponse, EMPTY_LANDING_PAGE);
        } else {
            if (Objects.nonNull(httpServletRequest.getSession())) {
                // calling showClientSelectDialog automatically sets the only one available client here
                controller.showClientSelectDialog();
                redirectStrategy.sendRedirect(httpServletRequest, httpServletResponse,
                        getOriginalRequest(httpServletRequest.getSession().getAttribute(SAVED_REQUEST)));
            }
        }
    }

    /**
     * Returns whether more derived rows are missing than allowed at login, see
     * {@link DerivationService#hasMoreMissingRowsThanAllowedAtLogin()}. Then
     * users who can edit the derivation data are sent to the derivation data tab of the
     * system page after login, and all others cannot continue until the rows have
     * been built, unless {@code derivation.login.blockUsers} is switched off. If the check fails, nobody is held
     * up.
     *
     * @return whether more derived rows are missing than allowed at login
     */
    public static boolean isDerivationDataIncomplete() {
        try {
            return DerivationService.getInstance().hasMoreMissingRowsThanAllowedAtLogin();
        } catch (DAOException | RuntimeException e) {
            logger.warn("Cannot check whether derivation data is missing: {}", e.getMessage());
            return false;
        }
    }

    /**
     * Determine the original request URI from a given 'savedRequest' object and return it. If the object is null or
     * does not contain a saved request URI, return a default landing page URI instead.
     *
     * @param savedRequest object containing the previous request object
     *
     * @return the URI of the previous request or a default URI as String
     */
    public static String getOriginalRequest(Object savedRequest) {
        String redirect = DESKTOP_LANDING_PAGE;
        if (savedRequest instanceof DefaultSavedRequest request) {
            if (Objects.nonNull(request.getServletPath()) && !request.getServletPath().isEmpty()
                    && (!request.getParameterMap().containsKey(OMNIFACES_EVENT)
                    || Arrays.stream(request.getParameterMap().get(OMNIFACES_EVENT)).noneMatch("unload"::equals))) {
                redirect = request.getServletPath();
                if (Objects.nonNull(request.getQueryString()) && !request.getQueryString().isEmpty()) {
                    redirect = redirect + "?" + request.getQueryString();
                }
            }
        }
        return redirect;
    }

    /**
     * Return String constant containing the session attribute parameter name for saved requests.
     *
     * @return saved requests session attribute parameter string constant
     */
    public static String getSavedRequestString() {
        return SAVED_REQUEST;
    }
}
