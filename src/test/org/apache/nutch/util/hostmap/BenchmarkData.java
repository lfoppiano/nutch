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

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.io.SequenceInputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Rule files and query sets for the benchmarks.
 *
 * <p>
 * System properties:
 * <ul>
 * <li><code>fast.rules</code>: urlfilter-fast rule file, or a directory whose
 * <code>*.txt</code> files are concatenated in lexicographic order (default:
 * <code>src/plugin/urlfilter-fast/sample/fast-urlfilter-test.txt</code>)</li>
 * <li><code>protocol.rules</code>: urlnormalizer-protocol rule file (default:
 * synthetic rules derived from the keys of the urlfilter-fast rules, written to
 * <code>build/hostmap/protocols-synthetic.txt</code>)</li>
 * <li><code>queries</code>: optional file with URLs or host names (one per
 * line) used as "real" query set</li>
 * <li><code>queries.size</code>: number of queries per query set (default:
 * 1048576)</li>
 * </ul>
 */
public final class BenchmarkData {

  public static final String DATASET_PROTOCOL = "protocol";
  public static final String DATASET_FAST = "fast";

  public static final String DEFAULT_FAST_RULES = "src/plugin/urlfilter-fast/sample/fast-urlfilter-test.txt";
  public static final String DEFAULT_SYNTHETIC_PROTOCOL_RULES = "build/hostmap/protocols-synthetic.txt";

  private static final long SEED = 0x5EED_690L;

  private BenchmarkData() {
  }

  public static String fastRulesPath() {
    return System.getProperty("fast.rules", DEFAULT_FAST_RULES);
  }

  public static boolean isProtocolRulesSynthetic() {
    String p = System.getProperty("protocol.rules");
    return p == null || p.isEmpty();
  }

  public static String protocolRulesPath() throws IOException {
    if (!isProtocolRulesSynthetic()) {
      return System.getProperty("protocol.rules");
    }
    Path synthetic = Paths.get(DEFAULT_SYNTHETIC_PROTOCOL_RULES);
    Path source = Paths.get(fastRulesPath());
    Path stamp = Paths.get(DEFAULT_SYNTHETIC_PROTOCOL_RULES + ".source");
    String sourceId = source.toAbsolutePath().toString();
    if (!Files.exists(synthetic) || !Files.exists(stamp)
        || !Files.readString(stamp).equals(sourceId)) {
      writeSyntheticProtocolRules(synthetic);
      Files.writeString(stamp, sourceId);
    }
    return synthetic.toString();
  }

  public static String rulesPath(String dataset) throws IOException {
    return DATASET_PROTOCOL.equals(dataset) ? protocolRulesPath()
        : fastRulesPath();
  }

  /**
   * Open a rule file, or concatenate all <code>*.txt</code> files of a
   * directory.
   */
  public static Reader openRules(String path) throws IOException {
    Path p = Paths.get(path);
    if (!Files.isDirectory(p)) {
      return Files.newBufferedReader(p, StandardCharsets.UTF_8);
    }
    List<Path> files;
    try (Stream<Path> s = Files.list(p)) {
      files = s.filter(f -> f.getFileName().toString().endsWith(".txt"))
          .sorted().collect(Collectors.toList());
    }
    List<InputStream> streams = new ArrayList<>();
    for (Path f : files) {
      streams.add(Files.newInputStream(f));
      // files may not end with a line break
      streams.add(new ByteArrayInputStream(new byte[] { '\n' }));
    }
    return new BufferedReader(new InputStreamReader(
        new SequenceInputStream(Collections.enumeration(streams)),
        StandardCharsets.UTF_8), 1 << 16);
  }

  public static ProtocolRules loadProtocolRules(Candidate c) throws IOException {
    try (Reader r = openRules(protocolRulesPath())) {
      return ProtocolRules.load(r, c);
    }
  }

  public static FastRules loadFastRules(Candidate c) throws IOException {
    try (Reader r = openRules(fastRulesPath())) {
      return FastRules.load(r, c);
    }
  }

  /**
   * Derive protocol rules from the keys of the urlfilter-fast rules:
   * <code>Host h</code> becomes <code>h</code>, <code>Domain d</code> becomes
   * <code>*.d</code>; the protocol is https for 90% of the rules.
   */
  static void writeSyntheticProtocolRules(Path out) throws IOException {
    Files.createDirectories(out.getParent());
    Random random = new Random(SEED);
    try (Reader r = openRules(fastRulesPath());
        BufferedWriter w = Files.newBufferedWriter(out, StandardCharsets.UTF_8)) {
      w.write("# synthetic rules derived from " + fastRulesPath() + "\n");
      Set<String> seen = new HashSet<>();
      FastRules.parse(r, (key, isHost, line, lineno) -> {
        if (".".equals(key) || !seen.add((isHost ? "H " : "D ") + key)) {
          return;
        }
        try {
          w.write(isHost ? key : "*." + key);
          w.write('\t');
          w.write(random.nextInt(10) == 0 ? "http" : "https");
          w.write('\n');
        } catch (IOException e) {
          throw new java.io.UncheckedIOException(e);
        }
      });
    } catch (java.io.UncheckedIOException e) {
      throw e.getCause();
    }
  }

  /** Keys of the rules of a dataset */
  public static final class Keys {
    /** keys matched exactly (host names) */
    public final List<String> exact = new ArrayList<>();
    /** domain keys matched for the domain and all subdomains */
    public final List<String> domains = new ArrayList<>();
    final Set<String> all = new HashSet<>();

