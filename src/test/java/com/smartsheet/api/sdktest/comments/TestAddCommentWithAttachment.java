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

package com.smartsheet.api.sdktest.comments;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.tomakehurst.wiremock.http.RequestMethod;
import com.github.tomakehurst.wiremock.verification.LoggedRequest;
import com.smartsheet.api.InvalidRequestException;
import com.smartsheet.api.Smartsheet;
import com.smartsheet.api.WiremockClient;
import com.smartsheet.api.WiremockClientWrapper;
import com.smartsheet.api.models.Comment;
import com.smartsheet.api.sdktest.MultipartParts;
import com.smartsheet.api.sdktest.Utils;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;

import static com.smartsheet.api.sdktest.UploadResponseFixtures.comment;
import static com.smartsheet.api.sdktest.comments.CommonTestConstants.TEST_DISCUSSION_ID;
import static com.smartsheet.api.sdktest.comments.CommonTestConstants.TEST_SHEET_ID;
import static com.smartsheet.api.sdktest.UploadResponseFixtures.commentWithIdOnly;
import static com.smartsheet.api.sdktest.UploadResponseFixtures.FILE_CONTENT;
import static com.smartsheet.api.sdktest.UploadResponseFixtures.FILE_CONTENT_TYPE;
import static com.smartsheet.api.sdktest.UploadResponseFixtures.FILE_NAME;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

public class TestAddCommentWithAttachment {
    private static final String TEST_NAME = "/comments/add-comment-with-attachment/all-response-body-properties";
    private static final String REQUIRED_TEST_NAME = "/comments/add-comment-with-attachment/required-response-body-properties";

    private static final Map<String, Object> EXPECTED_REQUEST_PART = Map.of("text", "See the attached notes");

    @TempDir
    Path tempDir;

    private Comment testRequest;
    private File testFile;

