/*
 * MDMesh: fork of Headwind MDM. Apache-2.0.
 */
package com.hmdm.rest.resource;

import com.fasterxml.jackson.databind.JsonNode;
import com.hmdm.persistence.AgentCommandDAO;
import com.hmdm.persistence.UnsecureDAO;
import com.hmdm.persistence.domain.AgentCommand;
import com.hmdm.persistence.domain.Device;
import com.hmdm.rest.json.Response;
import com.hmdm.rest.json.agent.AgentCheckInRequest;
import com.hmdm.rest.json.agent.AgentCheckInResponse;
import com.hmdm.rest.resource.support.ApkHashResolver;
import com.hmdm.rest.resource.support.ConfigAppInstaller;
import com.hmdm.rest.resource.support.ConfigReconciler;
import com.hmdm.rest.resource.support.HostedFileSigner;
import com.hmdm.rest.resource.support.InstallHashes;
import com.hmdm.rest.resource.support.RolloutRequeuer;
import com.hmdm.util.CryptoUtil;
import com.hmdm.util.HostedFileTokens;
import org.junit.Test;

import java.io.File;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** Hosted APK URLs reach the agent signed (so /files/* can refuse anonymous downloads); other URLs are untouched. */
public class AgentDeliverySignedUrlTest {

    private static final String SECRET = "device-secret";
    private static final String HASH_SECRET = "hash-secret";
    private static final String DEVICE = "dev-1";
    private static final String BASE = "https://mdm.example.com";

    private final List<String> storedPayloads = new ArrayList<>();

    private List<com.hmdm.rest.json.agent.AgentCommand> deliver(String payload) throws Exception {
        File files = Files.createTempDirectory("files").toFile();
        Files.write(new File(files, "app.apk").toPath(), "APK".getBytes());
        UnsecureDAO unsecureDAO = new UnsecureDAO(null, null, null, null, null, null, null, null, null, null, null,
                null, null, null, "unused", 0, null) {
            @Override public Device getDeviceByNumber(String number) {
                Device d = new Device();
                d.setNumber(DEVICE);
                d.setCustomerId(1);
                return d;
            }
            @Override public String findApkHashByUrl(int customerId, String url) {
                return "ab" + String.join("", Collections.nCopies(31, "cd"));
            }
        };
        AgentCommand c = new AgentCommand();
        c.setId(7);
        c.setDeviceNumber(DEVICE);
        c.setType("app.install");
        c.setPayload(payload);
        c.setStatus("pending");
        AgentCommandDAO commands = new AgentCommandDAO(null, null, null, null) {
            @Override public String getDeviceSecretHash(String n) { return CryptoUtil.getSHA256String(SECRET); }
            @Override public void touchLastUpdate(String n) { }
            @Override public void expireStale(String n, long a, long b) { }
            @Override public void updateDeviceCapabilities(String n, String json) { }
            @Override public String getDeviceCapabilities(String n) { return null; }
            @Override public void markResultWithTime(String n, Integer id, String status, String detail, Long at) { }
            @Override public List<AgentCommand> listPending(String n) { return Collections.singletonList(c); }
            @Override public boolean claimForDelivery(Integer id, Long at) { storedPayloads.add(c.getPayload()); return true; }
        };
        ConfigReconciler reconciler = new ConfigReconciler(null, null) {
            @Override public boolean reconcile(Device d, Set<String> t, String rev, String agentVersion,
                                               String configAgentVersion, long now) { return false; }
        };
        RolloutRequeuer requeuer = new RolloutRequeuer(null) {
            @Override public boolean requeue(Device d, long now) { return false; }
        };
        InstallHashes hashes = new InstallHashes(new ApkHashResolver(files.toString(), BASE), unsecureDAO);
        AgentResource resource = new AgentResource(unsecureDAO, null, commands,
                new ConfigAppInstaller(null, null, null, null), reconciler, requeuer, hashes,
                new HostedFileSigner(files.toString(), BASE, HASH_SECRET));
        AgentCheckInRequest req = new AgentCheckInRequest();
        req.setDeviceId(DEVICE);
        Response r = resource.checkin("Bearer " + SECRET, null, req);
        assertEquals(Response.ResponseStatus.OK, r.getStatus());
        return ((AgentCheckInResponse) r.getData()).getCommands();
    }

    @Test
    public void aHostedApkUrlIsDeliveredSigned() throws Exception {
        List<com.hmdm.rest.json.agent.AgentCommand> sent =
                deliver("{\"url\":\"" + BASE + "/files/app.apk\",\"packageName\":\"com.example\"}");
        assertEquals(1, sent.size());
        JsonNode payload = sent.get(0).getPayload();
        String url = payload.get("url").asText();
        assertTrue(url, url.startsWith(BASE + "/files/app.apk?" + HostedFileTokens.PARAM + "="));
        String token = url.substring(url.indexOf('=') + 1);
        assertTrue(HostedFileTokens.verify("app.apk", token, HASH_SECRET, System.currentTimeMillis()));
        assertTrue("the sha256 is still there", payload.has("sha256"));
        assertFalse("the stored command keeps its plain URL", storedPayloads.get(0).contains(HostedFileTokens.PARAM));
    }

    @Test
    public void splitPartsAreSignedAndExternalUrlsAreNot() throws Exception {
        String hex = "ab" + String.join("", Collections.nCopies(31, "cd"));
        List<com.hmdm.rest.json.agent.AgentCommand> sent = deliver("{\"packageName\":\"com.example\",\"parts\":["
                + "{\"url\":\"" + BASE + "/files/app.apk\",\"sha256\":\"" + hex + "\"},"
                + "{\"url\":\"https://cdn.example.com/split.apk\",\"sha256\":\"" + hex + "\"}]}");
        JsonNode parts = sent.get(0).getPayload().get("parts");
        assertTrue(parts.get(0).get("url").asText().contains(HostedFileTokens.PARAM + "="));
        assertEquals("https://cdn.example.com/split.apk", parts.get(1).get("url").asText());
    }
}