    boolean matchesAnySuffix(String host) {
      if (all.contains(host)) {
        return true;
      }
      int pos = host.indexOf('.');
      while (pos != -1) {
        if (all.contains(host.substring(pos + 1))) {
          return true;
        }
        pos = host.indexOf('.', pos + 1);
      }
      return false;
    }
  }

  public static Keys readKeys(String dataset) throws IOException {
    Keys keys = new Keys();
    if (DATASET_PROTOCOL.equals(dataset)) {
      try (Reader r = openRules(protocolRulesPath())) {
        ProtocolRules.parse(r, (host, isDomain, protocol) -> {
          if (keys.all.add(host)) {
            (isDomain ? keys.domains : keys.exact).add(host);
          }
        });
      }
    } else {
      try (Reader r = openRules(fastRulesPath())) {
        FastRules.parse(r, (key, isHost, line, lineno) -> {
          if (!".".equals(key) && keys.all.add(key)) {
            (isHost ? keys.exact : keys.domains).add(key);
          }
        });
      }
    }
    return keys;
  }

  /**
   * Generate host names to be looked up.
   *
   * @param type
   *          <ul>
   *          <li><code>hit</code>: keys of exact-match rules, and the domain
   *          names of domain rules (exact matches)</li>
   *          <li><code>domain</code>: subdomains of domain rules, matched by
   *          suffix</li>
   *          <li><code>miss</code>: host names composed of labels and suffixes
   *          of rule keys, which match none of the rules</li>
   *          <li><code>mixed</code>: 25% hit, 25% domain, 50% miss</li>
   *          <li><code>real</code>: host names read from the file given by
   *          system property <code>queries</code></li>
   *          </ul>
   */
  public static String[] hosts(Keys keys, String type, int size)
      throws IOException {
    Random random = new Random(SEED ^ type.hashCode());
    List<String> all = new ArrayList<>(keys.exact);
    all.addAll(keys.domains);
    String[] q = new String[size];
    switch (type) {
    case "hit":
      for (int i = 0; i < size; i++) {
        q[i] = pick(all, random);
      }
      break;
    case "domain":
      for (int i = 0; i < size; i++) {
        q[i] = subdomain(keys, random);
      }
      break;
    case "miss":
      for (int i = 0; i < size; i++) {
        q[i] = miss(keys, all, random);
      }
      break;
    case "mixed":
      for (int i = 0; i < size; i++) {
        int r = random.nextInt(4);
        q[i] = r == 0 ? pick(all, random)
            : (r == 1 ? subdomain(keys, random) : miss(keys, all, random));
      }
      break;
    case "real":
      String file = System.getProperty("queries");
      if (file == null || file.isEmpty()) {
        throw new IllegalArgumentException(
            "Query set \"real\" requires system property \"queries\"");
      }
      List<String> hosts = new ArrayList<>();
      try (BufferedReader r = Files.newBufferedReader(Paths.get(file),
          StandardCharsets.UTF_8)) {
        String line;
        while ((line = r.readLine()) != null) {
          line = line.trim();
          if (line.isEmpty()) {
            continue;
          }
          if (line.contains("://")) {
            try {
              line = new URL(line).getHost();
            } catch (Exception e) {
              continue;
            }
          }
          hosts.add(line);
        }
      }
      for (int i = 0; i < size; i++) {
        q[i] = hosts.get(i % hosts.size());
      }
      break;
    default:
      throw new IllegalArgumentException("Unknown query set: " + type);
    }
    return q;
  }

  /**
   * Build URLs from host names. Host names which do not form a valid URL
   * (some rule keys contain characters not allowed in host names, e.g.
   * <code>example.com/</code>) are skipped.
   */
  public static String[] urls(String[] hosts, String scheme) {
    List<String> urls = new ArrayList<>(hosts.length);
    for (String host : hosts) {
      String url = scheme + "://" + host + "/path/to/page.html?q=1";
      try {
        new URL(url);
        urls.add(url);
      } catch (Exception e) {
        // skip
      }
    }
    return urls.toArray(new String[0]);
  }

  private static String pick(List<String> list, Random random) {
    return list.get(random.nextInt(list.size()));
  }

  private static final String[] SUBDOMAIN_LABELS = { "www", "m", "en", "blog",
      "shop", "cdn", "news", "mail", "static", "a.b" };

  private static String subdomain(Keys keys, Random random) {
    if (keys.domains.isEmpty()) {
      return pick(keys.exact, random);
    }
    return SUBDOMAIN_LABELS[random.nextInt(SUBDOMAIN_LABELS.length)] + "."
        + pick(keys.domains, random);
  }

  /**
   * Combine the first label of one key with everything after the first label
   * of another key (e.g., <code>www.example.com</code> and
   * <code>blog.foo.org</code> to <code>www.foo.org</code>), retry until none
   * of the rules matches.
   */
  private static String miss(Keys keys, List<String> all, Random random) {
    for (int attempt = 0; attempt < 100; attempt++) {
      String a = pick(all, random);
      String b = pick(all, random);
      int i = a.indexOf('.');
      int j = b.indexOf('.');
      String label = (i > 0 ? a.substring(0, i) : a) + random.nextInt(100);
      String host = label + (j >= 0 ? b.substring(j) : ".com");
      if (!keys.matchesAnySuffix(host)) {
        return host;
      }
    }
    // fall-back: unlikely to match any rule
    return "nx" + random.nextLong() + ".invalid";
  }
}
