package com.hmdm.util;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

/**
 * Stored password format: a per-user salted PBKDF2 hash over the MD5 hex the clients send; the legacy
 * SHA1(MD5 + global salt) values keep verifying and are flagged for an upgrade at the next login.
 */
public class PasswordHashFormatTest {

    private static final String MD5 = CryptoUtil.getMD5String("correct horse"); // upper-case hex, as clients send

    @Test
    public void newHashesArePerUserSaltedPbkdf2() {
        String a = PasswordUtil.getHashFromMd5(MD5);
        String b = PasswordUtil.getHashFromMd5(MD5);
        assertTrue(a, a.startsWith("$pbkdf2-sha256$" + PasswordUtil.PBKDF2_ITERATIONS + "$"));
        assertNotEquals("a fresh salt per hash", a, b);
        assertTrue("fits users.password varchar(255)", a.length() < 255);
        assertFalse(a.contains(MD5));
    }

    @Test
    public void newHashesVerify() {
        String stored = PasswordUtil.getHashFromMd5(MD5);
        assertTrue(PasswordUtil.passwordMatch(MD5, stored));
        assertTrue("MD5 hex is case-insensitive", PasswordUtil.passwordMatch(MD5.toLowerCase(), stored));
        assertFalse(PasswordUtil.passwordMatch(CryptoUtil.getMD5String("wrong"), stored));
        assertFalse(PasswordUtil.passwordMatch(null, stored));
        assertFalse(PasswordUtil.passwordMatch(MD5, null));
        assertFalse(PasswordUtil.needsRehash(stored));
    }

    @Test
    public void legacyHashesStillVerifyAndAskForAnUpgrade() {
        String legacy = PasswordUtil.legacyHashFromMd5(MD5);
        assertEquals(40, legacy.length());
        assertTrue(PasswordUtil.passwordMatch(MD5, legacy));
        assertFalse(PasswordUtil.passwordMatch(CryptoUtil.getMD5String("wrong"), legacy));
        assertTrue(PasswordUtil.needsRehash(legacy));
        assertTrue(PasswordUtil.needsRehash(null));
    }

    @Test
    public void weakerIterationCountsAskForAnUpgrade() {
        String strong = PasswordUtil.getHashFromMd5(MD5);
        String weaker = strong.replace("$" + PasswordUtil.PBKDF2_ITERATIONS + "$", "$1000$");
        assertTrue(PasswordUtil.needsRehash(weaker));
    }

    @Test
    public void malformedStoredValuesNeverMatch() {
        for (String bad : new String[]{"$pbkdf2-sha256$", "$pbkdf2-sha256$x$y$z", "$pbkdf2-sha256$1000$!!$!!",
                "$pbkdf2-sha256$0$AAAA$AAAA", "$pbkdf2-sha256$99999999$AAAA$AAAA", "$pbkdf2-sha256$1000$AAAA$"}) {
            assertFalse(bad, PasswordUtil.passwordMatch(MD5, bad));
        }
    }

    @Test
    public void dummyVerifyNeverThrows() {
        PasswordUtil.dummyVerify(null);
        PasswordUtil.dummyVerify(MD5);
    }

    @Test
    public void aFailedLegacyCheckCostsAsMuchAsAFailedPbkdf2One() {
        String legacy = PasswordUtil.legacyHashFromMd5(MD5);
        long before = PasswordUtil.PBKDF2_RUNS.get();
        assertFalse(PasswordUtil.passwordMatch(CryptoUtil.getMD5String("wrong"), legacy));
        assertEquals("a wrong password against a legacy hash runs one PBKDF2, like an unknown login",
                1, PasswordUtil.PBKDF2_RUNS.get() - before);
        before = PasswordUtil.PBKDF2_RUNS.get();
        PasswordUtil.dummyVerify(MD5);
        assertEquals(1, PasswordUtil.PBKDF2_RUNS.get() - before);
        before = PasswordUtil.PBKDF2_RUNS.get();
        assertFalse(PasswordUtil.passwordMatch(CryptoUtil.getMD5String("wrong"), PasswordUtil.getHashFromMd5(MD5)));
        assertEquals("hash + failed check", 2, PasswordUtil.PBKDF2_RUNS.get() - before);
    }
}
