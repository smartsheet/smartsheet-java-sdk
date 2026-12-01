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

package com.smartsheet.api.sdktest.errors;

import com.github.tomakehurst.wiremock.http.RequestMethod;
import com.github.tomakehurst.wiremock.verification.LoggedRequest;
import com.smartsheet.api.Smartsheet;
import com.smartsheet.api.WiremockClient;
import com.smartsheet.api.WiremockClientWrapper;
import com.smartsheet.api.sdktest.Utils;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The SDK retries a request that the API rejects with error code 4003 (rate limit exceeded). The WireMock scenario behind
 * "/errors/rate-limit-retry" answers the first request with HTTP 429 and error code 4003, and every later one with HTTP 200.
 * The scenario state lives in WireMock, so it is reset before and after each test.
 */
public class TestRateLimitRetry {
    private static final String TEST_NAME = "/errors/rate-limit-retry";
    private static final long TEST_SHEET_ID = 1234567890123456L;
    // before the first retry the SDK waits 1 second plus up to 1 second of jitter
    private static final long MIN_BACKOFF_MILLIS = 1000;

    private WiremockClientWrapper wrapper;
    private String requestId;

    @BeforeEach
    void setUp() {
        requestId = UUID.randomUUID().toString();
        wrapper = Utils.createWiremockSmartsheetClient(TEST_NAME, requestId);
        wrapper.getWiremockClient().resetScenarios();
    }

    @AfterEach
    void tearDown() {
        wrapper.getWiremockClient().resetScenarios();
    }

    @Test
    void testRequestRejectedWithErrorCode4003IsRetriedAndSucceeds() throws Exception {
        Smartsheet smartsheet = wrapper.getSmartsheet();

        int version = smartsheet.sheetResources().getSheetVersion(TEST_SHEET_ID);

        assertThat(version).isEqualTo(7);
    }

    @Test
    void testRequestRejectedWithErrorCode4003IsSentAgainOnceAfterTheBackoff() throws Exception {
        Smartsheet smartsheet = wrapper.getSmartsheet();
        WiremockClient wiremockClient = wrapper.getWiremockClient();

        long start = System.nanoTime();
        smartsheet.sheetResources().getSheetVersion(TEST_SHEET_ID);
        long elapsedMillis = (System.nanoTime() - start) / 1_000_000;

        List<LoggedRequest> requests = wiremockClient.findAllWiremockRequests(requestId);
        assertThat(requests).hasSize(2);
        assertThat(requests).allSatisfy(request -> {
            assertThat(request.getMethod()).isEqualTo(RequestMethod.GET);
            assertThat(URI.create(request.getUrl()).getPath()).isEqualTo("/2.0/sheets/" + TEST_SHEET_ID + "/version");
        });
        assertThat(elapsedMillis).isGreaterThanOrEqualTo(MIN_BACKOFF_MILLIS);
    }
}
