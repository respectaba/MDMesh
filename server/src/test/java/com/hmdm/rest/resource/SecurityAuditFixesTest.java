/*
 * MDMesh: fork of Headwind MDM. Apache-2.0.
 */
package com.hmdm.rest.resource;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.jaxrs.json.JacksonJaxbJsonProvider;
import com.hmdm.auth.HmdmAuthInterface;
import com.hmdm.auth.LocalAuth;
import com.hmdm.persistence.UnsecureDAO;
import com.hmdm.persistence.domain.User;
import com.hmdm.persistence.mapper.UserMapper;
import com.hmdm.rest.json.Response;
import com.hmdm.rest.json.UserCredentials;
import com.hmdm.util.BackgroundTaskRunnerService;
import com.hmdm.util.CryptoUtil;
import com.hmdm.util.PasswordUtil;
import org.junit.Test;

import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpSession;
import javax.ws.rs.GET;
import javax.ws.rs.POST;
import javax.ws.rs.Path;
import javax.ws.rs.WebApplicationException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/** Password storage upgrade, login throttling, session rotation, reset token rotation, impersonation verb. */
public class SecurityAuditFixesTest {

    private static final String MD5 = CryptoUtil.getMD5String("s3cret-pass");

    // ---- password hash upgrade on login ------------------------------------------------------------------------------

    @Test
    public void aLegacyHashIsRewrittenAsPbkdf2OnASuccessfulLogin() {
        List<Object[]> upgrades = new ArrayList<>();
        LocalAuth auth = new LocalAuth(dao(upgrades));
        User user = user(5, "legacy", legacyHash(MD5));

        assertTrue(auth.authenticate(user, MD5));

        assertEquals(1, upgrades.size());
        assertEquals(5, upgrades.get(0)[0]);
        assertEquals("only where the verified hash is still stored", legacyHash(MD5), upgrades.get(0)[1]);
        String newHash = (String) upgrades.get(0)[2];
        assertTrue(newHash, newHash.startsWith("$pbkdf2-sha256$"));
        assertTrue(PasswordUtil.passwordMatch(MD5, newHash));
        assertEquals(newHash, user.getPassword());
    }

    @Test
    public void aWrongPasswordOrACurrentHashIsNotRewritten() {
        List<Object[]> upgrades = new ArrayList<>();
        LocalAuth auth = new LocalAuth(dao(upgrades));
        assertFalse(auth.authenticate(user(6, "legacy2", legacyHash(MD5)), CryptoUtil.getMD5String("nope")));
        assertTrue(auth.authenticate(user(7, "modern", PasswordUtil.getHashFromMd5(MD5)), MD5));
        assertTrue(upgrades.isEmpty());
    }

    // ---- login throttling + session rotation (/rest/public/auth/login) ------------------------------------------------

    @Test
    public void repeatedFailuresAreRefusedWith429WithoutSleeping() {
        String login = "victim-" + UUID.randomUUID();
        AuthResource resource = authResource(user(8, login, PasswordUtil.getHashFromMd5(MD5)));
        long start = System.currentTimeMillis();
        for (int i = 0; i < 5; i++) {
            assertEquals(Response.ResponseStatus.ERROR, resource.login(credentials(login, "WRONG"), request(null, null)).getStatus());
        }
        try {
            resource.login(credentials(login, MD5), request(null, null));
            fail("expected 429");
        } catch (WebApplicationException e) {
            assertEquals(429, e.getResponse().getStatus());
            assertNotNull(e.getResponse().getHeaderString("Retry-After"));
        }
        assertTrue("no Thread.sleep per attempt", System.currentTimeMillis() - start < 4000);
    }

    @Test
    public void unknownLoginsAreCountedToo() {
        String login = "ghost-" + UUID.randomUUID();
        AuthResource resource = authResource(null);
        for (int i = 0; i < 5; i++) {
            resource.login(credentials(login, MD5), request(null, null));
        }
        try {
            resource.login(credentials(login, MD5), request(null, null));
            fail("expected 429");
        } catch (WebApplicationException e) {
            assertEquals(429, e.getResponse().getStatus());
        }
    }

