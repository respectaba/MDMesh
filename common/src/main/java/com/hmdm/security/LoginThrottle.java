package com.hmdm.security;

import javax.servlet.http.HttpServletRequest;
import java.net.InetAddress;
import java.util.Iterator;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

/**
 * <p>Brute-force protection for the two login endpoints ({@code /rest/public/auth/login} and
 * {@code /rest/public/jwt/login}). Nothing sleeps: a throttled attempt is refused at once (HTTP 429 with
 * {@code Retry-After}), so an attack cannot tie up request threads.</p>
 *
 * <ul>
 *   <li><b>Per client address:</b> {@value #IP_MAX_FAILURES} failed logins within {@value #IP_WINDOW_MS} ms block that
 *   address until the window ends. Only a public address is counted: a private or loopback peer is a proxy shared by
 *   every client (for example cloudflared in tunnel mode), and blocking it would block everyone.</li>
 *   <li><b>Per account:</b> after {@value #ACCOUNT_FREE_FAILURES} consecutive failures the login is locked for 30
 *   seconds, doubling with each further failure up to {@value #ACCOUNT_MAX_LOCK_MS} ms. A successful login clears it.
 *   Logins that name no user are counted the same way, so the lockout does not reveal which accounts exist.</li>
 * </ul>
 *
 * <p>State is in memory (one server node): a restart clears it.</p>
 */
public final class LoginThrottle {

    static final int IP_MAX_FAILURES = 30;
    static final long IP_WINDOW_MS = 10L * 60L * 1000L;
    static final int ACCOUNT_FREE_FAILURES = 5;
    static final long ACCOUNT_BASE_LOCK_MS = 30L * 1000L;
    static final long ACCOUNT_MAX_LOCK_MS = 15L * 60L * 1000L;
    /** Above this many tracked keys, expired entries are swept on the next write. */
    static final int SWEEP_THRESHOLD = 10000;
    /**
     * Hard cap per map: when a sweep leaves more than this (a spray of distinct logins or addresses inside the expiry
     * windows), the entries with the oldest failures are evicted until it fits. Memory stays bounded whatever arrives.
     */
    static final int MAX_TRACKED = 20000;
    /** Logins longer than this are not tracked (no account has one; the login is refused anyway). */
    static final int MAX_LOGIN_LENGTH = 256;

    private static final LoginThrottle SHARED = new LoginThrottle(System::currentTimeMillis);

    /** The instance both login endpoints share. */
    public static LoginThrottle shared() {
        return SHARED;
    }

    private static final class IpWindow {
        long start;
        int failures;
    }

    private static final class AccountState {
        int failures;
        long lockedUntil;
        long lastFailure;
    }

    private final LongSupplier clock;
    private final Map<String, IpWindow> ips = new ConcurrentHashMap<>();
    private final Map<String, AccountState> accounts = new ConcurrentHashMap<>();
    private volatile long lastSweep;

    LoginThrottle(LongSupplier clock) {
        this.clock = clock;
    }

    /**
     * @param ip the client address from {@link #throttleAddress}, or null when it is not counted.
     * @return seconds the caller must wait before this login may be tried, or 0 when it may be tried now.
     */
    public long retryAfterSeconds(String ip, String login) {
        long now = clock.getAsLong();
        long wait = 0;
        if (ip != null) {
            IpWindow w = ips.get(ip);
            if (w != null) {
                synchronized (w) {
                    if (now - w.start < IP_WINDOW_MS && w.failures >= IP_MAX_FAILURES) {
                        wait = Math.max(wait, w.start + IP_WINDOW_MS - now);
                    }
                }
            }
        }
        String key = accountKey(login);
        if (key != null) {
            AccountState a = accounts.get(key);
            if (a != null) {
                synchronized (a) {
                    if (a.lockedUntil > now) {
                        wait = Math.max(wait, a.lockedUntil - now);
                    }
                }
            }
        }
        return wait <= 0 ? 0 : (wait + 999) / 1000;
    }

