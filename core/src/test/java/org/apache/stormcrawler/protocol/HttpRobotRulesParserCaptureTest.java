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

package org.apache.stormcrawler.protocol;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.stubFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;

import com.github.tomakehurst.wiremock.junit5.WireMockRuntimeInfo;
import com.github.tomakehurst.wiremock.junit5.WireMockTest;
import crawlercommons.robots.BaseRobotRules;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.apache.http.HttpHeaders;
import org.apache.storm.Config;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Tests the capture of robots.txt responses for archiving, see {@link RobotsTxtFetch}. */
@WireMockTest
class HttpRobotRulesParserCaptureTest {

    private static final String ROBOTS_TXT =
            "User-agent: this_is_only_a_test\nDisallow: /restricted/\n";

    private Config conf;

    private Protocol protocol;

    @BeforeEach
    void setUp() throws Exception {
        resetProtocolFactory();
        conf = new Config();
        conf.put("http.agent.name", "this_is_only_a_test");
        // required for the responses to carry the verbatim HTTP headers
        conf.put("http.store.headers", true);
        conf.put(HttpRobotRulesParser.CAPTURE_PARAM_KEY, true);
        ProtocolFactory protocolFactory = ProtocolFactory.getInstance(conf);
        protocol = protocolFactory.getProtocol("http")[0];
    }

    /**
     * The protocol factory is a singleton, reset it so that each test gets its own configuration.
     */
    private static void resetProtocolFactory() throws ReflectiveOperationException {
        Field instance = ProtocolFactory.class.getDeclaredField("single_instance");
        instance.setAccessible(true);
        instance.set(null, null);
    }

    private static List<RobotsTxtFetch> getFetches(Config conf, Protocol protocol, String baseUrl) {
        HttpRobotRulesParser parser = new HttpRobotRulesParser();
        parser.setConf(conf);
        BaseRobotRules rules = parser.getRobotRulesSet(protocol, baseUrl);
        Assertions.assertInstanceOf(
                RobotRules.class, rules, "the parser must return the tracking wrapper");
        return ((RobotRules) rules).getFetches();
    }

    @Test
    void testNothingCapturedByDefault(WireMockRuntimeInfo wmRuntimeInfo) throws Exception {
        stubFor(
                get(urlPathEqualTo("/robots.txt"))
                        .willReturn(aResponse().withBody(ROBOTS_TXT).withStatus(200)));
        Config defaultConf = new Config();
        defaultConf.putAll(conf);
        defaultConf.remove(HttpRobotRulesParser.CAPTURE_PARAM_KEY);

        List<RobotsTxtFetch> fetches =
                getFetches(defaultConf, protocol, wmRuntimeInfo.getHttpBaseUrl());
        Assertions.assertTrue(
                fetches.isEmpty(), "no robots.txt must be captured unless capturing is enabled");
    }

    @Test
    void testCaptureSuccessfulResponse(WireMockRuntimeInfo wmRuntimeInfo) {
        stubFor(
                get(urlPathEqualTo("/robots.txt"))
                        .willReturn(
                                aResponse()
                                        .withBody(ROBOTS_TXT)
                                        .withHeader(HttpHeaders.CONTENT_TYPE, "text/plain")
                                        .withStatus(200)));

        List<RobotsTxtFetch> fetches = getFetches(conf, protocol, wmRuntimeInfo.getHttpBaseUrl());
        Assertions.assertEquals(1, fetches.size(), "exactly one robots.txt must be captured");

        RobotsTxtFetch fetch = fetches.get(0);
        Assertions.assertEquals(
                wmRuntimeInfo.getHttpBaseUrl() + "/robots.txt",
                fetch.getUrl(),
                "the captured URL must be the robots.txt URL");
        Assertions.assertEquals(200, fetch.getStatusCode(), "wrong status code captured");
        Assertions.assertEquals(
                ROBOTS_TXT,
                new String(fetch.getContent(), StandardCharsets.UTF_8),
                "the captured payload must be the robots.txt served");
        Assertions.assertNotNull(
                fetch.getMetadata().getFirstValue(ProtocolResponse.RESPONSE_HEADERS_KEY),
                "the verbatim response headers are needed to write a WARC response record");
        Assertions.assertNotNull(
                fetch.getMetadata().getFirstValue(ProtocolResponse.REQUEST_HEADERS_KEY),
                "the verbatim request headers are needed to write a WARC request record");
    }