    @Test
    public void loginIssuesANewSession() {
        String login = "rotate-" + UUID.randomUUID();
        AuthResource resource = authResource(user(9, login, PasswordUtil.getHashFromMd5(MD5)));
        List<String> events = new ArrayList<>();
        HttpSession old = session("old", events);
        HttpSession fresh = session("fresh", events);

        Response r = resource.login(credentials(login, MD5), request(old, fresh));

        assertEquals(Response.ResponseStatus.OK, r.getStatus());
        assertTrue(events.toString(), events.contains("old:invalidate"));
        assertTrue(events.toString(), events.contains("fresh:setAttribute"));
        assertFalse(events.toString(), events.contains("old:setAttribute"));
    }

    @Test
    public void theJwtLoginIsThrottledToo() {
        String login = "api-" + UUID.randomUUID();
        UnsecureDAO dao = new UnsecureDAO(null, null, null, null, null, null, null, null, null, null, null, null, null,
                null, "unused", 2, null) {
            @Override public User findByLoginOrEmail(String l) { return null; }
        };
        com.hmdm.security.jwt.rest.JWTAuthResource jwt = new com.hmdm.security.jwt.rest.JWTAuthResource(null, dao, null, null);
        for (int i = 0; i < 5; i++) {
            assertEquals(401, jwt.login(credentials(login, MD5), request(null, null)).getStatus());
        }
        javax.ws.rs.core.Response r = jwt.login(credentials(login, MD5), request(null, null));
        assertEquals(429, r.getStatus());
        assertNotNull(r.getHeaderString("Retry-After"));
    }

    // ---- password reset rotates the auth token -----------------------------------------------------------------------

    @Test
    public void aPasswordResetRotatesTheAuthToken() {
        User stored = user(11, "resetme", legacyHash(MD5));
        stored.setAuthToken("old-token");
        stored.setPasswordResetToken("reset-token");
        List<User> written = new ArrayList<>();
        UnsecureDAO dao = new UnsecureDAO(null, null, null, null, null, null, null, null, null, null, null, null, null,
                null, "unused", 2, null) {
            @Override public User findByPasswordResetToken(String token) {
                return "reset-token".equals(token) ? stored : null;
            }
            @Override public void setUserNewPasswordUnsecure(User user) {
                written.add(user);
            }
        };
        User body = new User();
        body.setPasswordResetToken("reset-token");
        body.setNewPassword(CryptoUtil.getMD5String("new-pass"));

        Response r = new PasswordResetResource(null, dao, null, "https://mdm.example.com").updatePassword(body);

        assertEquals(Response.ResponseStatus.OK, r.getStatus());
        assertEquals(1, written.size());
        assertNotNull(written.get(0).getAuthToken());
        assertNotEquals("old sessions and JWTs stop working", "old-token", written.get(0).getAuthToken());
        assertNull(written.get(0).getPasswordResetToken());
        assertTrue(PasswordUtil.passwordMatch(CryptoUtil.getMD5String("new-pass"), written.get(0).getNewPassword()));
    }

    // ---- user record responses ---------------------------------------------------------------------------------------

    @Test
    public void userResponsesCarryNoSecretsWithTheRealJsonProvider() throws Exception {
        User u = user(12, "someone", legacyHash(MD5));
        u.setAuthToken("token-abc");
        u.setTwoFactorSecret("totp-abc");
        u.setPasswordResetToken("reset-abc");
        u.setUserRole(new com.hmdm.persistence.domain.UserRole());
        ObjectMapper jersey = new JacksonJaxbJsonProvider().locateMapper(User.class, javax.ws.rs.core.MediaType.APPLICATION_JSON_TYPE);
        String json = jersey.writeValueAsString(UserResource.withoutSecrets(u));
        for (String s : new String[]{"token-abc", "totp-abc", "reset-abc", "authToken", "twoFactorSecret", "password\""}) {
            assertFalse(s + " in " + json, json.contains(s));
        }
        assertNull(u.getAuthToken());
        assertNull(u.getTwoFactorSecret());
    }

