package com.hmdm.rest.filter;

import org.glassfish.jersey.jackson.JacksonFeature;
import org.glassfish.jersey.server.ApplicationHandler;
import org.glassfish.jersey.server.ContainerRequest;
import org.glassfish.jersey.server.ContainerResponse;
import org.glassfish.jersey.server.ResourceConfig;
import org.junit.Test;

import javax.ws.rs.Consumes;
import javax.ws.rs.POST;
import javax.ws.rs.Path;
import javax.ws.rs.core.MediaType;
import java.io.ByteArrayInputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Map;

import static org.junit.Assert.assertEquals;

/** The mapper must win over the mappers JacksonFeature registers, or parser detail reaches the client. */
public class MalformedJsonExceptionMapperTest {

    @Path("/echo")
    public static class EchoResource {
        @POST
        @Consumes(MediaType.APPLICATION_JSON)
        public String echo(Map<String, Integer> body) {
            return "ok";
        }
    }

    private static ContainerResponse post(String body) throws Exception {
        ApplicationHandler handler = new ApplicationHandler(new ResourceConfig()
                .register(EchoResource.class).register(JacksonFeature.class).register(MalformedJsonExceptionMapper.Parse.class)
                .register(MalformedJsonExceptionMapper.Mapping.class));
        ContainerRequest request = new ContainerRequest(URI.create("http://localhost/"),
                URI.create("http://localhost/echo"), "POST", null, new org.glassfish.jersey.internal.MapPropertiesDelegate());
        request.header("Content-Type", MediaType.APPLICATION_JSON);
        request.setEntityStream(new ByteArrayInputStream(body.getBytes(StandardCharsets.UTF_8)));
        return handler.apply(request).get();
    }

    @Test
    public void malformedJsonGetsBareBadRequest() throws Exception {
        ContainerResponse response = post("{bad");
        assertEquals(400, response.getStatus());
        assertEquals(MalformedJsonExceptionMapper.MESSAGE, response.getEntity());
    }

    @Test
    public void mistypedJsonGetsBareBadRequest() throws Exception {
        ContainerResponse response = post("{\"a\":\"not-a-number\"}");
        assertEquals(400, response.getStatus());
        assertEquals(MalformedJsonExceptionMapper.MESSAGE, response.getEntity());
    }

    @Test
    public void wellFormedJsonStillReachesTheResource() throws Exception {
        ContainerResponse response = post("{\"a\":1}");
        assertEquals(200, response.getStatus());
    }
}
