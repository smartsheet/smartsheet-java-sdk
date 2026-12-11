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

package com.smartsheet.api.internal;

import com.smartsheet.api.AuthorizationException;
import com.smartsheet.api.InvalidRequestException;
import com.smartsheet.api.ResourceNotFoundException;
import com.smartsheet.api.internal.http.DefaultHttpClient;
import com.smartsheet.api.internal.http.ScriptedHttpServer;
import com.smartsheet.api.internal.http.ScriptedHttpServer.RecordedRequest;
import com.smartsheet.api.internal.http.ScriptedHttpServer.Reply;
import com.smartsheet.api.internal.json.JacksonJsonSerializer;
import com.smartsheet.api.models.Attachment;
import com.smartsheet.api.models.Comment;
import com.smartsheet.api.models.Discussion;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Tests for the bytes that attachment uploads put on the wire, and for how multipart uploads handle errors and retries.
 * The multipart uploads ({@code createResourceWithAttachment} and the public {@code attachFile(url, T, partName, ...)})
 * are built with the HTTP library's multipart builder and sent through {@link DefaultHttpClient}, like the streamed
 * (non-multipart) upload.
 * The real Smartsheet API parses these requests, so their exact structure must not change silently.
 */
class MultipartUploadWireFormatTest {

    private static final String ATTACHMENT_JSON = "src/test/resources/attachFile.json";

    private ScriptedHttpServer server;
    private JacksonJsonSerializer serializer;
    private SmartsheetImpl smartsheet;

    @TempDir
    File tempDir;

    @BeforeEach
    void setUp() throws Exception {
        JacksonJsonSerializer.setFailOnUnknownProperties(true);
        server = new ScriptedHttpServer();
        server.start();
        serializer = new JacksonJsonSerializer();
        smartsheet = new SmartsheetImpl(server.url("/1.1/"), "accessToken", new DefaultHttpClient(), serializer);
    }

    @AfterEach
    void tearDown() throws Exception {
        server.close();
    }

    private static byte[] binaryContent() {
        byte[] bytes = new byte[2048];
        for (int i = 0; i < bytes.length; i++) {
            bytes[i] = (byte) (i * 7);
        }
        return bytes;
    }

    private File fileWith(String name, byte[] content) throws IOException {
        File file = new File(tempDir, name);
        Files.write(file.toPath(), content);
        return file;
    }

    private static String fixture(String path) throws IOException {
        return new String(Files.readAllBytes(new File(path).toPath()), StandardCharsets.UTF_8);
    }

    // ---------------------------------------------------------------------------------------------------------
    // Multipart upload: createResourceWithAttachment (discussion / comment with attachment)
    // ---------------------------------------------------------------------------------------------------------

    @Test
    void discussionWithAttachmentIsSentAsMultipartFormData() throws Exception {
        server.enqueue(Reply.json(200, fixture("src/test/resources/createDiscussion.json")));
        byte[] content = binaryContent();
        File file = fileWith("my report.bin", content);
        Discussion discussion = new Discussion();
        discussion.setTitle("New Discussion");
        Comment comment = new Comment();
        comment.setText("This is a test.");
        List<Comment> comments = new ArrayList<>();
        comments.add(comment);
        discussion.setComments(comments);

        new SheetDiscussionResourcesImpl(smartsheet).createDiscussionWithAttachment(1234L, discussion, file, "application/pdf");

        RecordedRequest sent = server.request(0);
        List<Part> parts = assertMultipartRequest(sent, "/1.1/sheets/1234/discussions");
        assertThat(parts).hasSize(2);

        Part metadata = parts.get(0);
        assertThat(metadata.disposition()).isEqualTo("form-data; name=\"discussion\"");
        assertThat(metadata.header("content-type")).isEqualTo("application/json; charset=UTF-8");
        assertThat(new String(metadata.content, StandardCharsets.UTF_8)).isEqualTo(serializer.serialize(discussion));

        Part file0 = parts.get(1);
        assertThat(file0.disposition()).isEqualTo("form-data; name=\"file\"; filename=\"my report.bin\"");
        assertThat(file0.header("content-type")).isEqualTo("application/pdf");
        assertThat(file0.content).isEqualTo(content);
    }

