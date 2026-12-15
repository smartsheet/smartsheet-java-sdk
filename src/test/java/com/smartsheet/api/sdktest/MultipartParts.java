/*
 * Copyright (C) 2025 Smartsheet
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.smartsheet.api.sdktest;

import com.github.tomakehurst.wiremock.verification.LoggedRequest;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reads the parts of a multipart/form-data request that WireMock recorded. WireMock keeps only the raw body for recorded
 * requests, so the parts are split here using the boundary from the Content-Type header. Text parts only.
 */
public final class MultipartParts {
    private static final Pattern BOUNDARY = Pattern.compile("boundary=([^;]+)");
    private static final Pattern NAME = Pattern.compile("(?<![a-z*])name=\"([^\"]*)\"");
    private static final Pattern FILE_NAME = Pattern.compile("filename=\"([^\"]*)\"");

    /** One part of a multipart request. */
    public static final class Part {
        private final Map<String, String> headers;
        private final String body;

        private Part(Map<String, String> headers, String body) {
            this.headers = headers;
            this.body = body;
        }

        public String getName() {
            return find(NAME, headers.get("content-disposition"));
        }

        public String getFileName() {
            return find(FILE_NAME, headers.get("content-disposition"));
        }

        /** The header value, looked up case-insensitively, or null if the part has no such header. */
        public String getHeader(String name) {
            return headers.get(name.toLowerCase());
        }

        public Map<String, String> getHeaders() {
            return headers;
        }

        public String getBody() {
            return body;
        }

        private static String find(Pattern pattern, String text) {
            Matcher matcher = pattern.matcher(text == null ? "" : text);
            return matcher.find() ? matcher.group(1) : null;
        }
    }

    private MultipartParts() {
    }

    /**
     * Splits the request body into its parts, keyed by part name in the order they were sent.
     *
     * @param request a recorded multipart/form-data request
     * @return the parts by name
     * @throws IllegalArgumentException if the request is not multipart/form-data
     */
    public static Map<String, Part> of(LoggedRequest request) {
        String contentType = request.getHeader("Content-Type");
        Matcher boundary = BOUNDARY.matcher(contentType == null ? "" : contentType);
        if (contentType == null || !contentType.startsWith("multipart/form-data") || !boundary.find()) {
            throw new IllegalArgumentException("Not a multipart/form-data request: " + contentType);
        }
        String delimiter = "--" + boundary.group(1).trim();
        String body = new String(request.getBody(), StandardCharsets.UTF_8);
        Map<String, Part> parts = new LinkedHashMap<>();
        for (String chunk : body.split(Pattern.quote(delimiter))) {
            if (chunk.isBlank() || chunk.startsWith("--")) {
                continue;
            }
            String text = chunk.startsWith("\r\n") ? chunk.substring(2) : chunk;
            int headerEnd = text.indexOf("\r\n\r\n");
            Map<String, String> headers = new LinkedHashMap<>();
            for (String line : text.substring(0, headerEnd).split("\r\n")) {
                int colon = line.indexOf(':');
                headers.put(line.substring(0, colon).trim().toLowerCase(), line.substring(colon + 1).trim());
            }
            String partBody = text.substring(headerEnd + 4);
            if (partBody.endsWith("\r\n")) {
                partBody = partBody.substring(0, partBody.length() - 2);
            }
            Part part = new Part(headers, partBody);
            parts.put(part.getName(), part);
        }
        return parts;
    }
}