    @Test
    void testCaptureEmptyRobotsTxt(WireMockRuntimeInfo wmRuntimeInfo) {
        stubFor(
                get(urlPathEqualTo("/robots.txt"))
                        .willReturn(aResponse().withBody("").withStatus(200)));

        List<RobotsTxtFetch> fetches = getFetches(conf, protocol, wmRuntimeInfo.getHttpBaseUrl());
        Assertions.assertEquals(1, fetches.size(), "an empty robots.txt must be captured as well");
        Assertions.assertEquals(
                0, fetches.get(0).getContent().length, "the captured payload must be empty");
    }

    @Test
    void testCaptureResponseWithoutContentType(WireMockRuntimeInfo wmRuntimeInfo) {
        stubFor(
                get(urlPathEqualTo("/robots.txt"))
                        .willReturn(aResponse().withBody(ROBOTS_TXT).withStatus(200)));

        List<RobotsTxtFetch> fetches = getFetches(conf, protocol, wmRuntimeInfo.getHttpBaseUrl());
        Assertions.assertEquals(
                1, fetches.size(), "a response without Content-Type must still be captured");
    }

    @Test
    void testCaptureErrorResponses(WireMockRuntimeInfo wmRuntimeInfo) {
        for (int statusCode : new int[] {403, 404, 429, 500, 503}) {
            stubFor(
                    get(urlPathEqualTo("/robots.txt"))
                            .willReturn(aResponse().withBody("").withStatus(statusCode)));

            List<RobotsTxtFetch> fetches =
                    getFetches(conf, protocol, wmRuntimeInfo.getHttpBaseUrl());
            Assertions.assertEquals(
                    1,
                    fetches.size(),
                    "an unsuccessful robots.txt response must be captured too: " + statusCode);
            Assertions.assertEquals(
                    statusCode,
                    fetches.get(0).getStatusCode(),
                    "wrong status code captured for " + statusCode);
        }
    }

    @Test
    void testNotCapturedWhenServedFromCache(WireMockRuntimeInfo wmRuntimeInfo) {
        stubFor(
                get(urlPathEqualTo("/robots.txt"))
                        .willReturn(aResponse().withBody(ROBOTS_TXT).withStatus(200)));

        // the same parser instance, so that the shared caches are not rebuilt in between
        HttpRobotRulesParser parser = new HttpRobotRulesParser();
        parser.setConf(conf);

        BaseRobotRules first = parser.getRobotRulesSet(protocol, wmRuntimeInfo.getHttpBaseUrl());
        Assertions.assertEquals(
                1, ((RobotRules) first).getFetches().size(), "the first call must capture");

        BaseRobotRules second = parser.getRobotRulesSet(protocol, wmRuntimeInfo.getHttpBaseUrl());
        Assertions.assertTrue(
                ((RobotRules) second).getFetches().isEmpty(),
                "rules served from the cache must not carry the payload again");
    }

    @Test
    void testCaptureTruncatedRobotsTxt(WireMockRuntimeInfo wmRuntimeInfo) {
        StringBuilder large = new StringBuilder("User-agent: *\n");
        while (large.length() < 8192) {
            large.append("Disallow: /some/rather/long/path/to/pad/the/response/\n");
        }
        stubFor(
                get(urlPathEqualTo("/robots.txt"))
                        .willReturn(aResponse().withBody(large.toString()).withStatus(200)));

        Config truncatingConf = new Config();
        truncatingConf.putAll(conf);
        truncatingConf.put("http.robots.content.limit", 1024);

        List<RobotsTxtFetch> fetches =
                getFetches(truncatingConf, protocol, wmRuntimeInfo.getHttpBaseUrl());
        Assertions.assertEquals(1, fetches.size(), "a truncated robots.txt must be captured");
        RobotsTxtFetch fetch = fetches.get(0);
        Assertions.assertTrue(
                fetch.getContent().length <= 2048,
                "the captured payload must respect http.robots.content.limit");
        Assertions.assertEquals(
                "true",
                fetch.getMetadata().getFirstValue(ProtocolResponse.TRIMMED_RESPONSE_KEY),
                "the truncation must be recorded so that WARC-Truncated can be written");
    }

    @Test
    void testNothingCapturedOnFetchError() {
        // nothing is listening on this port, the fetch throws and is swallowed by the parser
        List<RobotsTxtFetch> fetches = getFetches(conf, protocol, "http://localhost:1/");
        Assertions.assertTrue(
                fetches.isEmpty(), "a robots.txt which could not be fetched must not be captured");
    }
}
