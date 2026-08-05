/*
 * Licensed to the Apache Software Foundation (ASF) under one or more
 * contributor license agreements.  See the NOTICE file distributed with
 * this work for additional information regarding copyright ownership.
 * The ASF licenses this file to you under the Apache License, Version 2.0
 * (the "License"); you may not use this file except in compliance with
 * the License.  You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.apache.stormcrawler.util;

import java.util.HashMap;
import java.util.Map;
import org.apache.http.HttpHeaders;
import org.apache.stormcrawler.Metadata;
import org.apache.stormcrawler.protocol.RobotsTxtFetch;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/** Tests the restrictions on which captured robots.txt responses get archived. */
class RobotsTxtCaptureFilterTest {

    private static final byte[] CONTENT = new byte[] {'a'};

    private static RobotsTxtFetch fetch(String url, int statusCode, String contentType) {
        Metadata metadata = new Metadata();
        if (contentType != null) {
            metadata.setValue(HttpHeaders.CONTENT_TYPE, contentType);
        }
        return new RobotsTxtFetch(url, CONTENT, statusCode, metadata);
    }

    private static RobotsTxtCaptureFilter filter(Object... keyValues) {
        Map<String, Object> conf = new HashMap<>();
        // the URL filters used when http.robots.capture.filter.url is enabled
        conf.put("urlfilters.config.file", "test.urlfilterbolt.json");
        for (int i = 0; i < keyValues.length; i += 2) {
            conf.put((String) keyValues[i], keyValues[i + 1]);
        }
        RobotsTxtCaptureFilter captureFilter = new RobotsTxtCaptureFilter();
        captureFilter.configure(conf);
        return captureFilter;
    }

    @Test
    void testEverythingArchivedByDefault() {
        RobotsTxtCaptureFilter captureFilter = filter();
        Assertions.assertTrue(
                captureFilter.isAllowed(
                        fetch("http://example.com/robots.txt", 200, "text/html"), null),
                "no restriction is enabled by default");
        Assertions.assertTrue(
                captureFilter.isAllowed(fetch("http://example.com/static/x.css", 200, null), null),
                "no restriction is enabled by default, whatever the URL");
        Assertions.assertTrue(
                captureFilter.isAllowed(fetch("not a url at all", 200, null), null),
                "without any restriction the URL is not even parsed");
    }

    @Test
    void testFilterUrlSkipsRejectedRedirectTargets() {
        RobotsTxtCaptureFilter captureFilter =
                filter(RobotsTxtCaptureFilter.FILTER_URL_PARAM_KEY, true);
        Assertions.assertFalse(
                captureFilter.isAllowed(
                        fetch("http://example.com/static/robots.css", 200, null), null),
                "a redirect target rejected by the URL filters must not be archived");
        Assertions.assertTrue(
                captureFilter.isAllowed(
                        fetch("http://example.com/static/robots.html", 200, null), null),
                "a redirect target accepted by the URL filters must be archived");
    }

    @Test
    void testFilterUrlExemptsRobotsTxtPath() {
        // rejected by the URL filters, but its path is /robots.txt
        RobotsTxtFetch atRoot = fetch("file:///robots.txt", 200, null);

        Assertions.assertTrue(
                filter(RobotsTxtCaptureFilter.FILTER_URL_PARAM_KEY, true).isAllowed(atRoot, null),
                "RFC 9309 considers the /robots.txt URI implicitly allowed");
        Assertions.assertFalse(
                filter(
                                RobotsTxtCaptureFilter.FILTER_URL_PARAM_KEY,
                                true,
                                RobotsTxtCaptureFilter.FILTER_URL_ALWAYS_PARAM_KEY,
                                true)
                        .isAllowed(atRoot, null),
                "filter.url.always must drop the /robots.txt exemption");
    }

    @Test
    void testFilterMime() {
        RobotsTxtCaptureFilter captureFilter =
                filter(RobotsTxtCaptureFilter.FILTER_MIME_PARAM_KEY, true);
        Assertions.assertTrue(
                captureFilter.isAllowed(
                        fetch("http://example.com/robots.txt", 200, "text/plain"), null),
                "text/plain is in the default accept list");
        Assertions.assertTrue(
                captureFilter.isAllowed(
                        fetch("http://example.com/robots.txt", 200, "text/plain; charset=utf-8"),
                        null),
                "the Content-Type parameters must be ignored");
        Assertions.assertTrue(
                captureFilter.isAllowed(
                        fetch("http://example.com/robots.txt", 200, "TEXT/PLAIN"), null),
                "the media type comparison must be case insensitive");
        Assertions.assertFalse(
                captureFilter.isAllowed(
                        fetch("http://example.com/robots.txt", 200, "text/html"), null),
                "a robots.txt served as HTML must not be archived");
        Assertions.assertTrue(
                captureFilter.isAllowed(fetch("http://example.com/robots.txt", 200, null), null),
                "a response without Content-Type must not be dropped");
        Assertions.assertTrue(
                captureFilter.isAllowed(
                        fetch("http://example.com/robots.txt", 404, "text/html"), null),
                "the MIME restriction only applies to successful responses");
    }

    @Test
    void testCustomMimeAcceptList() {
        RobotsTxtCaptureFilter captureFilter =
                filter(
                        RobotsTxtCaptureFilter.FILTER_MIME_PARAM_KEY,
                        true,
                        RobotsTxtCaptureFilter.FILTER_MIME_ACCEPT_PARAM_KEY,
                        "application/robots");
        Assertions.assertTrue(
                captureFilter.isAllowed(
                        fetch("http://example.com/robots.txt", 200, "application/robots"), null),
                "the configured media type must be accepted");
        Assertions.assertFalse(
                captureFilter.isAllowed(
                        fetch("http://example.com/robots.txt", 200, "text/plain"), null),
                "the configured accept list must replace the default one");
    }

    @Test
    void testInvalidUrlNotArchived() {
        RobotsTxtCaptureFilter captureFilter =
                filter(RobotsTxtCaptureFilter.FILTER_MIME_PARAM_KEY, true);
        Assertions.assertFalse(
                captureFilter.isAllowed(fetch("h ttp://not a url", 200, "text/plain"), null),
                "a response whose URL cannot be parsed must not be archived");
    }

    @Test
    void testCheckRobotsSkippedForRobotsTxtPath() {
        RobotsTxtCaptureFilter captureFilter =
                filter(RobotsTxtCaptureFilter.CHECK_ROBOTS_PARAM_KEY, true);
        // a null protocol factory would throw if the rules were looked up
        Assertions.assertTrue(
                captureFilter.isAllowed(fetch("http://example.com/robots.txt", 200, null), null),
                "the rules must not be looked up for a URL which is itself a /robots.txt");
    }
}
