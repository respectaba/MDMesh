package com.hmdm.security;

import org.junit.Test;

import java.util.concurrent.atomic.AtomicLong;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class LoginThrottleTest {

    private final AtomicLong now = new AtomicLong(1_000_000L);
    private final LoginThrottle throttle = new LoginThrottle(now::get);

    @Test
    public void anAccountIsLockedAfterRepeatedFailuresWithGrowingBackoff() {
        for (int i = 0; i < LoginThrottle.ACCOUNT_FREE_FAILURES - 1; i++) {
            throttle.recordFailure(null, "admin");
            assertEquals("no lock yet after " + (i + 1), 0, throttle.retryAfterSeconds(null, "admin"));
        }
        throttle.recordFailure(null, "admin");
        assertEquals(30, throttle.retryAfterSeconds(null, "Admin "));
        throttle.recordFailure(null, "admin");
        assertEquals("doubles", 60, throttle.retryAfterSeconds(null, "admin"));
        for (int i = 0; i < 20; i++) {
            throttle.recordFailure(null, "admin");
        }
        assertEquals("capped", LoginThrottle.ACCOUNT_MAX_LOCK_MS / 1000, throttle.retryAfterSeconds(null, "admin"));
        assertEquals("other accounts are not affected", 0, throttle.retryAfterSeconds(null, "someone"));
        now.addAndGet(LoginThrottle.ACCOUNT_MAX_LOCK_MS);
        assertEquals("the lock ends", 0, throttle.retryAfterSeconds(null, "admin"));
    }

    @Test
    public void aSuccessfulLoginClearsTheAccount() {
        for (int i = 0; i < LoginThrottle.ACCOUNT_FREE_FAILURES - 1; i++) {
            throttle.recordFailure(null, "admin");
        }
        throttle.recordSuccess("admin");
        throttle.recordFailure(null, "admin");
        assertEquals(0, throttle.retryAfterSeconds(null, "admin"));
    }

    @Test
    public void aPublicAddressIsBlockedAfterManyFailuresAcrossAccounts() {
        for (int i = 0; i < LoginThrottle.IP_MAX_FAILURES; i++) {
            throttle.recordFailure("203.0.113.7", "user" + i);
        }
        long wait = throttle.retryAfterSeconds("203.0.113.7", "fresh-account");
        assertTrue(String.valueOf(wait), wait > 0 && wait <= LoginThrottle.IP_WINDOW_MS / 1000);
        assertEquals("another address is not", 0, throttle.retryAfterSeconds("198.51.100.1", "fresh-account"));
        now.addAndGet(LoginThrottle.IP_WINDOW_MS);
        assertEquals("the window ends", 0, throttle.retryAfterSeconds("203.0.113.7", "fresh-account"));
    }

    @Test
    public void sharedProxyAddressesAreNotCounted() {
        assertFalse(LoginThrottle.isPublic("127.0.0.1"));
        assertFalse(LoginThrottle.isPublic("10.1.2.3"));
        assertFalse(LoginThrottle.isPublic("172.18.0.5"));
        assertFalse(LoginThrottle.isPublic("192.168.1.1"));
        assertFalse(LoginThrottle.isPublic("100.64.0.1"));
        assertFalse(LoginThrottle.isPublic("::1"));
        assertFalse(LoginThrottle.isPublic("fd00::1"));
        assertFalse(LoginThrottle.isPublic("example.com"));
        assertFalse(LoginThrottle.isPublic(null));
        assertTrue(LoginThrottle.isPublic("203.0.113.7"));
        assertTrue(LoginThrottle.isPublic("2001:db8::1"));
    }

    @Test
    public void memoryStaysBoundedUnderASpray() {
        for (int i = 0; i < LoginThrottle.SWEEP_THRESHOLD + 500; i++) {
            throttle.recordFailure(null, "spray" + i);
        }
        now.addAndGet(LoginThrottle.ACCOUNT_MAX_LOCK_MS * 2);
        throttle.recordFailure(null, "one-more");
        assertTrue(String.valueOf(throttle.trackedKeys()), throttle.trackedKeys() < 10);
    }

    @Test
    public void oversizedLoginsAreNotTracked() {
        StringBuilder big = new StringBuilder();
        for (int i = 0; i < 300; i++) big.append('x');
        for (int i = 0; i < 100; i++) {
            throttle.recordFailure(null, big.toString() + i);
        }
        assertEquals(0, throttle.trackedKeys());
    }

    @Test
    public void distinctLoginsInsideTheWindowStayBounded() {
        // A spray from a private peer (no per-address limit): every entry is still live, so the sweep removes nothing.
        for (int i = 0; i < LoginThrottle.MAX_TRACKED * 2; i++) {
            throttle.recordFailure(null, "spray" + i);
            now.incrementAndGet();
        }
        assertTrue(String.valueOf(throttle.trackedKeys()), throttle.trackedKeys() <= LoginThrottle.MAX_TRACKED);
        // The newest entries survive: the most recent account still counts its failures.
        String recent = "spray" + (LoginThrottle.MAX_TRACKED * 2 - 1);
        for (int i = 0; i < LoginThrottle.ACCOUNT_FREE_FAILURES; i++) {
            throttle.recordFailure(null, recent);
        }
        assertTrue(throttle.retryAfterSeconds(null, recent) > 0);
    }
}