    @Test
    void commentWithAttachmentIsSentAsMultipartFormData() throws Exception {
        server.enqueue(Reply.json(200, fixture("src/test/resources/addDiscussionCommentWithAttachment.json")));
        byte[] content = binaryContent();
        File file = fileWith("note.txt", content);
        Comment comment = new Comment.AddCommentBuilder().setText("new comment with attachment.").build();

        new DiscussionCommentResourcesImpl(smartsheet).addCommentWithAttachment(1234L, 456L, comment, file, "text/plain");

        List<Part> parts = assertMultipartRequest(server.request(0), "/1.1/sheets/1234/discussions/456/comments");
        assertThat(parts).hasSize(2);
        assertThat(parts.get(0).disposition()).isEqualTo("form-data; name=\"comment\"");
        assertThat(new String(parts.get(0).content, StandardCharsets.UTF_8)).isEqualTo(serializer.serialize(comment));
        assertThat(parts.get(1).disposition()).isEqualTo("form-data; name=\"file\"; filename=\"note.txt\"");
        assertThat(parts.get(1).header("content-type")).isEqualTo("text/plain");
        assertThat(parts.get(1).content).isEqualTo(content);
    }

    @Test
    void nonAsciiFileNameIsSentTheWayItIsToday() throws Exception {
        server.enqueue(Reply.json(200, fixture("src/test/resources/addDiscussionCommentWithAttachment.json")));
        // "resume" with accented e's followed by two CJK characters, built from char codes so that the test does not
        // depend on the compiler's source encoding
        String fileName = "r" + (char) 0xE9 + "sum" + (char) 0xE9 + " " + (char) 0x4E2D + (char) 0x6587 + ".txt";
        File file = fileWith(fileName, binaryContent());
        Comment comment = new Comment.AddCommentBuilder().setText("unicode").build();

        new DiscussionCommentResourcesImpl(smartsheet).addCommentWithAttachment(1234L, 456L, comment, file, "text/plain");

        List<Part> parts = assertMultipartRequest(server.request(0), "/1.1/sheets/1234/discussions/456/comments");
        assertThat(parts.get(1).disposition()).isEqualTo("form-data; name=\"file\"; filename=\"r?sum? ??.txt\"");
    }

    @Test
    void nonAsciiFileNameIsSentAsAsciiThroughPublicAttachFile() throws Exception {
        // The Smartsheet API rejects the RFC 5987 filename* parameter (HTTP 400, error code 1011) that a non-ASCII name
        // would otherwise get, so the name must reach the wire as plain ASCII on every multipart path
        server.enqueue(Reply.json(200, fixture(ATTACHMENT_JSON)));
        String fileName = "r" + (char) 0xE9 + "sum" + (char) 0xE9 + " " + (char) 0x4E2D + (char) 0x6587 + ".pdf";
        Comment metadata = new Comment.AddCommentBuilder().setText("x").build();

        new SheetAttachmentResourcesImpl(smartsheet).attachFile(
                "sheets/1234/attachments", metadata, "metadata", new ByteArrayInputStream(binaryContent()), "application/pdf", fileName);

        List<Part> parts = assertMultipartRequest(server.request(0), "/1.1/sheets/1234/attachments");
        assertThat(parts.get(1).disposition()).isEqualTo("form-data; name=\"file\"; filename=\"r?sum? ??.pdf\"");
    }

    // ---------------------------------------------------------------------------------------------------------
    // Multipart upload: public attachFile(url, T, partName, ...)
    // ---------------------------------------------------------------------------------------------------------

    @Test
    void attachFileWithMetadataPartIsSentAsMultipartFormData() throws Exception {
        server.enqueue(Reply.json(200, fixture(ATTACHMENT_JSON)));
        byte[] content = binaryContent();
        Comment metadata = new Comment.AddCommentBuilder().setText("metadata part").build();

        Attachment attachment = new SheetAttachmentResourcesImpl(smartsheet).attachFile(
                "sheets/1234/attachments", metadata, "metadata", new ByteArrayInputStream(content), "application/pdf", "data.pdf");

        assertThat(attachment.getName()).isEqualTo("Testing.PDF");
        List<Part> parts = assertMultipartRequest(server.request(0), "/1.1/sheets/1234/attachments");
        assertThat(parts).hasSize(2);
        assertThat(parts.get(0).disposition()).isEqualTo("form-data; name=\"metadata\"");
        assertThat(parts.get(0).header("content-type")).isEqualTo("application/json; charset=UTF-8");
        assertThat(new String(parts.get(0).content, StandardCharsets.UTF_8)).isEqualTo(serializer.serialize(metadata));
        assertThat(parts.get(1).disposition()).isEqualTo("form-data; name=\"file\"; filename=\"data.pdf\"");
        assertThat(parts.get(1).header("content-type")).isEqualTo("application/pdf");
        assertThat(parts.get(1).content).isEqualTo(content);
    }

