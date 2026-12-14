/*
 * MDMesh: fork of Headwind MDM. Apache-2.0.
 */
package com.hmdm.rest.resource.support;

import com.hmdm.persistence.UnsecureDAO;
import com.hmdm.persistence.domain.Settings;
import com.hmdm.persistence.domain.User;
import com.hmdm.persistence.domain.UserRole;
import com.hmdm.security.jwt.TokenProvider;
import org.junit.Test;

import javax.servlet.http.HttpServletRequest;
import java.lang.reflect.Proxy;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** /files/* download authorization by API JWT follows JWTFilter + AuthFilter: no forced-reset or 2FA accounts. */
public class FilesConsoleAuthTest {

    private static final String KEY = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"
            + "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";

    private static User user(boolean passwordReset) {
        User u = new User();
        u.setId(3);
        u.setLogin("api");
        u.setCustomerId(1);
        UserRole role = new UserRole();
        role.setId(2);
        u.setUserRole(role);
        u.setAuthToken("token-3");
        u.setPasswordReset(passwordReset);
        return u;
    }

    private static boolean allowed(boolean passwordReset) throws Exception {
        TokenProvider tokens = new TokenProvider(KEY, "3600", "3600");
        String jwt = tokens.createToken(user(false), false);
        UnsecureDAO dao = new UnsecureDAO(null, null, null, null, null, null, null, null, null, null, null, null, null,
                null, ".", 2, "com.hmdm.launcher") {
            @Override public User findByLoginOrEmail(String login) { return "api".equals(login) ? user(passwordReset) : null; }
            @Override public Settings getSettings(int customerId) { return new Settings(); }
        };
        HttpServletRequest req = (HttpServletRequest) Proxy.newProxyInstance(FilesConsoleAuthTest.class.getClassLoader(),
                new Class<?>[]{HttpServletRequest.class},
                (proxy, method, args) -> "getHeader".equals(method.getName()) && "Authorization".equals(args[0])
                        ? "Bearer " + jwt : null);
        return new FilesConsoleAuth(dao, tokens).isSignedIn(req);
    }

    @Test
    public void aValidJwtMayDownload() throws Exception {
        assertTrue(allowed(false));
    }

    @Test
    public void aJwtOfAnAccountInAForcedPasswordResetMayNot() throws Exception {
        assertFalse(allowed(true));
    }
}
