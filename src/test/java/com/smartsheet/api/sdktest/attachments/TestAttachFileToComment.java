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

package com.smartsheet.api.sdktest.attachments;

import com.github.tomakehurst.wiremock.http.RequestMethod;
import com.github.tomakehurst.wiremock.verification.LoggedRequest;
import com.smartsheet.api.InvalidRequestException;
import com.smartsheet.api.Smartsheet;
import com.smartsheet.api.WiremockClient;
import com.smartsheet.api.WiremockClientWrapper;
import com.smartsheet.api.models.Attachment;
import com.smartsheet.api.models.enums.AttachmentParentType;
import com.smartsheet.api.sdktest.Utils;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;

import static com.smartsheet.api.sdktest.attachments.CommonTestConstants.TEST_COMMENT_ID;
import static com.smartsheet.api.sdktest.attachments.CommonTestConstants.TEST_SHEET_ID;
import static com.smartsheet.api.sdktest.UploadResponseFixtures.FILE_CONTENT;
import static com.smartsheet.api.sdktest.UploadResponseFixtures.FILE_CONTENT_TYPE;
import static com.smartsheet.api.sdktest.UploadResponseFixtures.FILE_NAME;
import static com.smartsheet.api.sdktest.UploadResponseFixtures.attachment;
import static com.smartsheet.api.sdktest.UploadResponseFixtures.attachmentWithIdOnly;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

public class TestAttachFileToComment {
    private static final String TEST_NAME = "/attachments/attach-file-to-comment/all-response-body-properties";
    private static final String REQUIRED_TEST_NAME = "/attachments/attach-file-to-comment/required-response-body-properties";

    @TempDir
    Path tempDir;

    private File testFile;