    @Test
    void multipartPartsCarryTheseHeadersAndTheRequestHasAKnownLength() throws Exception {
        server.enqueue(Reply.json(200, fixture(ATTACHMENT_JSON)));
        Comment metadata = new Comment.AddCommentBuilder().setText("x").build();

        new SheetAttachmentResourcesImpl(smartsheet).attachFile(
                "sheets/1234/attachments", metadata, "metadata", new ByteArrayInputStream(binaryContent()), "application/pdf", "d.pdf");

        List<Part> parts = assertMultipartRequest(server.request(0), "/1.1/sheets/1234/attachments");
        // exactly which headers each part carries (names only). 5.x no longer adds Content-Transfer-Encoding (4.x sent 8bit/binary)
        assertThat(parts.get(0).headers.keySet()).containsExactly("content-disposition", "content-type");
        assertThat(parts.get(1).headers.keySet()).containsExactly("content-disposition", "content-type");
        // the body is built in memory (so that it can be sent again on a retry), which means its length is known and
        // it is no longer sent chunked (4.x streamed the file part, so it was)
        assertThat(server.request(0).header("Transfer-Encoding")).isNull();
        assertThat(server.request(0).header("Content-Length")).isEqualTo(String.valueOf(server.request(0).body().length));
    }

    // ---------------------------------------------------------------------------------------------------------
    // Multipart uploads go through the SDK HttpClient: errors are raised and retries re-send the whole body
    // ---------------------------------------------------------------------------------------------------------

    @Test
    void discussionWithAttachmentRaisesTypedExceptionsForErrorResponses() throws Exception {
        File file = fileWith("note.txt", binaryContent());
        Discussion discussion = new Discussion.CreateDiscussionBuilder().setTitle("t")
                .setComment(new Comment.AddCommentBuilder().setText("c").build()).build();
        SheetDiscussionResourcesImpl resources = new SheetDiscussionResourcesImpl(smartsheet);

        server.enqueue(Reply.json(401, "{\"errorCode\":1002,\"message\":\"Your Access Token is invalid.\"}"));
        assertThatThrownBy(() -> resources.createDiscussionWithAttachment(1234L, discussion, file, "text/plain"))
                .isInstanceOf(AuthorizationException.class);

        server.enqueue(Reply.json(404, fixture("src/test/resources/notFoundError.json")));
        assertThatThrownBy(() -> resources.createDiscussionWithAttachment(1234L, discussion, file, "text/plain"))
                .isInstanceOf(ResourceNotFoundException.class);

        server.enqueue(Reply.json(400, "{\"errorCode\":1011,\"message\":\"A required header was missing or invalid\"}"));
        assertThatThrownBy(() -> resources.createDiscussionWithAttachment(1234L, discussion, file, "text/plain"))
                .isInstanceOf(InvalidRequestException.class);
    }

