package com.hmdm.util;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class HostedFileTokensTest {

    private static final String SECRET = "hash-secret";
    private static final long NOW = 1_800_000_000_000L;

    private static String tokenOf(String signedUrl) {
        int i = signedUrl.indexOf(HostedFileTokens.PARAM + "=");
        String t = signedUrl.substring(i + HostedFileTokens.PARAM.length() + 1);
        int end = t.indexOf('#');
        return end < 0 ? t : t.substring(0, end);
    }

    @Test
    public void aSignedUrlVerifiesForItsPathUntilItExpires() {
        String url = HostedFileTokens.sign("https://mdm.example.com/files/app.apk", "app.apk", SECRET, NOW + 1000);
        assertTrue(url, url.startsWith("https://mdm.example.com/files/app.apk?mdmesh_sig="));
        String token = tokenOf(url);
        assertTrue(HostedFileTokens.verify("app.apk", token, SECRET, NOW));
        assertTrue("hex case does not matter", HostedFileTokens.verify("app.apk", token.toUpperCase(), SECRET, NOW));
        assertFalse("expired", HostedFileTokens.verify("app.apk", token, SECRET, NOW + 1001));
        assertFalse("another file", HostedFileTokens.verify("other.apk", token, SECRET, NOW));
        assertFalse("another secret", HostedFileTokens.verify("app.apk", token, "other", NOW));
        String forged = (NOW + 999_999) + token.substring(token.indexOf('.'));
        assertFalse("a moved expiry", HostedFileTokens.verify("app.apk", forged, SECRET, NOW));
    }

    @Test
    public void malformedTokensAreRefused() {
        for (String bad : new String[]{null, "", ".", "abc", "123", "123.", ".abc", "x.y", "99999999999999999999.ab"}) {
            assertFalse(String.valueOf(bad), HostedFileTokens.verify("app.apk", bad, SECRET, NOW));
        }
        assertFalse(HostedFileTokens.verify("app.apk", HostedFileTokens.token("app.apk", SECRET, NOW + 5), null, NOW));
    }

    @Test
    public void existingQueryAndFragmentAreKept() {
        String url = HostedFileTokens.sign("https://h/files/a.apk?v=2#frag", "a.apk", SECRET, NOW);
        assertTrue(url, url.startsWith("https://h/files/a.apk?v=2&mdmesh_sig="));
        assertTrue(url, url.endsWith("#frag"));
    }

    @Test
    public void noSecretMeansNoSignature() {
        assertEquals("https://h/files/a.apk", HostedFileTokens.sign("https://h/files/a.apk", "a.apk", "", NOW));
        assertNull(HostedFileTokens.token("a.apk", null, NOW));
    }

    @Test
    public void relativePathMatchesWhatTheServletDecodes() {
        HostedFiles h = new HostedFiles("/nonexistent", "https://mdm.example.com/");
        assertEquals("a b.apk", h.relativePath("https://mdm.example.com/files/a%20b.apk?x=1"));
        assertEquals("c1/app.apk", h.relativePath("https://mdm.example.com/files/c1/app.apk"));
        assertNull(h.relativePath("https://cdn.example.com/files/app.apk"));
        assertNull(h.relativePath("https://mdm.example.com/files/"));
        assertNull(h.relativePath(null));
    }
}