    /** Records a failed login (a wrong password, or a login that names no user). */
    public void recordFailure(String ip, String login) {
        long now = clock.getAsLong();
        // At most once a second: a sweep walks both maps, so running it on every write under a spray would be O(n^2).
        if (ips.size() + accounts.size() > SWEEP_THRESHOLD && now - lastSweep >= 1000L) {
            lastSweep = now;
            sweep(now);
        }
        if (ips.size() >= MAX_TRACKED || accounts.size() >= MAX_TRACKED) {
            evictOldest();
        }
        if (ip != null) {
            IpWindow w = ips.computeIfAbsent(ip, k -> new IpWindow());
            synchronized (w) {
                if (w.failures == 0 || now - w.start >= IP_WINDOW_MS) {
                    w.start = now;
                    w.failures = 0;
                }
                w.failures++;
            }
        }
        String key = accountKey(login);
        if (key != null) {
            AccountState a = accounts.computeIfAbsent(key, k -> new AccountState());
            synchronized (a) {
                if (a.lastFailure != 0 && now - a.lastFailure > ACCOUNT_MAX_LOCK_MS * 4) {
                    a.failures = 0; // a failure long ago does not count towards a lockout now
                }
                a.failures++;
                a.lastFailure = now;
                if (a.failures >= ACCOUNT_FREE_FAILURES) {
                    int doublings = Math.min(a.failures - ACCOUNT_FREE_FAILURES, 20);
                    long lock = Math.min(ACCOUNT_BASE_LOCK_MS << doublings, ACCOUNT_MAX_LOCK_MS);
                    a.lockedUntil = now + lock;
                }
            }
        }
    }

    /** Records a successful login: the account's failures are forgotten (the address window is not). */
    public void recordSuccess(String login) {
        String key = accountKey(login);
        if (key != null) {
            accounts.remove(key);
        }
    }

    private void sweep(long now) {
        for (Iterator<Map.Entry<String, IpWindow>> it = ips.entrySet().iterator(); it.hasNext(); ) {
            IpWindow w = it.next().getValue();
            if (now - w.start >= IP_WINDOW_MS) {
                it.remove();
            }
        }
        for (Iterator<Map.Entry<String, AccountState>> it = accounts.entrySet().iterator(); it.hasNext(); ) {
            AccountState a = it.next().getValue();
            if (a.lockedUntil <= now && now - a.lastFailure > ACCOUNT_MAX_LOCK_MS) {
                it.remove();
            }
        }
    }

    /** Drops the oldest tenth of each map that is at capacity (by window start / last failure). */
    private synchronized void evictOldest() {
        if (ips.size() >= MAX_TRACKED) {
            ips.entrySet().stream()
                    .sorted(java.util.Comparator.comparingLong(e -> e.getValue().start))
                    .limit(Math.max(1, ips.size() - MAX_TRACKED + MAX_TRACKED / 10))
                    .map(Map.Entry::getKey).collect(java.util.stream.Collectors.toList())
                    .forEach(ips::remove);
        }
        if (accounts.size() >= MAX_TRACKED) {
            accounts.entrySet().stream()
                    .sorted(java.util.Comparator.comparingLong(e -> e.getValue().lastFailure))
                    .limit(Math.max(1, accounts.size() - MAX_TRACKED + MAX_TRACKED / 10))
                    .map(Map.Entry::getKey).collect(java.util.stream.Collectors.toList())
                    .forEach(accounts::remove);
        }
    }

    int trackedKeys() {
        return ips.size() + accounts.size();
    }

    private static String accountKey(String login) {
        if (login == null) {
            return null;
        }
        if (login.length() > MAX_LOGIN_LENGTH) {
            return null;
        }
        String k = login.trim().toLowerCase(Locale.ROOT);
        return k.isEmpty() ? null : k;
    }

    /**
     * The address to count failures against, or null when it must not be counted. This is the peer address as Tomcat
     * reports it: behind Caddy the image's RemoteIpValve has already replaced it with the client's address (Caddy
     * overwrites X-Forwarded-For for untrusted clients, so a client cannot choose it). A private, loopback or
     * link-local address is a proxy that many clients share and is not counted.
     */
    public static String throttleAddress(HttpServletRequest request) {
        if (request == null) {
            return null;
        }
        String remote = request.getRemoteAddr();
        return isPublic(remote) ? remote : null;
    }

    static boolean isPublic(String addr) {
        if (addr == null || addr.isEmpty()) {
            return false;
        }
        // Only literal addresses: never resolve a host name here.
        if (!addr.matches("[0-9a-fA-F:.%]+")) {
            return false;
        }
        try {
            InetAddress a = InetAddress.getByName(addr);
            byte[] b = a.getAddress();
            boolean ula = b.length == 16 && (b[0] & 0xfe) == 0xfc;
            boolean cgnat = b.length == 4 && (b[0] & 0xff) == 100 && (b[1] & 0xc0) == 64;
            return !(a.isLoopbackAddress() || a.isSiteLocalAddress() || a.isLinkLocalAddress()
                    || a.isAnyLocalAddress() || ula || cgnat);
        } catch (Exception e) {
            return false;
        }
    }
}
