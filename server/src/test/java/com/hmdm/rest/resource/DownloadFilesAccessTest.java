/*
 * MDMesh: fork of Headwind MDM. Apache-2.0.
 */
package com.hmdm.rest.resource;

import com.hmdm.rest.resource.support.FilesConsoleAuth;
import com.hmdm.rest.resource.support.HostedFileSigner;
import com.hmdm.util.CryptoUtil;
import com.hmdm.util.HostedFileTokens;
import org.junit.Test;

import javax.servlet.http.HttpServletRequest;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.util.Collections;
import java.util.Map;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** Who may download from /files/* with files.protected on (the default) and off. */
public class DownloadFilesAccessTest {

    private static final String SECRET = "hash-secret";
    private static final String BASE = "https://mdm.example.com";

    private static DownloadFilesServlet servlet(boolean filesProtected, boolean secureEnrollment, boolean signedIn)
            throws Exception {
        FilesConsoleAuth auth = new FilesConsoleAuth(null, null) {
            @Override public boolean isSignedIn(HttpServletRequest req) { return signedIn; }
        };
        return new DownloadFilesServlet(null, null, Files.createTempDirectory("files").toString(), secureEnrollment,
                SECRET, filesProtected, auth);
    }

    private static HttpServletRequest request(Map<String, String> params, Map<String, String> headers) {
        return (HttpServletRequest) Proxy.newProxyInstance(DownloadFilesAccessTest.class.getClassLoader(),
                new Class<?>[]{HttpServletRequest.class}, (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "getParameter": return params.get(args[0]);
                        case "getHeader": return headers.get(args[0]);
                        case "getRequestURL": return new StringBuffer(BASE + "/files/x");
                        default: return null;
                    }
                });
    }

    private static HttpServletRequest anonymous() {
        return request(Collections.emptyMap(), Collections.emptyMap());
    }

    @Test
    public void anonymousDownloadsAreRefusedByDefault() throws Exception {
        assertFalse(servlet(true, false, false).allowed(anonymous(), "c1/secret-app.apk"));
    }

    @Test
    public void theProvisioningAgentApkStaysPublic() throws Exception {
        assertTrue(servlet(true, false, false).allowed(anonymous(), "agent.apk"));
        assertFalse(servlet(true, false, false).allowed(anonymous(), "sub/agent.apk"));
    }

    @Test
    public void aUrlSignedForTheAgentIsServed() throws Exception {
        HostedFileSigner signer = new HostedFileSigner("/unused", BASE, SECRET);
        String url = signer.sign(BASE + "/files/c1/app%20one.apk", System.currentTimeMillis());
        String token = url.substring(url.indexOf(HostedFileTokens.PARAM + "=") + HostedFileTokens.PARAM.length() + 1);
        DownloadFilesServlet s = servlet(true, false, false);
        HttpServletRequest req = request(Collections.singletonMap(HostedFileTokens.PARAM, token), Collections.emptyMap());
        assertTrue(s.allowed(req, "c1/app one.apk"));
        assertFalse("a token is bound to its file", s.allowed(req, "c1/other.apk"));
    }

    @Test
    public void anExpiredTokenIsRefused() throws Exception {
        String token = HostedFileTokens.token("app.apk", SECRET, System.currentTimeMillis() - 1);
        HttpServletRequest req = request(Collections.singletonMap(HostedFileTokens.PARAM, token), Collections.emptyMap());
        assertFalse(servlet(true, false, false).allowed(req, "app.apk"));
    }

    @Test
    public void aSignedInConsoleUserMayDownload() throws Exception {
        assertTrue(servlet(true, false, true).allowed(anonymous(), "c1/secret-app.apk"));
    }

    @Test
    public void theHeadwindLauncherSignatureStillWorks() throws Exception {
        String sig = CryptoUtil.getSHA1String(SECRET + "app.apk");
        DownloadFilesServlet s = servlet(true, false, false);
        assertTrue(s.allowed(request(Collections.emptyMap(), Collections.singletonMap("X-Request-Signature", sig)), "app.apk"));
        assertFalse(s.allowed(request(Collections.emptyMap(), Collections.singletonMap("X-Request-Signature", "00")), "app.apk"));
    }

    @Test
    public void filesProtectedOffKeepsTheOldBehaviour() throws Exception {
        assertTrue(servlet(false, false, false).allowed(anonymous(), "c1/secret-app.apk"));
        assertFalse("secure.enrollment still demands the signature", servlet(false, true, false).allowed(anonymous(), "app.apk"));
    }
}
