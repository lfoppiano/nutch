/*
 * Licensed to the Apache Software Foundation (ASF) under one or more
 * contributor license agreements.  See the NOTICE file distributed with
 * this work for additional information regarding copyright ownership.
 * The ASF licenses this file to You under the Apache License, Version 2.0
 * (the "License"); you may not use this file except in compliance with
 * the License.  You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.apache.nutch.util;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockserver.model.HttpRequest.request;

import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;

import org.apache.hadoop.conf.Configuration;
import org.apache.hadoop.fs.FileStatus;
import org.apache.hadoop.fs.FileSystem;
import org.apache.hadoop.fs.Path;
import org.apache.hadoop.io.SequenceFile;
import org.apache.hadoop.io.Text;
import org.apache.nutch.crawl.CrawlDBTestUtil;
import org.apache.nutch.crawl.CrawlDatum;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.mockserver.integration.ClientAndServer;

/**
 * Tests that {@link SitemapProcessor} terminates on sitemap indexes which list
 * themselves or each other, and that it respects the maximum nesting depth of
 * sitemap indexes ({@value SitemapProcessor#SITEMAP_INDEX_DEPTH_MAX}).
 */
public class TestSitemapProcessor {

  private static final Path testdir = new Path(
      "build/test/sitemap-processor-test");
  private static final java.nio.file.Path siteDir = java.nio.file.Path
      .of("build/test/sitemap-test-site");

  private Configuration conf;
  private FileSystem fs;
  private ClientAndServer mockServer;
  private String base;

  @BeforeEach
  public void setUp() throws Exception {
    conf = CrawlDBTestUtil.createContext().getConfiguration();
    fs = FileSystem.get(conf);
    fs.delete(testdir, true);
    int port = conf.getInt("content.server.port", 50000);
    base = "http://127.0.0.1:" + port + "/";
    writeTestSite();
    mockServer = CrawlDBTestUtil.startMockServerForStaticContent(port,
        siteDir.toString());
  }

  @AfterEach
  public void tearDown() throws Exception {
    if (mockServer != null) {
      mockServer.stop();
    }
    fs.delete(testdir, true);
  }

  /*
   * Sitemap indexes are written with the server port, so the test site is
   * created at runtime.
   */
  private void writeTestSite() throws IOException {
    Files.createDirectories(siteDir);
    // index listing itself
    writeIndex("self-index.xml", "self-index.xml", "self-urls.xml");
    writeUrlset("self-urls.xml", "self.html");
    // two indexes listing each other
    writeIndex("cycle-a.xml", "cycle-b.xml", "cycle-a-urls.xml");
    writeIndex("cycle-b.xml", "cycle-a.xml", "cycle-b-urls.xml");
    writeUrlset("cycle-a-urls.xml", "cycle-a.html");
    writeUrlset("cycle-b-urls.xml", "cycle-b.html");
    // chain of four nested indexes, each level with its own URL set
    writeIndex("deep-1.xml", "deep-2.xml");
    writeIndex("deep-2.xml", "deep-3.xml");
    writeIndex("deep-3.xml", "deep-4.xml", "deep-3-urls.xml");
    writeIndex("deep-4.xml", "deep-4-urls.xml");
    writeUrlset("deep-3-urls.xml", "deep-3.html");
    writeUrlset("deep-4-urls.xml", "deep-4.html");
  }

  private void writeIndex(String name, String... sitemaps) throws IOException {
    StringBuilder sb = new StringBuilder();
    sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n");
    sb.append(
        "<sitemapindex xmlns=\"http://www.sitemaps.org/schemas/sitemap/0.9\">\n");
    for (String sitemap : sitemaps) {
      sb.append("  <sitemap><loc>").append(base).append(sitemap)
          .append("</loc></sitemap>\n");
    }
    sb.append("</sitemapindex>\n");
    Files.write(siteDir.resolve(name), sb.toString().getBytes(UTF_8));
  }

