/*
 * MDMesh: is a /files/* request from a signed-in console user or API client?
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *       http://www.apache.org/licenses/LICENSE-2.0
 */

package com.hmdm.rest.resource.support;

import com.hmdm.persistence.UnsecureDAO;
import com.hmdm.persistence.domain.User;
import com.hmdm.rest.filter.AuthFilter;
import com.hmdm.security.jwt.TokenProvider;

import javax.inject.Inject;
import javax.inject.Singleton;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpSession;

/**
 * The same checks {@link AuthFilter} and the JWT filter make on {@code /rest/private/*}, for the download servlet: a
 * console session that finished any two-factor step, whose user still exists, is not in a forced password reset, and
 * still holds the account's current auth token; or a valid API JWT with the current auth token, on an account that
 * is not in a forced password reset and does not require two-factor authentication.
 */
@Singleton
public class FilesConsoleAuth {

    private final UnsecureDAO userDAO;
    private final TokenProvider tokenProvider;

    @Inject
    public FilesConsoleAuth(UnsecureDAO userDAO, TokenProvider tokenProvider) {
        this.userDAO = userDAO;
        this.tokenProvider = tokenProvider;
    }

    public boolean isSignedIn(HttpServletRequest req) {
        try {
            return sessionUser(req) || jwtUser(req);
        } catch (RuntimeException e) {
            return false;
        }
    }

    private boolean sessionUser(HttpServletRequest req) {
        HttpSession session = req.getSession(false);
        if (session == null || session.getAttribute(AuthFilter.twoFactorNeeded) != null) {
            return false;
        }
        Object credentials = session.getAttribute(AuthFilter.sessionCredentials);
        if (!(credentials instanceof User)) {
            return false;
        }
        User sessionUser = (User) credentials;
        User dbUser = sessionUser.getLogin() == null ? null : userDAO.findByLoginOrEmail(sessionUser.getLogin());
        return dbUser != null && dbUser.getId() != null && dbUser.getId().equals(sessionUser.getId())
                && !dbUser.isPasswordReset() && dbUser.getAuthToken() != null
                && dbUser.getAuthToken().equals(sessionUser.getAuthToken());
    }

    private boolean jwtUser(HttpServletRequest req) {
        String header = req.getHeader("Authorization");
        if (tokenProvider == null || header == null || !header.startsWith("Bearer ")) {
            return false;
        }
        String jwt = header.substring(7).trim();
        User authUser = jwt.isEmpty() ? null : tokenProvider.userForValidToken(jwt);
        User dbUser = authUser == null ? null : userDAO.findByLoginOrEmail(authUser.getLogin());
        // As AuthFilter: an account in a forced password reset may do nothing but reset it.
        return dbUser != null && !dbUser.isPasswordReset() && dbUser.getAuthToken() != null
                && dbUser.getAuthToken().equals(authUser.getAuthToken()) && !userDAO.isTwoFactorRequired(dbUser);
    }
}
