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

import com.smartsheet.api.models.Attachment;
import com.smartsheet.api.models.Comment;
import com.smartsheet.api.models.Discussion;
import com.smartsheet.api.models.User;
import com.smartsheet.api.models.enums.AttachmentParentType;
import com.smartsheet.api.models.enums.AttachmentSubType;
import com.smartsheet.api.models.enums.AttachmentType;
import com.smartsheet.api.models.enums.ParentType;

import java.time.Instant;
import java.util.Date;
import java.util.List;

/**
 * The objects the file-upload WireMock mappings (discussions, comments and attachments with a file) return, as the SDK is
 * expected to deserialize them. The values mirror the response bodies of those mappings in smartsheet-sdk-tests.
 */
public final class UploadResponseFixtures {
    public static final long SHEET_ID = 1234567890123456L;
    public static final long ROW_ID = 2345678901234567L;
    public static final long DISCUSSION_ID = 3456789012345678L;
    public static final long COMMENT_ID = 7890123456789012L;
    public static final long ATTACHMENT_ID = 4583173393803140L;

    public static final String FILE_NAME = "notes.txt";
    public static final String FILE_CONTENT = "Notes for the review";
    public static final String FILE_CONTENT_TYPE = "text/plain";

    private static final Date CREATED_AT = Date.from(Instant.parse("2025-01-15T10:30:00Z"));
    private static final Date MODIFIED_AT = Date.from(Instant.parse("2025-01-15T10:31:00Z"));

    private UploadResponseFixtures() {
    }

    public static User user() {
        User user = new User();
        user.setName("Jane Doe");
        user.setEmail("jane.doe@example.com");
        return user;
    }

    public static Attachment attachment(AttachmentParentType parentType, long parentId) {
        Attachment attachment = new Attachment()
                .setParentId(parentId)
                .setParentType(parentType)
                .setAttachmentType(AttachmentType.FILE)
                .setAttachmentSubType(AttachmentSubType.DOCUMENT)
                .setMimeType(FILE_CONTENT_TYPE)
                .setName(FILE_NAME)
                .setSizeInKb(1L)
                .setUrl("https://api.smartsheet.com/2.0/files/notes-download-token")
                .setUrlExpiresInMillis(120000L)
                .setCreatedAt(CREATED_AT)
                .setCreatedBy(user());
        attachment.setId(ATTACHMENT_ID);
        return attachment;
    }

    public static Comment comment() {
        Comment comment = new Comment()
                .setDiscussionId(DISCUSSION_ID)
                .setText("See the attached notes")
                .setCreatedAt(CREATED_AT)
                .setModifiedAt(MODIFIED_AT)
                .setCreatedBy(user())
                .setAttachments(List.of(attachment(AttachmentParentType.COMMENT, COMMENT_ID)));
        comment.setId(COMMENT_ID);
        return comment;
    }

    public static Discussion discussion(ParentType parentType, long parentId) {
        Discussion discussion = new Discussion()
                .setTitle("Review needed")
                .setAccessLevel("OWNER")
                .setParentId(parentId)
                .setParentType(parentType)
                .setReadOnly(false)
                .setCommentCount(1)
                .setLastCommentedAt(CREATED_AT)
                .setLastCommentedUser(user())
                .setCreatedBy(user())
                .setComments(List.of(comment()))
                .setCommentAttachments(List.of(attachment(AttachmentParentType.COMMENT, COMMENT_ID)));
        discussion.setId(DISCUSSION_ID);
        return discussion;
    }

    /** The attachment the "required properties" mappings return: the spec marks nothing as required, so only the id. */
    public static Attachment attachmentWithIdOnly() {
        Attachment attachment = new Attachment();
        attachment.setId(ATTACHMENT_ID);
        return attachment;
    }

    /** The comment the "required properties" mappings return: only the id. */
    public static Comment commentWithIdOnly() {
        Comment comment = new Comment();
        comment.setId(COMMENT_ID);
        return comment;
    }

    /** The discussion the "required properties" mappings return: only the id. */
    public static Discussion discussionWithIdOnly() {
        Discussion discussion = new Discussion();
        discussion.setId(DISCUSSION_ID);
        return discussion;
    }
}
