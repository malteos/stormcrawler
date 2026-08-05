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

import java.util.Collections;
import org.apache.stormcrawler.Metadata;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

class RobotsTxtFetchTest {

    @Test
    void testMissingPayloadNormalisedToEmpty() {
        /*
         * A response without a body must not yield a null payload: the WARC record formats
         * dereference the content length whenever the HTTP headers were stored verbatim.
         */
        RobotsTxtFetch fetch =
                new RobotsTxtFetch(
                        "https://www.example.org/robots.txt",
                        new ProtocolResponse(null, 204, new Metadata()));
        Assertions.assertNotNull(fetch.getContent(), "a missing payload must become an empty one");
        Assertions.assertEquals(0, fetch.getContent().length, "the payload must be empty");
        Assertions.assertEquals(204, fetch.getStatusCode(), "wrong status code");
    }

    @Test
    void testMissingMetadataNormalisedToEmpty() {
        RobotsTxtFetch fetch =
                new RobotsTxtFetch("https://www.example.org/robots.txt", new byte[0], 200, null);
        Assertions.assertNotNull(fetch.getMetadata(), "the metadata must never be null");
    }

    @Test
    void testRobotRulesHaveNoFetchesByDefault() {
        RobotRules rules = new RobotRules(RobotRulesParser.EMPTY_RULES);
        Assertions.assertTrue(
                rules.getFetches().isEmpty(),
                "rules must carry no captured responses unless they are set");
        rules.setFetches(null);
        Assertions.assertTrue(
                rules.getFetches().isEmpty(), "a null list must be normalised to an empty one");
        rules.setFetches(
                Collections.singletonList(
                        new RobotsTxtFetch(
                                "https://www.example.org/robots.txt",
                                new byte[] {'a'},
                                200,
                                new Metadata())));
        Assertions.assertEquals(1, rules.getFetches().size(), "the captured response must be kept");
    }
}