  private void writeUrlset(String name, String... pages) throws IOException {
    StringBuilder sb = new StringBuilder();
    sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n");
    sb.append(
        "<urlset xmlns=\"http://www.sitemaps.org/schemas/sitemap/0.9\">\n");
    for (String page : pages) {
      sb.append("  <url><loc>").append(base).append(page)
          .append("</loc></url>\n");
    }
    sb.append("</urlset>\n");
    Files.write(siteDir.resolve(name), sb.toString().getBytes(UTF_8));
  }

  /**
   * Run the SitemapProcessor on the given seed sitemaps (relative to the test
   * server) and return the URLs in the resulting CrawlDb.
   */
  private Set<String> runSitemapProcessor(String... seeds) throws Exception {
    Path crawldb = new Path(testdir, "crawldb");
    Path urlPath = new Path(testdir, "urls");
    List<String> urls = new ArrayList<>();
    for (String seed : seeds) {
      urls.add(base + seed);
    }
    CrawlDBTestUtil.generateSeedList(fs, urlPath, urls);

    SitemapProcessor processor = new SitemapProcessor();
    processor.setConf(conf);
    // without URL filters and normalizers, the test does not depend on plugins
    // other than protocol-http
    processor.sitemap(crawldb, null, urlPath, true, false, false, 1);

    Set<String> crawlDbUrls = new HashSet<>();
    Path current = new Path(crawldb, "current");
    for (FileStatus part : fs.listStatus(current)) {
      Path data = new Path(part.getPath(), "data");
      if (!fs.exists(data)) {
        continue;
      }
      try (SequenceFile.Reader reader = new SequenceFile.Reader(conf,
          SequenceFile.Reader.file(data))) {
        Text key = new Text();
        CrawlDatum value = new CrawlDatum();
        while (reader.next(key, value)) {
          crawlDbUrls.add(key.toString());
        }
      }
    }
    return crawlDbUrls;
  }

  private int timesFetched(String path) {
    return mockServer
        .retrieveRecordedRequests(request().withMethod("GET").withPath(path))
        .length;
  }

  @Test
  @Timeout(value = 2, unit = TimeUnit.MINUTES)
  public void testSelfReferencingSitemapIndex() throws Exception {
    Set<String> urls = runSitemapProcessor("self-index.xml");
    assertEquals(new HashSet<>(Arrays.asList(base + "self.html")), urls);
    assertEquals(1, timesFetched("/self-index.xml"));
    assertEquals(1, timesFetched("/self-urls.xml"));
  }

  @Test
  @Timeout(value = 2, unit = TimeUnit.MINUTES)
  public void testSitemapIndexCycle() throws Exception {
    Set<String> urls = runSitemapProcessor("cycle-a.xml");
    assertEquals(new HashSet<>(
        Arrays.asList(base + "cycle-a.html", base + "cycle-b.html")), urls);
    assertEquals(1, timesFetched("/cycle-a.xml"));
    assertEquals(1, timesFetched("/cycle-b.xml"));
  }

  @Test
  @Timeout(value = 2, unit = TimeUnit.MINUTES)
  public void testSitemapIndexDefaultDepthLimit() throws Exception {
    // default depth 3: deep-1, deep-2 and deep-3 are expanded, deep-4 is not
    Set<String> urls = runSitemapProcessor("deep-1.xml");
    assertTrue(urls.contains(base + "deep-3.html"), urls.toString());
    assertFalse(urls.contains(base + "deep-4.html"), urls.toString());
    assertEquals(0, timesFetched("/deep-4-urls.xml"));
  }

  @Test
  @Timeout(value = 2, unit = TimeUnit.MINUTES)
  public void testSitemapIndexConfiguredDepthLimit() throws Exception {
    conf.setInt(SitemapProcessor.SITEMAP_INDEX_DEPTH_MAX, 4);
    Set<String> urls = runSitemapProcessor("deep-1.xml");
    assertTrue(urls.contains(base + "deep-3.html"), urls.toString());
    assertTrue(urls.contains(base + "deep-4.html"), urls.toString());
  }
}
