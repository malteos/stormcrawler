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

package org.apache.stormcrawler.warc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.apache.storm.hdfs.bolt.HdfsBolt;
import org.apache.storm.task.OutputCollector;
import org.apache.storm.tuple.Tuple;
import org.apache.stormcrawler.Metadata;
import org.apache.stormcrawler.TestOutputCollector;
import org.apache.stormcrawler.TestUtil;
import org.apache.stormcrawler.protocol.ProtocolResponse;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.netpreserve.jwarc.WarcReader;
import org.netpreserve.jwarc.WarcRecord;
import org.netpreserve.jwarc.WarcRequest;
import org.netpreserve.jwarc.WarcResponse;

/**
 * Writes robots.txt responses, as emitted by the fetcher bolts on the robots stream, into their own
 * WARC file and reads them back.
 */
class WARCRobotsTxtRecordTest {

    private static final String PROTOCOL_MD_PREFIX = "protocol.";

    private static final String ROBOTS_TXT = "User-agent: *\nDisallow: /private/\n";

    private static final String ROBOTS_TXT_URL = "https://www.example.org/robots.txt";

    private final Path warcDir = Path.of("target", "warc-robotstxt");

    private HdfsBolt bolt;

    @BeforeEach
    void setup() throws IOException {
        Files.createDirectories(warcDir);
        Files.walk(warcDir)
                .forEach(
                        t -> {
                            try {
                                Files.delete(t);
                            } catch (IOException e) {
                                // the directory itself cannot be deleted, ignore
                            }
                        });
        bolt = makeBolt();
        bolt.withConfigKey("warc");
        Map<String, Object> hdfsConf = new HashMap<>();
        // RawLocalFileSystem so that the WARC file is immediately flushed
        hdfsConf.put("fs.file.impl", "org.apache.hadoop.fs.RawLocalFileSystem");
        Map<String, Object> conf = new HashMap<>();
        conf.put("warc", hdfsConf);
        conf.put(ProtocolResponse.PROTOCOL_MD_PREFIX_PARAM, PROTOCOL_MD_PREFIX);
        bolt.prepare(
                conf,
                TestUtil.getMockedTopologyContext(),
                new OutputCollector(new TestOutputCollector()));
    }

    @AfterEach
    void cleanup() {
        bolt.cleanup();
    }

    @Test
    void testRobotsTxtWrittenAsRequestAndResponsePair() throws IOException {
        bolt.execute(robotsTuple(ROBOTS_TXT));
        bolt.cleanup();

        List<WarcRecord> records = readWARCs().collect(Collectors.toList());
        assertEquals(
                3,
                records.size(),
                "a captured robots.txt must yield a warcinfo, a request and a response record");
        assertEquals("warcinfo", records.get(0).type(), "the file must start with a warcinfo");
        assertEquals("request", records.get(1).type(), "wrong type for the request record");
        assertEquals("response", records.get(2).type(), "wrong type for the response record");

        WarcResponse response = (WarcResponse) records.get(2);
        assertEquals(
                ROBOTS_TXT_URL,
                response.target(),
                "the WARC-Target-URI must be the robots.txt URL");
        assertEquals(200, response.http().status(), "wrong HTTP status in the response record");
        assertTrue(
                response.headers().first("WARC-IP-Address").isPresent(),
                "the response record is expected to include the WARC-IP-Address header");
        assertTrue(
                response.headers().first("WARC-Payload-Digest").isPresent(),
                "the response record is expected to include the WARC-Payload-Digest header");

        WarcRequest request = (WarcRequest) records.get(1);
        assertEquals(
                ROBOTS_TXT_URL, request.target(), "the request record must target the same URL");
    }

    @Test
    void testEmptyRobotsTxtWrittenAsValidRecord() throws IOException {
        bolt.execute(robotsTuple(""));
        bolt.cleanup();

        List<WarcRecord> records = readWARCs().collect(Collectors.toList());
        assertEquals(
                3, records.size(), "an empty robots.txt must be written like any other response");
        WarcResponse response = (WarcResponse) records.get(2);
        assertEquals(
                ROBOTS_TXT_URL,
                response.target(),
                "the WARC-Target-URI must be the robots.txt URL");
        assertEquals(
                "sha1:3I42H3S6NNFQ2MSVX7XZKYAYSCX5QBYJ",
                response.payloadDigest().get().toString(),
                "wrong payload digest for an empty payload");
    }

    private Stream<WarcRecord> readWARCs() throws IOException {
        return Files.walk(warcDir)
                .filter(Files::isRegularFile)
                .flatMap(WARCRobotsTxtRecordTest::readWARC);
    }

    private static Stream<WarcRecord> readWARC(Path warcFile) {
        try (WarcReader warcReader = new WarcReader(FileChannel.open(warcFile))) {
            return warcReader
                    .records()
                    .map(WARCRobotsTxtRecordTest::readWARCrecord)
                    .collect(Collectors.toList())
                    .stream();
        } catch (IOException e) {
            return Stream.empty();
        }
    }

    private static WarcRecord readWARCrecord(WarcRecord record) {
        try {
            // the HTTP header must be read while the record is still the current one
            if (record instanceof WarcResponse) {
                ((WarcResponse) record).http();
            }
            if (record instanceof WarcRequest) {
                ((WarcRequest) record).http();
            }
        } catch (IOException e) {
            // leave the record unparsed, the assertions will report it
        }
        return record;
    }

    private HdfsBolt makeBolt() {
        // withPath/withPrefix return the interface type, so they cannot be chained
        WARCFileNameFormat fileNameFormat = new WARCFileNameFormat();
        fileNameFormat.withPath(warcDir.toAbsolutePath().toString());
        fileNameFormat.withPrefix("ROBOTSTXT");
        WARCHdfsBolt warcBolt = new WARCHdfsBolt();
        warcBolt.withFileNameFormat(fileNameFormat);
        warcBolt.withRequestRecords();
        return warcBolt;
    }

    /** Builds a tuple as emitted by the fetcher bolts on the robots stream. */
    private Tuple robotsTuple(String robotsTxt) {
        byte[] content = robotsTxt.getBytes(StandardCharsets.UTF_8);
        Metadata metadata = new Metadata();
        metadata.addValue(
                PROTOCOL_MD_PREFIX + ProtocolResponse.REQUEST_HEADERS_KEY,
                "GET /robots.txt HTTP/1.1\r\n"
                        + "User-Agent: myBot/1.0 (https://example.org/bot/; bot@example.org)\r\n"
                        + "Host: www.example.org\r\n"
                        + "Connection: Keep-Alive\r\n\r\n");
        metadata.addValue(
                PROTOCOL_MD_PREFIX + ProtocolResponse.RESPONSE_HEADERS_KEY,
                "HTTP/1.1 200 OK\r\n"
                        + "Content-Type: text/plain\r\n"
                        + "Content-Length: "
                        + content.length
                        + "\r\n"
                        + "Connection: close\r\n\r\n");
        metadata.addValue(PROTOCOL_MD_PREFIX + ProtocolResponse.RESPONSE_IP_KEY, "93.184.216.34");
        metadata.setValue("fetch.statusCode", "200");
        Tuple tuple = mock(Tuple.class);
        when(tuple.getBinaryByField("content")).thenReturn(content);
        when(tuple.getStringByField("url")).thenReturn(ROBOTS_TXT_URL);
        when(tuple.getValueByField("metadata")).thenReturn(metadata);
        return tuple;
    }
}
