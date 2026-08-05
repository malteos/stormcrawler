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

package org.apache.stormcrawler.bolt;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.stubFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.awaitility.Awaitility.await;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.github.tomakehurst.wiremock.junit5.WireMockRuntimeInfo;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.apache.storm.tuple.Tuple;
import org.apache.storm.utils.Utils;
import org.apache.stormcrawler.Constants;
import org.apache.stormcrawler.Metadata;
import org.apache.stormcrawler.TestOutputCollector;
import org.apache.stormcrawler.persistence.Status;
import org.apache.stormcrawler.protocol.HttpRobotRulesParser;
import org.apache.stormcrawler.protocol.ProtocolResponse;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Tests that the fetcher emits the robots.txt responses it fetched on the {@link
 * Constants#RobotsStreamName} stream, so that they can be archived.
 */
class FetcherBoltRobotsCaptureTest extends AbstractFetcherBoltTest {

    private static final String ROBOTS_TXT =
            "User-agent: *\nDisallow: /restricted/\nSitemap: http://localhost/sitemap.xml\n";

    @BeforeEach
    void setUpContext() {
        bolt = new FetcherBolt();
    }

    private static Map<String, Object> config(boolean capture) {
        Map<String, Object> config = new HashMap<>();
        config.put("http.agent.name", "this_is_only_a_test");
        config.put("http.store.headers", true);
        config.put(ProtocolResponse.PROTOCOL_MD_PREFIX_PARAM, "protocol.");
        // do not send the discovered sitemap down the topology, it is not what is tested here
        config.put("sitemap.discovery", false);
        if (capture) {
            config.put(HttpRobotRulesParser.CAPTURE_PARAM_KEY, true);
        }
        return config;
    }

    private static void stubRobotsTxt() {
        stubFor(
                get(urlPathEqualTo("/robots.txt"))
                        .willReturn(
                                aResponse()
                                        .withBody(ROBOTS_TXT)
                                        .withHeader("Content-Type", "text/plain")
                                        .withStatus(200)));
    }

    @Test
    void testNothingEmittedWhenCaptureDisabled(WireMockRuntimeInfo wmRuntimeInfo) throws Exception {
        stubRobotsTxt();
        stubFor(get(urlPathEqualTo("/index.html")).willReturn(aResponse().withBody("hello")));

        TestOutputCollector output = fetch(wmRuntimeInfo, config(false), "/index.html");
        Assertions.assertEquals(
                0,
                output.getEmitted(Constants.RobotsStreamName).size(),
                "nothing must be emitted on the robots stream unless capturing is enabled");
        Assertions.assertEquals(
                1, output.getEmitted(Utils.DEFAULT_STREAM_ID).size(), "the page must be fetched");
    }

    @Test
    void testRobotsTxtEmitted(WireMockRuntimeInfo wmRuntimeInfo) throws Exception {
        stubRobotsTxt();
        stubFor(get(urlPathEqualTo("/index.html")).willReturn(aResponse().withBody("hello")));

        TestOutputCollector output = fetch(wmRuntimeInfo, config(true), "/index.html");

        List<List<Object>> robotsTuples = output.getEmitted(Constants.RobotsStreamName);
        Assertions.assertEquals(1, robotsTuples.size(), "the robots.txt must be emitted once");

        List<Object> tuple = robotsTuples.get(0);
        Assertions.assertEquals(
                "http://localhost:" + wmRuntimeInfo.getHttpPort() + "/robots.txt",
                tuple.get(0),
                "the first field must be the robots.txt URL");
        Assertions.assertEquals(
                ROBOTS_TXT,
                new String((byte[]) tuple.get(1), StandardCharsets.UTF_8),
                "the second field must be the robots.txt payload");

        Metadata metadata = (Metadata) tuple.get(2);
        Assertions.assertNotNull(
                metadata.getFirstValue(ProtocolResponse.RESPONSE_HEADERS_KEY, "protocol."),
                "the protocol metadata must be prefixed like it is for pages");
        Assertions.assertEquals(
                "200", metadata.getFirstValue("fetch.statusCode"), "wrong status code in metadata");
    }

    @Test
    void testRobotsTxtEmittedForDeniedUrl(WireMockRuntimeInfo wmRuntimeInfo) throws Exception {
        stubRobotsTxt();

        TestOutputCollector output = fetch(wmRuntimeInfo, config(true), "/restricted/index.html");

        Assertions.assertEquals(
                1,
                output.getEmitted(Constants.RobotsStreamName).size(),
                "a URL denied by robots.txt is exactly when the robots.txt must be archived");
        Assertions.assertEquals(
                0,
                output.getEmitted(Utils.DEFAULT_STREAM_ID).size(),
                "the denied URL must not be fetched");

        List<List<Object>> statusTuples = output.getEmitted(Constants.StatusStreamName);
        Assertions.assertEquals(1, statusTuples.size(), "the denial must still be reported");
        Assertions.assertEquals(
                Status.ERROR, statusTuples.get(0).get(2), "wrong status for a denied URL");
        Assertions.assertEquals(
                "robots.txt",
                ((Metadata) statusTuples.get(0).get(1)).getFirstValue(Constants.STATUS_ERROR_CAUSE),
                "wrong error cause for a denied URL");
    }

    @Test
    void testRobotsTxtEmittedOnlyOncePerHost(WireMockRuntimeInfo wmRuntimeInfo) throws Exception {
        stubRobotsTxt();
        stubFor(get(urlPathEqualTo("/index.html")).willReturn(aResponse().withBody("hello")));
        stubFor(get(urlPathEqualTo("/second.html")).willReturn(aResponse().withBody("hello")));

        TestOutputCollector output = fetch(wmRuntimeInfo, config(true), "/index.html");
        Assertions.assertEquals(
                1, output.getEmitted(Constants.RobotsStreamName).size(), "expected one capture");

        // a second URL on the same host: the rules now come from the cache
        Tuple second = mock(Tuple.class);
        when(second.getSourceComponent()).thenReturn("source");
        when(second.getStringByField("url"))
                .thenReturn("http://localhost:" + wmRuntimeInfo.getHttpPort() + "/second.html");
        when(second.getValueByField("metadata")).thenReturn(null);
        bolt.execute(second);

        await().atMost(30, TimeUnit.SECONDS)
                .until(() -> output.getEmitted(Utils.DEFAULT_STREAM_ID).size() > 1);

        Assertions.assertEquals(
                1,
                output.getEmitted(Constants.RobotsStreamName).size(),
                "a robots.txt served from the cache must not be archived again");
    }
}
