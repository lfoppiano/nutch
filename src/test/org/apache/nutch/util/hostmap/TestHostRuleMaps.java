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
package org.apache.nutch.util.hostmap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.Reader;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * Verifies that all {@link Candidate} implementations of per-host rule maps
 * behave identically to the current plugin implementations, so that the
 * benchmarks compare equivalent implementations.
 */
public class TestHostRuleMaps {

  private static final Path PROTOCOL_RULES = Paths
      .get("src/plugin/urlnormalizer-protocol/data/protocols.txt");
  private static final Path FAST_RULES = Paths
      .get("src/plugin/urlfilter-fast/sample/fast-urlfilter-test.txt");
  private static final Path FAST_URLS = Paths
      .get("src/plugin/urlfilter-fast/sample/test.urls");

  /** Additional rules: overlapping host/domain rules, duplicates, IDN */
  private static final String EXTRA_PROTOCOL_RULES = String.join("\n",
      "*.example.de https", "www.example.de http", "*.sub.example.de http",
      "a.sub.example.de https", "dup.example.de http", "dup.example.de https",
      "*.dup2.example.de https", "*.dup2.example.de http",
      "bücher.example\thttps", "*.bücher.de https", "*.de http",
      "xn--bcher-kva.example http", "*.co.uk https", "example.co.uk http",
      "ftp-only.example.org ftp", "");

  private static final Candidate[] COMPACT = { Candidate.HASHMAP,
      Candidate.FASTUTIL, Candidate.SORTED_STRINGS, Candidate.SORTED_BLOB,
      Candidate.HASHED_BLOB, Candidate.SORTED_BLOB_VIA_TREEMAP };

  private static String protocolRules() throws IOException {
    return Files.readString(PROTOCOL_RULES, StandardCharsets.UTF_8) + "\n"
        + EXTRA_PROTOCOL_RULES;
  }

  private static Set<String> probeHosts(Iterable<String> keys) {
    Set<String> hosts = new LinkedHashSet<>();
    for (String k : keys) {
      for (String h : new String[] { k, "www." + k, "a.b." + k, "x" + k,
          k + "x", k + ".", "." + k }) {
        hosts.add(h);
      }
    }
    hosts.addAll(Arrays.asList("", ".", "de", "com", "localhost",
        "127.0.0.1", "[::1]", "a..example.de", "bücher.de", "www.bücher.de",
        "bücher.example", "xn--bcher-kva.example", "myexample.com"));
    return hosts;
  }

  @Test
  public void testProtocolRulesEquivalence() throws IOException {
    String rules = protocolRules();
    List<String> keys = new ArrayList<>();
    ProtocolRules.parse(new StringReader(rules),
        (host, isDomain, protocol) -> keys.add(host));
    Set<String> hosts = probeHosts(keys);

    ProtocolRules baseline = ProtocolRules.load(new StringReader(rules),
        Candidate.BASELINE);
    for (Candidate c : COMPACT) {
      ProtocolRules compact = ProtocolRules.load(new StringReader(rules), c);
      for (String host : hosts) {
        assertEquals(baseline.lookup(host), compact.lookup(host),
            c + " lookup(\"" + host + "\")");
      }
    }
  }

  /** Test cases of TestProtocolURLNormalizer */
  @ParameterizedTest
  @EnumSource(Candidate.class)
  public void testProtocolNormalize(Candidate c) throws Exception {
    ProtocolRules r;
    try (Reader reader = Files.newBufferedReader(PROTOCOL_RULES)) {
      r = ProtocolRules.load(reader, c);
    }
    String[][] cases = { //
        { "https://example.org/", "http://example.org/" },
        { "https://example.net/", "http://example.net/" },
        { "https://example.io/", "https://example.io/" },
        { "http://example.io/", "https://example.io/" },
        { "http://example.nl/", "https://example.nl/" },
        { "http://example.io/path?q=uery", "https://example.io/path?q=uery" },
        { "http://example.io:8080/path?q=uery", "http://example.io:8080/path?q=uery" },
        { "https://example.org:8443/path", "https://example.org:8443/path" },
        { "http://example.com/", "https://example.com/" },
        { "http://www.example.com/", "https://www.example.com/" },
        { "http://www.subdomain.example.com/", "https://www.subdomain.example.com/" },
        { "http://myexample.com/", "http://myexample.com/" },
        { "http://www.subdomain.example.com:8080/path?q=uery",
            "http://www.subdomain.example.com:8080/path?q=uery" },
        { "http://invalid-rule3.example.top/", "http://invalid-rule3.example.top/" },
        { "http://invalid-rule2.example.top/", "http://invalid-rule2.example.top/" }, };
    for (String[] tc : cases) {
      assertEquals(tc[1], r.normalize(tc[0]), c + " normalize(" + tc[0] + ")");
    }
  }

  /** Test cases of TestFastURLFilter */
  @ParameterizedTest
  @EnumSource(value = Candidate.class, names = "SORTED_BLOB_VIA_TREEMAP", mode = EnumSource.Mode.EXCLUDE)
  public void testFastFilterSample(Candidate c) throws Exception {
    FastRules r;
    try (Reader reader = Files.newBufferedReader(FAST_RULES)) {
      r = FastRules.load(reader, c);
    }
    for (String line : Files.readAllLines(FAST_URLS, StandardCharsets.UTF_8)) {
      if (line.isEmpty()) {
        continue;
      }
      boolean expectedAccept = line.charAt(0) == '+';
      String url = line.substring(1);
      assertEquals(expectedAccept, r.filter(url) != null, c + " " + line);
    }
  }