    @Test
    void publicMultipartAttachFileRaisesTypedExceptionsForErrorResponses() throws Exception {
        Comment metadata = new Comment.AddCommentBuilder().setText("x").build();
        SheetAttachmentResourcesImpl resources = new SheetAttachmentResourcesImpl(smartsheet);

        server.enqueue(Reply.json(404, fixture("src/test/resources/notFoundError.json")));
        assertThatThrownBy(() -> resources.attachFile("sheets/1234/attachments", metadata, "metadata",
                new ByteArrayInputStream(binaryContent()), "application/pdf", "d.pdf"))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void multipartUploadIsRetriedOnRateLimitWithTheCompleteBodyEachTime() throws Exception {
        List<Integer> backoffsAsked = new ArrayList<>();
        DefaultHttpClient fastRetries = new DefaultHttpClient() {
            @Override
            public long calcBackoff(int previousAttempts, long totalElapsedTimeMillis, com.smartsheet.api.models.Error error) {
                backoffsAsked.add(error.getErrorCode());
                return 1;
            }
        };
        SmartsheetImpl retrying = new SmartsheetImpl(server.url("/1.1/"), "accessToken", fastRetries, serializer);
        server.enqueue(Reply.json(429, "{\"errorCode\":4003,\"message\":\"Rate limit exceeded.\"}"));
        server.enqueue(Reply.json(200, fixture("src/test/resources/addDiscussionCommentWithAttachment.json")));
        byte[] content = binaryContent();
        File file = fileWith("note.txt", content);
        Comment comment = new Comment.AddCommentBuilder().setText("retry me").build();

        Comment created = new DiscussionCommentResourcesImpl(retrying).addCommentWithAttachment(1234L, 456L, comment, file, "text/plain");

        assertThat(created).isNotNull();
        assertThat(backoffsAsked).containsExactly(4003);
        assertThat(server.requests()).hasSize(2);
        for (int i = 0; i < 2; i++) {
            List<Part> parts = assertMultipartRequest(server.request(i), "/1.1/sheets/1234/discussions/456/comments");
            assertThat(parts).hasSize(2);
            assertThat(parts.get(1).content).isEqualTo(content);
        }
        assertThat(server.request(1).body()).isEqualTo(server.request(0).body());
    }

    // ---------------------------------------------------------------------------------------------------------
    // Streamed (non-multipart) attachment upload, which goes through DefaultHttpClient
    // ---------------------------------------------------------------------------------------------------------

    @Test
    void streamedAttachmentUploadSendsRawBodyWithDispositionHeader() throws Exception {
        server.enqueue(Reply.json(200, fixture(ATTACHMENT_JSON)));
        byte[] content = binaryContent();

        Attachment attachment = new SheetAttachmentResourcesImpl(smartsheet).attachFile(
                1234L, new ByteArrayInputStream(content), "application/pdf", content.length, "my file.pdf");

        assertThat(attachment.getName()).isEqualTo("Testing.PDF");
        RecordedRequest sent = server.request(0);
        assertThat(sent.method()).isEqualTo("POST");
        assertThat(sent.uri()).isEqualTo("/1.1/sheets/1234/attachments");
        assertThat(sent.body()).isEqualTo(content);
        assertThat(sent.header("Content-Disposition")).isEqualTo("attachment; filename=\"my+file.pdf\"");
        assertThat(sent.header("Content-Length")).isEqualTo(String.valueOf(content.length));
        assertThat(sent.header("Transfer-Encoding")).isNull();
        assertThat(sent.header("Authorization")).isEqualTo("Bearer accessToken");
        assertThat(sent.headers("Content-Type")).hasSize(1);
    }

    // ---------------------------------------------------------------------------------------------------------
    // helpers
    // ---------------------------------------------------------------------------------------------------------

    private static List<Part> assertMultipartRequest(RecordedRequest sent, String path) {
        assertThat(sent.method()).isEqualTo("POST");
        assertThat(sent.uri()).isEqualTo(path);
        assertThat(sent.header("Authorization")).isEqualTo("Bearer accessToken");
        assertThat(sent.header("User-Agent")).startsWith("Smartsheet Java SDK/");
        // exactly one Content-Type header, carrying the boundary the SDK generated
        assertThat(sent.headers("Content-Type")).hasSize(1);
        String contentType = sent.header("Content-Type");
        assertThat(contentType).startsWith("multipart/form-data; boundary=----");
        String boundary = contentType.substring("multipart/form-data; boundary=".length());
        return parse(sent.body(), boundary);
    }

    private static final class Part {
        private final Map<String, String> headers = new LinkedHashMap<>();
        private byte[] content;

        String header(String name) {
            return headers.get(name);
        }

        String disposition() {
            return headers.get("content-disposition");
        }
    }

    private static List<Part> parse(byte[] body, String boundary) {
        byte[] delimiter = ("--" + boundary).getBytes(StandardCharsets.ISO_8859_1);
        List<Part> parts = new ArrayList<>();
        int position = indexOf(body, delimiter, 0);
        assertThat(position).as("first boundary delimiter").isZero();
        while (true) {
            int start = position + delimiter.length;
            if (body[start] == '-' && body[start + 1] == '-') {
                break;
            }
            start += 2;
            int next = indexOf(body, delimiter, start);
            assertThat(next).as("closing boundary delimiter").isPositive();
            byte[] raw = Arrays.copyOfRange(body, start, next - 2);
            int headerEnd = indexOf(raw, "\r\n\r\n".getBytes(StandardCharsets.ISO_8859_1), 0);
            Part part = new Part();
            for (String line : new String(raw, 0, headerEnd, StandardCharsets.UTF_8).split("\r\n")) {
                int colon = line.indexOf(':');
                part.headers.put(line.substring(0, colon).trim().toLowerCase(Locale.ROOT), line.substring(colon + 1).trim());
            }
            part.content = Arrays.copyOfRange(raw, headerEnd + 4, raw.length);
            parts.add(part);
            position = next;
        }
        return parts;
    }

    private static int indexOf(byte[] haystack, byte[] needle, int from) {
        for (int i = from; i <= haystack.length - needle.length; i++) {
            if (matchesAt(haystack, needle, i)) {
                return i;
            }
        }
        return -1;
    }

    private static boolean matchesAt(byte[] haystack, byte[] needle, int offset) {
        for (int j = 0; j < needle.length; j++) {
            if (haystack[offset + j] != needle[j]) {
                return false;
            }
        }
        return true;
    }
}
