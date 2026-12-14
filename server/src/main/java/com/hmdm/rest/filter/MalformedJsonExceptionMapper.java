/*
 * MDMesh: answers malformed or mistyped JSON with a bare 400.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *       http://www.apache.org/licenses/LICENSE-2.0
 */

package com.hmdm.rest.filter;

import com.fasterxml.jackson.core.JsonParseException;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonMappingException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.annotation.Priority;
import javax.ws.rs.core.MediaType;
import javax.ws.rs.core.Response;
import javax.ws.rs.ext.ExceptionMapper;
import javax.ws.rs.ext.Provider;

/**
 * <p>Jackson's own mappers answer an unreadable request body with the parser's message, which names internal classes
 * and echoes request content. Clients only need to know the body was refused, so this answers 400 with a fixed
 * message and logs the detail instead.</p>
 */
public final class MalformedJsonExceptionMapper {

    private static final Logger logger = LoggerFactory.getLogger(MalformedJsonExceptionMapper.class);

    static final String MESSAGE = "Malformed request body";

    private MalformedJsonExceptionMapper() {
    }

    /** Syntax errors. Maps the same type as Jackson's mapper so the two tie, and the higher priority wins. */
    @Provider
    @Priority(1)
    public static class Parse implements ExceptionMapper<JsonParseException> {
        @Override
        public Response toResponse(JsonParseException exception) {
            return refuse(exception);
        }
    }

    /** Well-formed JSON that does not fit the target type. */
    @Provider
    @Priority(1)
    public static class Mapping implements ExceptionMapper<JsonMappingException> {
        @Override
        public Response toResponse(JsonMappingException exception) {
            return refuse(exception);
        }
    }

    static Response refuse(JsonProcessingException exception) {
        logger.debug("Refused an unreadable JSON request body: {}", exception.getOriginalMessage());
        return Response.status(Response.Status.BAD_REQUEST).type(MediaType.TEXT_PLAIN_TYPE).entity(MESSAGE).build();
    }
}
