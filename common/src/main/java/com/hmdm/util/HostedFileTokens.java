/*
 * MDMesh: signed, expiring download tokens for hosted files.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *       http://www.apache.org/licenses/LICENSE-2.0
 */

package com.hmdm.util;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/**
 * <p>Capability tokens for {@code /files/*}. The server appends {@code ?mdmesh_sig=<expiresAt>.<hmac>} to a hosted-file
 * URL when it hands that URL to an enrolled device (an {@code app.install} command), and the download servlet accepts
 * the request when the token is valid for the requested path and has not expired. The device fetches the URL exactly as
 * given, so the agent needs no change (ADR-0009: the payload's {@code url} stays an opaque string).</p>
 *
 * <p>{@code hmac} is HMAC-SHA256 over {@code "mdmesh-files/v1\n" + expiresAt + "\n" + path}, keyed with
 * {@code hash.secret}, in lower-case hex. Unlike the Headwind launcher's {@code SHA1(secret + path)} header, it expires
 * and is not open to length extension.</p>
 */
public final class HostedFileTokens {

    /** The query parameter carrying the token. */
    public static final String PARAM = "mdmesh_sig";
    /** How long a delivered URL stays valid: longer than a delivered command lives (6 h), with room for retries. */
    public static final long DEFAULT_TTL_MS = 7L * 24L * 60L * 60L * 1000L;

    private HostedFileTokens() {
    }

    /** The token for {@code path} (as {@link HostedFiles#relativePath} gives it), or null without a secret. */
    public static String token(String path, String secret, long expiresAt) {
        if (path == null || secret == null || secret.isEmpty()) {
            return null;
        }
        return expiresAt + "." + hmac(secret, expiresAt, path);
    }

    /** {@code url} with the token for {@code path} appended (before any fragment), or {@code url} without a secret. */
    public static String sign(String url, String path, String secret, long expiresAt) {
        String token = token(path, secret, expiresAt);
        if (token == null) {
            return url;
        }
        int hash = url.indexOf('#');
        String base = hash >= 0 ? url.substring(0, hash) : url;
        String fragment = hash >= 0 ? url.substring(hash) : "";
        return base + (base.indexOf('?') >= 0 ? "&" : "?") + PARAM + "=" + token + fragment;
    }

    /** True when {@code token} was issued for {@code path} with this secret and has not expired at {@code now}. */
    public static boolean verify(String path, String token, String secret, long now) {
        if (path == null || token == null || secret == null || secret.isEmpty()) {
            return false;
        }
        int dot = token.indexOf('.');
        if (dot <= 0 || dot > 19) {
            return false;
        }
        long expiresAt;
        try {
            expiresAt = Long.parseLong(token.substring(0, dot));
        } catch (NumberFormatException e) {
            return false;
        }
        if (expiresAt < now) {
            return false;
        }
        byte[] expected = hmac(secret, expiresAt, path).getBytes(StandardCharsets.US_ASCII);
        byte[] presented = token.substring(dot + 1).toLowerCase(java.util.Locale.ROOT).getBytes(StandardCharsets.US_ASCII);
        return MessageDigest.isEqual(expected, presented);
    }

    private static String hmac(String secret, long expiresAt, String path) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            byte[] out = mac.doFinal(("mdmesh-files/v1\n" + expiresAt + "\n" + path).getBytes(StandardCharsets.UTF_8));
            return CryptoUtil.getLowerHexString(out);
        } catch (Exception e) {
            throw new IllegalStateException("HmacSHA256 unavailable", e);
        }
    }
}
