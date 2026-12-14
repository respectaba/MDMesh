package com.hmdm.util;

import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Locale;
import java.util.Random;

public class PasswordUtil {
    public static final int PASS_STRENGTH_NONE = 0;
    public static final int PASS_STRENGTH_ALPHADIGIT = 1;
    public static final int PASS_STRENGTH_SPECIAL = 2;

    // SecureRandom: this generator feeds passwords, authTokens (session/JWT binding) and password-reset tokens.
    private static final Random random = new SecureRandom();

    private static final String PASS_CHARS = "0123456789abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ_-.,!#$%()=+;*/";
    private static int DIGIT_START = 0;
    private static int DIGIT_END = 9;
    private static int ALPHA_LOWER_START = 10;
    private static int ALPHA_LOWER_END = 35;
    private static int ALPHA_CAPS_START = 36;
    private static int ALPHA_CAPS_END = 61;
    private static int ALPHA_CHAR_START = 62;
    private static int ALPHA_CHAR_END = 76;

    /** The global salt of the legacy {@code SHA1(MD5(pw) + salt)} format. Still read, never written. */
    private static final String PASS_SALT = "5YdSYHyg2U";

    /**
     * Prefix of the current format: {@code $pbkdf2-sha256$<iterations>$<salt>$<hash>} (salt and hash base64 without
     * padding). The input is the MD5 hex the console and the JWT login send (the wire format is unchanged), so the slow
     * per-user salted hash wraps that value.
     */
    static final String PBKDF2_PREFIX = "$pbkdf2-sha256$";
    /** OWASP's figure for PBKDF2-HMAC-SHA256. Stored in each hash, so it can be raised later (see {@link #needsRehash}). */
    static final int PBKDF2_ITERATIONS = 310000;
    private static final int SALT_BYTES = 16;
    private static final int HASH_BYTES = 32;
    /** PBKDF2 derivations run so far (declared before DUMMY_HASH, which runs one; tests check that every failed check pays for one). */
    static final java.util.concurrent.atomic.AtomicLong PBKDF2_RUNS = new java.util.concurrent.atomic.AtomicLong();

    /** A fixed, valid hash that no input matches, verified when a login names no user (equal timing). */
    private static final String DUMMY_HASH = pbkdf2Hash("not-a-password", new byte[SALT_BYTES], PBKDF2_ITERATIONS);

    public static String getHashFromRaw(String password) {
        String md5 = CryptoUtil.getMD5String(password);
        return getHashFromMd5(md5);
    }

    /** The stored form of a password given as its MD5 hex: a fresh per-user salted PBKDF2 hash. */
    public static String getHashFromMd5(String md5) {
        byte[] salt = new byte[SALT_BYTES];
        random.nextBytes(salt);
        return pbkdf2Hash(normalizeMd5(md5), salt, PBKDF2_ITERATIONS);
    }

    /** The legacy stored form, {@code SHA1(MD5(pw) + global salt)}: only to verify accounts not upgraded yet. */
    static String legacyHashFromMd5(String md5) {
        return CryptoUtil.getSHA1String(md5 + PASS_SALT);
    }

    /**
     * True when {@code enteredPass} (the MD5 hex of the password) matches the stored {@code dbPass}, in the current
     * format or the legacy one.
     */
    public static boolean passwordMatch(String enteredPass, String dbPass) {
        if (enteredPass == null || dbPass == null) {
            return false;
        }
        if (dbPass.startsWith(PBKDF2_PREFIX)) {
            return pbkdf2Matches(normalizeMd5(enteredPass), dbPass);
        }
        if (legacyHashFromMd5(enteredPass).equalsIgnoreCase(dbPass)) {
            return true;
        }
        // A failed legacy check would otherwise be far cheaper than a failed PBKDF2 one (and than the dummy check run
        // for an unknown login), so its timing would tell a not-yet-migrated account apart: spend the same.
        dummyVerify(enteredPass);
        return false;
    }

    /** True when {@code dbPass} should be rewritten in the current format after a successful login. */
    public static boolean needsRehash(String dbPass) {
        if (dbPass == null || !dbPass.startsWith(PBKDF2_PREFIX)) {
            return true;
        }
        String[] parts = dbPass.substring(PBKDF2_PREFIX.length()).split("\\$", -1);
        try {
            return parts.length != 3 || Integer.parseInt(parts[0]) < PBKDF2_ITERATIONS;
        } catch (NumberFormatException e) {
            return true;
        }
    }

    /** Spends what a real verification costs, so a login naming no user is not told apart by its timing. */
    public static void dummyVerify(String enteredPass) {
        pbkdf2Matches(normalizeMd5(enteredPass == null ? "" : enteredPass), DUMMY_HASH);
    }

    /** MD5 hex is case-insensitive: hash one spelling of it (the clients send upper case). */
    private static String normalizeMd5(String md5) {
        return md5 == null ? "" : md5.toUpperCase(Locale.ROOT);
    }