  @Test
  public void testFastRulesEquivalence() throws IOException {
    String rules = Files.readString(FAST_RULES, StandardCharsets.UTF_8)
        // same key in multiple blocks, duplicate rules, Host and Domain
        + "\nDomain example.net\n  DenyPath ^/a/\n"
        + "Host www.example.net\n  DenyPath ^/b/\n"
        + "Domain example.net\n  DenyPath ^/c/\n  DenyPath ^/a/\n"
        + "Domain bücher.de\n  DenyPath .*\n"
        + "Domain empty.example.net\n"
        + "Domain invalid.example.net\n  DenyPath (\n";
    List<String> keys = new ArrayList<>();
    FastRules.parse(new StringReader(rules),
        (key, isHost, line, lineno) -> keys.add(key));
    Set<String> hosts = probeHosts(keys);
    String[] paths = { "/", "/a/x", "/b/x", "/c/x", "/path/to/be/excluded",
        "/img.JPG", "/resource/put?action=exclude", "/d/foo/bar/d/foo/bar/" };

    FastRules baseline = FastRules.load(new StringReader(rules),
        Candidate.BASELINE);
    for (Candidate c : COMPACT) {
      if (c == Candidate.SORTED_BLOB_VIA_TREEMAP) {
        continue;
      }
      FastRules compact = FastRules.load(new StringReader(rules), c);
      assertEquals(Arrays.toString(baseline.counts()),
          Arrays.toString(compact.counts()), c + " counts");
      for (String host : hosts) {
        for (String path : paths) {
          String url = "https://" + host + path;
          assertEquals(baseline.filter(url), compact.filter(url),
              c + " filter(\"" + url + "\")");
        }
      }
    }
  }

  @ParameterizedTest
  @EnumSource(value = Candidate.class, names = { "BASELINE",
      "SORTED_BLOB_VIA_TREEMAP" }, mode = EnumSource.Mode.EXCLUDE)
  public void testKeyIndex(Candidate c) {
    // value widths: byte, short and int
    for (int distinctValues : new int[] { 2, 255, 256, 300, 65535, 65536, 70000 }) {
      KeyIndexBuilder b = new KeyIndexBuilder();
      Random random = new Random(distinctValues);
      int n = Math.max(distinctValues, 1000);
      for (int i = 0; i < n; i++) {
        b.add("host" + i + ".example.com", i % distinctValues);
        // duplicate, to be overwritten
        if (i % 7 == 0) {
          b.add("dup" + i + ".example.com", random.nextInt(distinctValues));
        }
      }
      for (int i = 0; i < n; i += 7) {
        b.add("dup" + i + ".example.com", (i + 1) % distinctValues);
      }
      b.add("", 0);
      b.add("bücher.de", 1 % distinctValues);
      b.add("bücher.de", (distinctValues - 1));
      KeyIndex index = b.build(c);
      assertEquals(n + (n + 6) / 7 + 2, index.size(), c + " size");
      for (int i = 0; i < n; i++) {
        assertEquals(i % distinctValues, index.get("host" + i + ".example.com"));
        assertEquals(i % distinctValues, index.get("www.host" + i + ".example.com", 4));
      }
      for (int i = 0; i < n; i += 7) {
        assertEquals((i + 1) % distinctValues, index.get("dup" + i + ".example.com"),
            c + " last value wins");
      }
      assertEquals(0, index.get(""));
      assertEquals(distinctValues - 1, index.get("bücher.de"));
      assertEquals(distinctValues - 1, index.get("www.bücher.de", 4));
      assertEquals(KeyIndex.NOT_FOUND, index.get("host.example.com"));
      assertEquals(KeyIndex.NOT_FOUND, index.get("bücher"));
      assertEquals(KeyIndex.NOT_FOUND, index.get("ost0.example.com"));
    }
  }

  @Test
  public void testMergeInInsertionOrder() {
    KeyIndexBuilder b = new KeyIndexBuilder((older, newer) -> older * 10 + newer);
    b.add("a", 1);
    b.add("b", 5);
    b.add("a", 2);
    b.add("a", 3);
    KeyIndex index = b.build(Candidate.SORTED_BLOB);
    assertEquals(123, index.get("a"));
    assertEquals(5, index.get("b"));
  }

  @Test
  public void testStableSort() {
    Random random = new Random(42);
    int[] keys = new int[10000];
    for (int i = 0; i < keys.length; i++) {
      keys[i] = random.nextInt(100);
    }
    int[] perm = new int[keys.length];
    for (int i = 0; i < perm.length; i++) {
      perm[i] = i;
    }
    IntSorts.stableSort(perm, (a, b) -> Integer.compare(keys[a], keys[b]));
    for (int i = 1; i < perm.length; i++) {
      int cmp = Integer.compare(keys[perm[i - 1]], keys[perm[i]]);
      assertTrue(cmp < 0 || (cmp == 0 && perm[i - 1] < perm[i]),
          "sorted and stable at " + i);
    }
  }

  @Test
  public void testReversedUtf8() {
    assertEquals("moc.elpmaxe", new String(
        KeyIndexBuilder.reversedUtf8("www.example.com", 4),
        StandardCharsets.UTF_8));
    byte[] b = KeyIndexBuilder.reversedUtf8("x.bücher.de", 2);
    assertEquals("bücher.de", KeyIndexBuilder.decode(b, 0, b.length));
  }
}