    @BeforeEach
    void setUp() throws IOException {
        testFile = tempDir.resolve(FILE_NAME).toFile();
        Files.write(testFile.toPath(), FILE_CONTENT.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void testAttachFileToCommentGeneratedUrlIsCorrect() throws Exception {
        String requestId = UUID.randomUUID().toString();
        WiremockClientWrapper wrapper = Utils.createWiremockSmartsheetClient(TEST_NAME, requestId);
        Smartsheet smartsheet = wrapper.getSmartsheet();
        WiremockClient wiremockClient = wrapper.getWiremockClient();

        smartsheet.sheetResources().commentResources().attachmentResources()
                .attachFile(TEST_SHEET_ID, TEST_COMMENT_ID, testFile, FILE_CONTENT_TYPE);
        LoggedRequest wiremockRequest = wiremockClient.findWiremockRequest(requestId);
        String path = URI.create(wiremockRequest.getUrl()).getPath();

        assertThat(path).isEqualTo("/2.0/sheets/" + TEST_SHEET_ID + "/comments/" + TEST_COMMENT_ID + "/attachments");
        assertThat(wiremockRequest.getMethod()).isEqualTo(RequestMethod.POST);
        assertThat(wiremockRequest.getQueryParams()).isEqualTo(Map.of());
    }

    @Test
    void testAttachFileToCommentAllResponseBodyProperties() throws Exception {
        String requestId = UUID.randomUUID().toString();
        WiremockClientWrapper wrapper = Utils.createWiremockSmartsheetClient(TEST_NAME, requestId);
        Smartsheet smartsheet = wrapper.getSmartsheet();
        WiremockClient wiremockClient = wrapper.getWiremockClient();

        Attachment result = smartsheet.sheetResources().commentResources().attachmentResources()
                .attachFile(TEST_SHEET_ID, TEST_COMMENT_ID, testFile, FILE_CONTENT_TYPE);

        LoggedRequest wiremockRequest = wiremockClient.findWiremockRequest(requestId);
        assertThat(wiremockRequest.getBodyAsString()).isEqualTo(FILE_CONTENT);
        assertThat(result).usingRecursiveComparison().isEqualTo(attachment(AttachmentParentType.COMMENT, TEST_COMMENT_ID));
    }

    @Test
    void testAttachFileToCommentRequiredResponseBodyProperties() throws Exception {
        String requestId = UUID.randomUUID().toString();
        WiremockClientWrapper wrapper = Utils.createWiremockSmartsheetClient(REQUIRED_TEST_NAME, requestId);
        Smartsheet smartsheet = wrapper.getSmartsheet();
        WiremockClient wiremockClient = wrapper.getWiremockClient();

        Attachment result = smartsheet.sheetResources().commentResources().attachmentResources()
                .attachFile(TEST_SHEET_ID, TEST_COMMENT_ID, testFile, FILE_CONTENT_TYPE);

        LoggedRequest wiremockRequest = wiremockClient.findWiremockRequest(requestId);
        assertThat(wiremockRequest.getBodyAsString()).isEqualTo(FILE_CONTENT);
        assertThat(result).usingRecursiveComparison().isEqualTo(attachmentWithIdOnly());
    }

    @Test
    void testAttachFileToCommentError400Response() {
        String requestId = UUID.randomUUID().toString();
        WiremockClientWrapper wrapper = Utils.createWiremockSmartsheetClient("/errors/400-response", requestId);
        Smartsheet smartsheet = wrapper.getSmartsheet();

        assertThatThrownBy(() -> smartsheet.sheetResources().commentResources().attachmentResources()
                .attachFile(TEST_SHEET_ID, TEST_COMMENT_ID, testFile, FILE_CONTENT_TYPE))
                .isInstanceOf(InvalidRequestException.class)
                .hasMessage("Malformed Request");
    }

    @Test
    void testAttachFileToCommentError500Response() {
        String requestId = UUID.randomUUID().toString();
        WiremockClientWrapper wrapper = Utils.createWiremockSmartsheetClient("/errors/500-response", requestId);
        Smartsheet smartsheet = wrapper.getSmartsheet();

        assertThatThrownBy(() -> smartsheet.sheetResources().commentResources().attachmentResources()
                .attachFile(TEST_SHEET_ID, TEST_COMMENT_ID, testFile, FILE_CONTENT_TYPE))
                .isInstanceOf(InvalidRequestException.class)
                .hasMessage("Internal Server Error");
    }

    @Test
    void testAttachFileToCommentSendsTheFileAsTheRequestBody() throws Exception {
        String requestId = UUID.randomUUID().toString();
        WiremockClientWrapper wrapper = Utils.createWiremockSmartsheetClient(TEST_NAME, requestId);
        Smartsheet smartsheet = wrapper.getSmartsheet();
        WiremockClient wiremockClient = wrapper.getWiremockClient();

        smartsheet.sheetResources().commentResources().attachmentResources()
                .attachFile(TEST_SHEET_ID, TEST_COMMENT_ID, testFile, FILE_CONTENT_TYPE);

        LoggedRequest wiremockRequest = wiremockClient.findWiremockRequest(requestId);
        assertThat(wiremockRequest.getHeader("Content-Disposition")).isEqualTo("attachment; filename=\"" + FILE_NAME + "\"");
        assertThat(wiremockRequest.getHeader("Content-Length")).isEqualTo(String.valueOf(FILE_CONTENT.length()));
        assertThat(wiremockRequest.getBodyAsString()).isEqualTo(FILE_CONTENT);
    }

    @Test
    void testAttachFileToCommentFromAnInputStreamSendsTheStreamAsTheRequestBody() throws Exception {
        String requestId = UUID.randomUUID().toString();
        WiremockClientWrapper wrapper = Utils.createWiremockSmartsheetClient(TEST_NAME, requestId);
        Smartsheet smartsheet = wrapper.getSmartsheet();
        WiremockClient wiremockClient = wrapper.getWiremockClient();
        byte[] content = FILE_CONTENT.getBytes(StandardCharsets.UTF_8);

        Attachment result = smartsheet.sheetResources().commentResources().attachmentResources().attachFile(
                TEST_SHEET_ID, TEST_COMMENT_ID, new ByteArrayInputStream(content), FILE_CONTENT_TYPE, content.length, FILE_NAME
        );

        LoggedRequest wiremockRequest = wiremockClient.findWiremockRequest(requestId);
        assertThat(wiremockRequest.getHeader("Content-Disposition")).isEqualTo("attachment; filename=\"" + FILE_NAME + "\"");
        assertThat(wiremockRequest.getBodyAsString()).isEqualTo(FILE_CONTENT);
        assertThat(result).usingRecursiveComparison().isEqualTo(attachment(AttachmentParentType.COMMENT, TEST_COMMENT_ID));
    }
}