    @BeforeEach
    void setUp() throws IOException {
        testRequest = new Comment.AddCommentBuilder().setText("See the attached notes").build();
        testFile = tempDir.resolve(FILE_NAME).toFile();
        Files.write(testFile.toPath(), FILE_CONTENT.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void testAddCommentWithAttachmentGeneratedUrlIsCorrect() throws Exception {
        String requestId = UUID.randomUUID().toString();
        WiremockClientWrapper wrapper = Utils.createWiremockSmartsheetClient(TEST_NAME, requestId);
        Smartsheet smartsheet = wrapper.getSmartsheet();
        WiremockClient wiremockClient = wrapper.getWiremockClient();

        smartsheet.sheetResources().discussionResources().commentResources()
                .addCommentWithAttachment(TEST_SHEET_ID, TEST_DISCUSSION_ID, testRequest, testFile, FILE_CONTENT_TYPE);
        LoggedRequest wiremockRequest = wiremockClient.findWiremockRequest(requestId);
        String path = URI.create(wiremockRequest.getUrl()).getPath();

        assertThat(path).isEqualTo("/2.0/sheets/" + TEST_SHEET_ID + "/discussions/" + TEST_DISCUSSION_ID + "/comments");
        assertThat(wiremockRequest.getMethod()).isEqualTo(RequestMethod.POST);
        assertThat(wiremockRequest.getQueryParams()).isEqualTo(Map.of());
    }

    @Test
    void testAddCommentWithAttachmentAllResponseBodyProperties() throws Exception {
        String requestId = UUID.randomUUID().toString();
        WiremockClientWrapper wrapper = Utils.createWiremockSmartsheetClient(TEST_NAME, requestId);
        Smartsheet smartsheet = wrapper.getSmartsheet();
        WiremockClient wiremockClient = wrapper.getWiremockClient();

        Comment result = smartsheet.sheetResources().discussionResources().commentResources()
                .addCommentWithAttachment(TEST_SHEET_ID, TEST_DISCUSSION_ID, testRequest, testFile, FILE_CONTENT_TYPE);

        LoggedRequest wiremockRequest = wiremockClient.findWiremockRequest(requestId);
        assertRequestPartEquals(wiremockRequest);
        assertThat(result).usingRecursiveComparison().isEqualTo(comment());
    }

    @Test
    void testAddCommentWithAttachmentRequiredResponseBodyProperties() throws Exception {
        String requestId = UUID.randomUUID().toString();
        WiremockClientWrapper wrapper = Utils.createWiremockSmartsheetClient(REQUIRED_TEST_NAME, requestId);
        Smartsheet smartsheet = wrapper.getSmartsheet();
        WiremockClient wiremockClient = wrapper.getWiremockClient();

        Comment result = smartsheet.sheetResources().discussionResources().commentResources()
                .addCommentWithAttachment(TEST_SHEET_ID, TEST_DISCUSSION_ID, testRequest, testFile, FILE_CONTENT_TYPE);

        LoggedRequest wiremockRequest = wiremockClient.findWiremockRequest(requestId);
        assertRequestPartEquals(wiremockRequest);
        assertThat(result).usingRecursiveComparison().isEqualTo(commentWithIdOnly());
    }

    @Test
    void testAddCommentWithAttachmentError400Response() {
        String requestId = UUID.randomUUID().toString();
        WiremockClientWrapper wrapper = Utils.createWiremockSmartsheetClient("/errors/400-response", requestId);
        Smartsheet smartsheet = wrapper.getSmartsheet();

        assertThatThrownBy(() -> smartsheet.sheetResources().discussionResources().commentResources()
                .addCommentWithAttachment(TEST_SHEET_ID, TEST_DISCUSSION_ID, testRequest, testFile, FILE_CONTENT_TYPE))
                .isInstanceOf(InvalidRequestException.class)
                .hasMessage("Malformed Request");
    }

    @Test
    void testAddCommentWithAttachmentError500Response() {
        String requestId = UUID.randomUUID().toString();
        WiremockClientWrapper wrapper = Utils.createWiremockSmartsheetClient("/errors/500-response", requestId);
        Smartsheet smartsheet = wrapper.getSmartsheet();

        assertThatThrownBy(() -> smartsheet.sheetResources().discussionResources().commentResources()
                .addCommentWithAttachment(TEST_SHEET_ID, TEST_DISCUSSION_ID, testRequest, testFile, FILE_CONTENT_TYPE))
                .isInstanceOf(InvalidRequestException.class)
                .hasMessage("Internal Server Error");
    }

    @Test
    void testAddCommentWithAttachmentSendsTheFileAsAMultipartPart() throws Exception {
        String requestId = UUID.randomUUID().toString();
        WiremockClientWrapper wrapper = Utils.createWiremockSmartsheetClient(TEST_NAME, requestId);
        Smartsheet smartsheet = wrapper.getSmartsheet();
        WiremockClient wiremockClient = wrapper.getWiremockClient();

        smartsheet.sheetResources().discussionResources().commentResources()
                .addCommentWithAttachment(TEST_SHEET_ID, TEST_DISCUSSION_ID, testRequest, testFile, FILE_CONTENT_TYPE);

        LoggedRequest wiremockRequest = wiremockClient.findWiremockRequest(requestId);
        Map<String, MultipartParts.Part> parts = MultipartParts.of(wiremockRequest);
        assertThat(parts.keySet()).containsExactly("comment", "file");
        assertThat(parts.get("file").getFileName()).isEqualTo(FILE_NAME);
        assertThat(parts.get("file").getHeader("Content-Type")).isEqualTo(FILE_CONTENT_TYPE);
        assertThat(parts.get("file").getBody()).isEqualTo(FILE_CONTENT);
    }

    private static void assertRequestPartEquals(LoggedRequest request) throws JsonProcessingException {
        ObjectMapper objectMapper = new ObjectMapper();
        String actualJson = MultipartParts.of(request).get("comment").getBody();
        assertThat(objectMapper.readTree(actualJson))
                .isEqualTo(objectMapper.readTree(objectMapper.writeValueAsString(EXPECTED_REQUEST_PART)));
    }
}
