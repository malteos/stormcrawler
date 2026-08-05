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

import crawlercommons.robots.BaseRobotRules;
import java.net.MalformedURLException;
import java.net.URL;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.apache.commons.lang3.StringUtils;
import org.apache.http.HttpHeaders;
import org.apache.stormcrawler.filtering.URLFilters;
import org.apache.stormcrawler.protocol.Protocol;
import org.apache.stormcrawler.protocol.ProtocolFactory;
import org.apache.stormcrawler.protocol.RobotsTxtFetch;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Decides whether a captured robots.txt response should be archived.
 *
 * <p>All the checks are disabled by default, in which case every captured response is archived.
 * They mirror the {@code fetcher.robotstxt.archiving.*} options of Common Crawl's Nutch fork and
 * mostly matter because redirects are followed when fetching a robots.txt file: the response
 * finally archived may come from a different host, and from a path other than {@code /robots.txt}.
 *
 * @see RobotsTxtFetch
 */
public class RobotsTxtCaptureFilter {

    private static final Logger LOG = LoggerFactory.getLogger(RobotsTxtCaptureFilter.class);

    /** Skip archiving a response whose URL is rejected by the URL filters. */
    public static final String FILTER_URL_PARAM_KEY = "http.robots.capture.filter.url";

    /**
     * Apply {@link #FILTER_URL_PARAM_KEY} also to URLs whose path is {@code /robots.txt}, which <a
     * href="https://www.rfc-editor.org/rfc/rfc9309.html">RFC 9309</a> considers implicitly allowed.
     */
    public static final String FILTER_URL_ALWAYS_PARAM_KEY =
            "http.robots.capture.filter.url.always";

    /** Skip archiving a successful response whose media type is not in the accept list. */
    public static final String FILTER_MIME_PARAM_KEY = "http.robots.capture.filter.mime";

    /** Media types archived when {@link #FILTER_MIME_PARAM_KEY} is enabled. */
    public static final String FILTER_MIME_ACCEPT_PARAM_KEY =
            "http.robots.capture.filter.mime.accept";

    /**
     * Verify that a robots.txt redirected to a URL which is not a {@code /robots.txt} may be
     * fetched according to the robots.txt rules of its own host.
     */
    public static final String CHECK_ROBOTS_PARAM_KEY = "http.robots.capture.check.robots";

    private static final String ROBOTS_TXT_PATH = "/robots.txt";

    private boolean filterUrl = false;

    private boolean filterUrlAlways = false;

    private boolean filterMime = false;

    private boolean checkRobots = false;

    private final Set<String> acceptedMimeTypes = new HashSet<>();

    private URLFilters urlFilters;

    public void configure(Map<String, Object> stormConf) {
        filterUrl = ConfUtils.getBoolean(stormConf, FILTER_URL_PARAM_KEY, false);
        filterUrlAlways = ConfUtils.getBoolean(stormConf, FILTER_URL_ALWAYS_PARAM_KEY, false);
        filterMime = ConfUtils.getBoolean(stormConf, FILTER_MIME_PARAM_KEY, false);
        checkRobots = ConfUtils.getBoolean(stormConf, CHECK_ROBOTS_PARAM_KEY, false);

        List<String> mimeTypes =
                ConfUtils.loadListFromConf(FILTER_MIME_ACCEPT_PARAM_KEY, stormConf);
        if (mimeTypes.isEmpty()) {
            mimeTypes = List.of("text/plain", "text/x-robots");
        }
        for (String mimeType : mimeTypes) {
            for (String value : mimeType.split(",")) {
                if (StringUtils.isNotBlank(value)) {
                    acceptedMimeTypes.add(value.trim().toLowerCase(Locale.ROOT));
                }
            }
        }

        if (filterUrl) {
            urlFilters = URLFilters.fromConf(stormConf);
        }
    }

    /**
     * Whether the response may be archived.
     *
     * @param fetch the captured robots.txt response
     * @param protocolFactory used to obtain the rules of the target host, only when {@link
     *     #CHECK_ROBOTS_PARAM_KEY} is enabled
     * @return true if the response should be archived
     */
    public boolean isAllowed(RobotsTxtFetch fetch, ProtocolFactory protocolFactory) {
        if (!filterUrl && !filterMime && !checkRobots) {
            return true;
        }

        final URL url;
        try {
            url = URLUtil.toURL(fetch.getUrl());
        } catch (MalformedURLException e) {
            LOG.warn("Not archiving robots.txt with invalid URL {}", fetch.getUrl());
            return false;
        }

        final boolean atRoot = ROBOTS_TXT_PATH.equals(url.getPath());

        if (filterUrl && (filterUrlAlways || !atRoot)) {
            if (urlFilters.filter(url, null, fetch.getUrl()) == null) {
                LOG.info("Archiving of robots.txt {} skipped by URL filters", fetch.getUrl());
                return false;
            }
        }

        if (filterMime && fetch.getStatusCode() == 200) {
            String contentType = fetch.getMetadata().getFirstValue(HttpHeaders.CONTENT_TYPE);
            if (contentType != null && !acceptedMimeTypes.contains(mediaType(contentType))) {
                LOG.info(
                        "Archiving of robots.txt {} ({}) skipped by MIME filter",
                        fetch.getUrl(),
                        contentType);
                return false;
            }
        }

        if (checkRobots && !atRoot) {
            try {
                Protocol protocol = protocolFactory.getProtocol(url);
                if (protocol != null) {
                    BaseRobotRules rules = protocol.getRobotRules(fetch.getUrl());
                    if (!rules.isAllowed(fetch.getUrl())) {
                        LOG.info(
                                "Archiving of redirected robots.txt {} not allowed by robots.txt",
                                fetch.getUrl());
                        return false;
                    }
                }
            } catch (RuntimeException e) {
                LOG.warn("Failed to check robots.txt rules for {}", fetch.getUrl(), e);
                return false;
            }
        }

        return true;
    }

    /** Strips the parameters of a Content-Type value, e.g. {@code text/plain; charset=utf-8}. */
    private static String mediaType(String contentType) {
        int sep = contentType.indexOf(';');
        if (sep != -1) {
            contentType = contentType.substring(0, sep);
        }
        return contentType.trim().toLowerCase(Locale.ROOT);
    }

    public void cleanup() {
        if (urlFilters != null) {
            urlFilters.cleanup();
        }
    }
}
