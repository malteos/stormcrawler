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
import static com.github.tomakehurst.wiremock.client.WireMock.configureFor;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.stubFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.client.WireMock;
import com.github.tomakehurst.wiremock.core.Options;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import crawlercommons.robots.BaseRobotRules;
import java.lang.reflect.Field;
import java.util.List;
import org.apache.storm.Config;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Tests that every hop of a redirected robots.txt fetch is captured for archiving, see {@link
 * RobotsTxtFetch}.
 */
class HttpRobotRulesParserCaptureRedirectTest {

    private static final int[] ports = {8100, 8101, 8102};

    private static final String ROBOTS_TXT =
            "User-agent: this_is_only_a_test\nDisallow: /restricted/\n";

    private Config conf;

    private Protocol protocol;

    private final String url0 = "http://localhost:" + ports[0];
    private final String url1 = "http://localhost:" + ports[1];
    private final String url2 = "http://localhost:" + ports[2];

    private final MockServer mockServer0 =
            new MockServer(WireMockConfiguration.options().port(ports[0]));
    private final MockServer mockServer1 =
            new MockServer(WireMockConfiguration.options().port(ports[1]));
    private final MockServer mockServer2 =
            new MockServer(WireMockConfiguration.options().port(ports[2]));

    @BeforeEach
    void setUp() throws Exception {
        mockServer0.start();
        mockServer1.start();
        mockServer2.start();
        resetProtocolFactory();
        conf = new Config();
        conf.put("http.agent.name", "this_is_only_a_test");
        conf.put("http.store.headers", true);
        conf.put(HttpRobotRulesParser.CAPTURE_PARAM_KEY, true);
        ProtocolFactory protocolFactory = ProtocolFactory.getInstance(conf);
        protocol = protocolFactory.getProtocol("http")[0];
    }

    @AfterEach
    void tearDown() {
        mockServer0.stop();
        mockServer1.stop();
        mockServer2.stop();
    }

    /**
     * The protocol factory is a singleton, reset it so that each test gets its own configuration.
     */
    private static void resetProtocolFactory() throws ReflectiveOperationException {
        Field instance = ProtocolFactory.class.getDeclaredField("single_instance");
        instance.setAccessible(true);
        instance.set(null, null);
    }

    private static void stubRedirect(MockServer server, String path, String location) {
        configureFor(server.getClient());
        stubFor(
                get(urlPathEqualTo(path))
                        .willReturn(
                                aResponse()
                                        .withHeader("location", location)
                                        .withBody("")
                                        .withStatus(301)));
    }

    private static void stubRobotsTxt(MockServer server, String path) {
        configureFor(server.getClient());
        stubFor(
                get(urlPathEqualTo(path))
                        .willReturn(aResponse().withBody(ROBOTS_TXT).withStatus(200)));
    }

    private List<RobotsTxtFetch> getFetches(HttpRobotRulesParser parser, String baseUrl) {
        BaseRobotRules rules = parser.getRobotRulesSet(protocol, baseUrl);
        return ((RobotRules) rules).getFetches();
    }

    private HttpRobotRulesParser newParser() {
        HttpRobotRulesParser parser = new HttpRobotRulesParser();
        parser.setConf(conf);
        return parser;
    }

    @Test
    void testCaptureEveryHopOfARedirectChain() {
        stubRedirect(mockServer0, "/robots.txt", url1 + "/robots.txt");
        stubRedirect(mockServer1, "/robots.txt", url2 + "/robots.txt");
        stubRobotsTxt(mockServer2, "/robots.txt");

        List<RobotsTxtFetch> fetches = getFetches(newParser(), url0);
        Assertions.assertEquals(
                3, fetches.size(), "each hop of the redirect chain must be captured");
        Assertions.assertEquals(
                url0 + "/robots.txt", fetches.get(0).getUrl(), "wrong URL for the first hop");
        Assertions.assertEquals(
                url1 + "/robots.txt", fetches.get(1).getUrl(), "wrong URL for the second hop");
        Assertions.assertEquals(
                url2 + "/robots.txt", fetches.get(2).getUrl(), "wrong URL for the final hop");
        Assertions.assertEquals(301, fetches.get(0).getStatusCode(), "the first hop is a redirect");
        Assertions.assertEquals(200, fetches.get(2).getStatusCode(), "the final hop is a 200");
    }

    @Test
    void testCaptureRedirectToNonRootPath() {
        stubRedirect(mockServer0, "/robots.txt", url1 + "/static/robots-file.txt");
        stubRobotsTxt(mockServer1, "/static/robots-file.txt");

        List<RobotsTxtFetch> fetches = getFetches(newParser(), url0);
        Assertions.assertEquals(
                2, fetches.size(), "a redirect away from /robots.txt must be captured too");
        Assertions.assertEquals(
                url1 + "/static/robots-file.txt",
                fetches.get(1).getUrl(),
                "the captured URL must be the redirect target, not the original robots.txt URL");
    }

    @Test
    void testCaptureRedirectWithoutLocation() {
        configureFor(mockServer0.getClient());
        stubFor(
                get(urlPathEqualTo("/robots.txt"))
                        .willReturn(aResponse().withBody("").withStatus(301)));

        List<RobotsTxtFetch> fetches = getFetches(newParser(), url0);
        Assertions.assertEquals(
                1, fetches.size(), "a redirect without Location header yields a single response");
        Assertions.assertEquals(301, fetches.get(0).getStatusCode(), "wrong status code captured");
    }

    @Test
    void testCaptureStopsAtMaxRedirects() {
        // a robots.txt redirecting to itself: the parser gives up after 5 consecutive redirects
        stubRedirect(mockServer0, "/robots.txt", url0 + "/robots.txt");

        List<RobotsTxtFetch> fetches = getFetches(newParser(), url0);
        Assertions.assertEquals(
                6,
                fetches.size(),
                "a redirect loop must capture the initial request and the 5 hops which followed");
    }

    @Test
    void testCaptureRedirectWhenTargetRulesAreCached() {
        stubRobotsTxt(mockServer1, "/robots.txt");
        stubRedirect(mockServer0, "/robots.txt", url1 + "/robots.txt");

        // the same parser instance throughout, so that the shared caches are not rebuilt
        HttpRobotRulesParser parser = newParser();

        List<RobotsTxtFetch> direct = getFetches(parser, url1);
        Assertions.assertEquals(1, direct.size(), "the target robots.txt must be captured once");

        // the rules of the redirect target are now cached, but the redirect itself was fetched
        List<RobotsTxtFetch> redirected = getFetches(parser, url0);
        Assertions.assertEquals(
                1,
                redirected.size(),
                "the redirect response must be captured even when the target rules are cached");
        Assertions.assertEquals(
                url0 + "/robots.txt",
                redirected.get(0).getUrl(),
                "only the hop which was actually fetched must be captured");

        // and the cached rules must not have been polluted with the payload
        List<RobotsTxtFetch> cached = getFetches(parser, url1);
        Assertions.assertTrue(
                cached.isEmpty(), "the shared cache must never retain the captured payloads");
    }

    private static class MockServer extends WireMockServer {
        public MockServer(Options options) {
            super(options);
        }

        public WireMock getClient() {
            return client;
        }
    }
}