    @Test
    public void impersonationIsAPostNotAGet() throws Exception {
        for (Class<?> c : new Class<?>[]{UserResource.class, CustomerResource.class}) {
            boolean found = false;
            for (Method m : c.getDeclaredMethods()) {
                Path p = m.getAnnotation(Path.class);
                if (p != null && p.value().startsWith("/impersonate/")) {
                    found = true;
                    assertNotNull(c + " impersonate must be POST", m.getAnnotation(POST.class));
                    assertNull(c + " impersonate must not be GET", m.getAnnotation(GET.class));
                }
            }
            assertTrue(c.getName(), found);
        }
    }

    // ---- helpers -----------------------------------------------------------------------------------------------------

    private static String legacyHash(String md5) {
        return CryptoUtil.getSHA1String(md5 + "5YdSYHyg2U");
    }

    private static User user(int id, String login, String hash) {
        User u = new User();
        u.setId(id);
        u.setLogin(login);
        u.setCustomerId(1);
        u.setPassword(hash);
        u.setAuthToken("token-" + id);
        return u;
    }

    private static UserCredentials credentials(String login, String password) {
        UserCredentials c = new UserCredentials();
        c.setLogin(login);
        c.setPassword(password);
        return c;
    }

    private static UnsecureDAO dao(List<Object[]> upgrades) {
        UserMapper mapper = (UserMapper) Proxy.newProxyInstance(SecurityAuditFixesTest.class.getClassLoader(),
                new Class<?>[]{UserMapper.class}, (proxy, method, args) -> {
                    if ("upgradePasswordHash".equals(method.getName())) {
                        upgrades.add(args);
                        return 1;
                    }
                    return null;
                });
        return new UnsecureDAO(null, mapper, null, null, null, null, null, null, null, null, null, null, null, null,
                "unused", 2, null);
    }

    private static AuthResource authResource(User known) {
        UnsecureDAO dao = new UnsecureDAO(null, null, null, null, null, null, null, null, null, null, null, null, null,
                null, "unused", 2, null) {
            @Override public boolean isSingleCustomer() { return true; }
            @Override public com.hmdm.persistence.domain.Settings getSettings(int customerId) { return null; }
        };
        HmdmAuthInterface engine = new HmdmAuthInterface() {
            @Override public User findUser(String login) {
                return known != null && known.getLogin().equals(login) ? known : null;
            }
            @Override public boolean authenticate(User user, String password) {
                return PasswordUtil.passwordMatch(password, user.getPassword());
            }
        };
        BackgroundTaskRunnerService runner = new BackgroundTaskRunnerService() {
            @Override public void submitTask(Runnable task) { }
        };
        return new AuthResource(dao, null, dao, runner, null, null, false, false, engine);
    }

    private static HttpSession session(String name, List<String> events) {
        Map<String, Object> attrs = new HashMap<>();
        return (HttpSession) Proxy.newProxyInstance(SecurityAuditFixesTest.class.getClassLoader(),
                new Class<?>[]{HttpSession.class}, (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "invalidate": events.add(name + ":invalidate"); return null;
                        case "setAttribute": events.add(name + ":setAttribute"); attrs.put((String) args[0], args[1]); return null;
                        case "getAttribute": return attrs.get(args[0]);
                        default: return null;
                    }
                });
    }

    /** A request whose getSession(false) is {@code existing} and getSession()/getSession(true) is {@code created}. */
    private static HttpServletRequest request(HttpSession existing, HttpSession created) {
        HttpSession[] current = {existing};
        return (HttpServletRequest) Proxy.newProxyInstance(SecurityAuditFixesTest.class.getClassLoader(),
                new Class<?>[]{HttpServletRequest.class}, (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "getRemoteAddr": return "127.0.0.1";
                        case "getSession":
                            boolean create = args == null || (Boolean) args[0];
                            if (current[0] == existing && existing != null && !create) return existing;
                            if (!create) return current[0];
                            current[0] = created;
                            return created;
                        default: return null;
                    }
                });
    }
}