    private static String pbkdf2Hash(String input, byte[] salt, int iterations) {
        Base64.Encoder enc = Base64.getEncoder().withoutPadding();
        return PBKDF2_PREFIX + iterations + "$" + enc.encodeToString(salt) + "$" + enc.encodeToString(pbkdf2(input, salt, iterations));
    }

    private static boolean pbkdf2Matches(String input, String stored) {
        String[] parts = stored.substring(PBKDF2_PREFIX.length()).split("\\$", -1);
        if (parts.length != 3) {
            return false;
        }
        try {
            int iterations = Integer.parseInt(parts[0]);
            if (iterations < 1 || iterations > 10_000_000) {
                return false;
            }
            Base64.Decoder dec = Base64.getDecoder();
            byte[] salt = dec.decode(parts[1]);
            byte[] expected = dec.decode(parts[2]);
            if (expected.length == 0) {
                return false;
            }
            return MessageDigest.isEqual(expected, pbkdf2(input, salt, iterations, expected.length));
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    private static byte[] pbkdf2(String input, byte[] salt, int iterations) {
        return pbkdf2(input, salt, iterations, HASH_BYTES);
    }

    private static byte[] pbkdf2(String input, byte[] salt, int iterations, int bytes) {
        PBKDF2_RUNS.incrementAndGet();
        PBEKeySpec spec = new PBEKeySpec(input.toCharArray(), salt, iterations, bytes * 8);
        try {
            return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
        } catch (Exception e) {
            throw new IllegalStateException("PBKDF2WithHmacSHA256 unavailable", e);
        } finally {
            spec.clearPassword();
        }
    }

    public static boolean checkPassword(String password, int length, int strength) {
        if (password.length() < length) {
            return false;
        }

        if (strength == PASS_STRENGTH_NONE) {
            return true;
        }

        boolean hasDigits = false;
        boolean hasLower = false;
        boolean hasCaps = false;
        boolean hasSpecial = false;

        for (int n = 0; n < password.length(); n++) {
            int i = PASS_CHARS.indexOf(password.charAt(n));
            if (i == -1) {
                hasSpecial = true;
            } else if (i >= DIGIT_START && i <= DIGIT_END) {
                hasDigits = true;
            } else if (i >= ALPHA_LOWER_START && i <= ALPHA_LOWER_END) {
                hasLower = true;
            } else if (i >= ALPHA_CAPS_START && i <= ALPHA_CAPS_END) {
                hasCaps = true;
            } else if (i >= ALPHA_CHAR_START && i <= ALPHA_CHAR_END) {
                hasSpecial = true;
            }
        }
        if (strength == PASS_STRENGTH_ALPHADIGIT) {
            return hasDigits && hasLower && hasCaps;
        }
        if (strength == PASS_STRENGTH_SPECIAL) {
            return hasDigits && hasLower && hasCaps && hasSpecial;
        }
        // Reserved
        return false;
    }

    public static String generatePassword(int length, int strength) {
        int realLength = length < 8 ? 8 : length;

        int charIntervalEnd = DIGIT_END;
        switch (strength) {
            case PASS_STRENGTH_NONE:
                charIntervalEnd = DIGIT_END;
                break;
            case PASS_STRENGTH_ALPHADIGIT:
                charIntervalEnd = ALPHA_CAPS_END;
                break;
            case PASS_STRENGTH_SPECIAL:
                charIntervalEnd = ALPHA_CHAR_END;
                break;
        }

        StringBuilder b = new StringBuilder();
        for (int n = 0; n < realLength - 3; n++) {
            int index = random.nextInt(charIntervalEnd + 1);
            b.append(PASS_CHARS.charAt(index));
        }

        String password = b.toString();
        if (!checkPassword(password, length, strength)) {
            // Let's update password to match rules
            int index = random.nextInt(DIGIT_END - DIGIT_START + 1);
            b.append(PASS_CHARS.charAt(index));
            index = random.nextInt(ALPHA_LOWER_END - ALPHA_LOWER_START + 1);
            b.append(PASS_CHARS.charAt(ALPHA_LOWER_START + index));
            index = random.nextInt(ALPHA_CAPS_END - ALPHA_CAPS_START + 1);
            b.append(PASS_CHARS.charAt(ALPHA_CAPS_START + index));
            if (strength == PASS_STRENGTH_SPECIAL) {
                index = random.nextInt(ALPHA_CHAR_END - ALPHA_CHAR_START + 1);
                b.append(PASS_CHARS.charAt(ALPHA_CHAR_START + index));
            }
        } else {
            for (int n = 0; n < 3; n++) {
                int index = random.nextInt(charIntervalEnd + 1);
                b.append(PASS_CHARS.charAt(index));
            }
        }
        password = b.toString();
        return password;
    }

    public static String generateToken() {
        StringBuilder b = new StringBuilder();
        for (int n = 0; n < 20; n++) {
            b.append(PASS_CHARS.charAt(random.nextInt(ALPHA_CAPS_END)));
        }
        return b.toString();
    }

}
