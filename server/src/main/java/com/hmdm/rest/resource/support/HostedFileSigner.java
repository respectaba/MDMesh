/*
 * MDMesh: signs the hosted-file URLs delivered to devices.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *       http://www.apache.org/licenses/LICENSE-2.0
 */

package com.hmdm.rest.resource.support;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;
import com.hmdm.util.HostedFileTokens;
import com.hmdm.util.HostedFiles;

import javax.inject.Inject;
import javax.inject.Named;
import javax.inject.Singleton;
import java.util.Iterator;
import java.util.Map;

/**
 * Appends a {@link HostedFileTokens} token to every {@code <base.url>/files/...} URL in a command payload as it is
 * delivered to a device, so the agent can download hosted APKs while {@code /files/*} refuses anonymous requests. Only
 * the wire copy is signed: the stored command keeps its plain URL, and every delivery gets a fresh token.
 */
@Singleton
public class HostedFileSigner {

    private final HostedFiles hostedFiles;
    private final String secret;

    @Inject
    public HostedFileSigner(@Named("files.directory") String filesDirectory,
                            @Named("base.url") String baseUrl,
                            @Named("hash.secret") String hashSecret) {
        this.hostedFiles = new HostedFiles(filesDirectory, baseUrl);
        this.secret = hashSecret;
    }

    /** {@code url} signed when it is one of ours; anything else unchanged. */
    public String sign(String url, long now) {
        if (url == null || url.contains(HostedFileTokens.PARAM + "=")) {
            return url;
        }
        String path = hostedFiles.relativePath(url);
        return path == null ? url : HostedFileTokens.sign(url.trim(), path, secret, now + HostedFileTokens.DEFAULT_TTL_MS);
    }

    /** Signs, in place, every string value in {@code payload} (any depth) that is a hosted-file URL. */
    public JsonNode signUrls(JsonNode payload, long now) {
        if (payload instanceof ObjectNode) {
            ObjectNode o = (ObjectNode) payload;
            for (Iterator<Map.Entry<String, JsonNode>> it = o.fields(); it.hasNext(); ) {
                Map.Entry<String, JsonNode> e = it.next();
                if (e.getValue().isTextual()) {
                    String signed = sign(e.getValue().asText(), now);
                    if (!signed.equals(e.getValue().asText())) {
                        e.setValue(TextNode.valueOf(signed));
                    }
                } else {
                    signUrls(e.getValue(), now);
                }
            }
        } else if (payload instanceof ArrayNode) {
            ArrayNode a = (ArrayNode) payload;
            for (int i = 0; i < a.size(); i++) {
                JsonNode v = a.get(i);
                if (v.isTextual()) {
                    String signed = sign(v.asText(), now);
                    if (!signed.equals(v.asText())) {
                        a.set(i, TextNode.valueOf(signed));
                    }
                } else {
                    signUrls(v, now);
                }
            }
        }
        return payload;
    }
}
