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

import org.apache.stormcrawler.Metadata;

/**
 * A single robots.txt HTTP exchange captured while fetching the rules, kept so that it can be
 * archived (e.g. written to a WARC file) further down the topology.
 *
 * <p>One instance is created per HTTP request sent while resolving the rules for a host, which
 * includes every redirect hop, and regardless of the status code returned: a 404 or 503 response
 * for a robots.txt file is as relevant for the record of a crawl as a 200 one.
 *
 * <p>Capturing is off by default and enabled with {@code http.robots.capture}.
 *
 * @see HttpRobotRulesParser
 * @see RobotRules#getFetches()
 */
public class RobotsTxtFetch {

    private final String url;

    private final byte[] content;

    private final int statusCode;

    private final Metadata metadata;

    /** Captures the response of a request sent to {@code url} while resolving the robots rules. */
    public RobotsTxtFetch(String url, ProtocolResponse response) {
        this(url, response.getContent(), response.getStatusCode(), response.getMetadata());
    }

    public RobotsTxtFetch(String url, byte[] content, int statusCode, Metadata metadata) {
        this.url = url;
        /*
         * Normalise a missing body to an empty one: consumers such as the WARC record formats
         * dereference the content length unconditionally when HTTP headers were stored verbatim.
         */
        this.content = content == null ? new byte[0] : content;
        this.statusCode = statusCode;
        this.metadata = metadata == null ? new Metadata() : metadata;
    }

    /** The URL which was requested, i.e. the robots.txt URL or the target of a redirect. */
    public String getUrl() {
        return url;
    }

    /** The response body, never null but possibly empty. */
    public byte[] getContent() {
        return content;
    }

    /** The HTTP status code of the response. */
    public int getStatusCode() {
        return statusCode;
    }

    /** The protocol metadata of the response, never null. */
    public Metadata getMetadata() {
        return metadata;
    }
}
