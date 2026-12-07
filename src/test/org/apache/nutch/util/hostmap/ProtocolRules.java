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
import java.io.IOException;
import java.io.Reader;
import java.net.MalformedURLException;
import java.net.URL;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Pattern;

import org.apache.commons.lang3.StringUtils;
import org.apache.nutch.util.SuffixStringMatcher;

/**
 * Rules of the plugin urlnormalizer-protocol: host or domain (<code>*.</code>
 * prefix) mapped to the protocol to be used for all URLs of the host or domain.
 * Parsing, lookup and normalization replicate
 * <code>org.apache.nutch.net.urlnormalizer.protocol.ProtocolURLNormalizer</code>.
 */
public abstract class ProtocolRules implements Measurable {

  // validator for protocols/schemes following RFC 1630
  private static final Pattern PROTOCOL_VALIDATOR = Pattern.compile(
      "^[a-z](?:[a-z0-9$\\-_@.&!*\"'(),]|%[0-9a-f]{2})*$",
      Pattern.CASE_INSENSITIVE);

  /** @return protocol required for the host, or null if there is no rule */
  public abstract String lookup(String host);

  /** @return number of host rules and domain rules */
  public abstract int[] counts();

  /** Same as <code>ProtocolURLNormalizer.normalize(url, scope)</code>. */
  public String normalize(String url) throws MalformedURLException {
    URL u = new URL(url);
    String host = u.getHost();
    if (u.getPort() != -1) {
      return url;
    }
    String requiredProtocol = lookup(host);
    if (requiredProtocol != null && !u.getProtocol().equals(requiredProtocol)) {
      url = new URL(requiredProtocol, host, u.getPort(), u.getFile()).toString();
    }
    return url;
  }

  /** Callback for parsed rules */
  interface RuleConsumer {
    void accept(String host, boolean isDomain, String protocol);
  }

  /** Parse the rules as <code>ProtocolURLNormalizer.readConfiguration()</code> */
  static void parse(Reader configReader, RuleConsumer consumer)
      throws IOException {
    BufferedReader reader = new BufferedReader(configReader);
    String line, host, protocol;
    int delimiterIndex;
    while ((line = reader.readLine()) != null) {
      line = line.trim();
      if (StringUtils.isNotBlank(line) && !line.startsWith("#")) {
        delimiterIndex = line.indexOf(" ");
        if (delimiterIndex == -1) {
          delimiterIndex = line.indexOf("\t");
        }
        if (delimiterIndex == -1) {
          continue;
        }
        host = line.substring(0, delimiterIndex);
        protocol = line.substring(delimiterIndex + 1).trim();
        if (!PROTOCOL_VALIDATOR.matcher(protocol).matches()) {
          continue;
        }
        if (host.startsWith("*.")) {
          consumer.accept(host.substring(2), true, protocol);
        } else {
          consumer.accept(host, false, protocol);
        }
      }
    }
  }

  public static ProtocolRules load(Reader reader, Candidate candidate)
      throws IOException {
    switch (candidate) {
    case BASELINE:
      return Baseline.load(reader);
    case SORTED_BLOB_VIA_TREEMAP:
      return Compact.loadViaTreeMap(reader);
    default:
      return Compact.loadCompact(reader, candidate);
    }
  }

  /** The data structures of the current ProtocolURLNormalizer */
  static final class Baseline extends ProtocolRules {

    private final Map<String, String> protocolsMap = new HashMap<>();
    private final Map<String, String> protocols = new TreeMap<>();
    private final Map<String, String> domainProtocolsMap = new HashMap<>();
    private SuffixStringMatcher domainMatcher = null;

    static Baseline load(Reader reader) throws IOException {
      Baseline b = new Baseline();
      parse(reader, (host, isDomain, protocol) -> {
        b.protocols.putIfAbsent(protocol, protocol);
        protocol = b.protocols.get(protocol);
        if (isDomain) {
          b.domainProtocolsMap.put("." + host, protocol);
          b.protocolsMap.put(host, protocol);
        } else {
          b.protocolsMap.put(host, protocol);
        }
      });
      if (b.domainProtocolsMap.size() > 0) {
        b.domainMatcher = new SuffixStringMatcher(b.domainProtocolsMap.keySet());
      }
      return b;
    }

    @Override
    public String lookup(String host) {
      String requiredProtocol = null;
      if (protocolsMap.containsKey(host)) {
        requiredProtocol = protocolsMap.get(host);
      } else if (domainMatcher != null) {
        String domainMatch = domainMatcher.longestMatch(host);
        if (domainMatch != null) {
          requiredProtocol = domainProtocolsMap.get(domainMatch);
        }
      }
      return requiredProtocol;
    }

    @Override
    public int[] counts() {
      return new int[] { protocolsMap.size(), domainProtocolsMap.size() };
    }

    @Override
    public Map<String, Object> memoryParts() {
      Map<String, Object> parts = new LinkedHashMap<>();
      parts.put("hostMap", protocolsMap);
      parts.put("domainMap", domainProtocolsMap);
      parts.put("domainTrie", domainMatcher);
      return parts;
    }
  }

  /**
   * One {@link KeyIndex} holding host names as keys and domain names prefixed
   * by a dot (<code>.example.com</code>), values are indices into a dictionary
   * of protocols. The domain lookup walks over the dots in the host name, from
   * the longest suffix to the shortest, which replaces the suffix trie.
   */
  static final class Compact extends ProtocolRules {

    private final KeyIndex index;
    private final String[] protocols;
    private final int domains;

    private Compact(KeyIndex index, String[] protocols, int domains) {
      this.index = index;
      this.protocols = protocols;
      this.domains = domains;
    }

    static Compact loadCompact(Reader reader, Candidate candidate) throws IOException {
      KeyIndexBuilder builder = new KeyIndexBuilder();
      Map<String, Integer> dict = new LinkedHashMap<>();
      int[] domains = new int[1];
      parse(reader, (host, isDomain, protocol) -> {
        int p = dict.computeIfAbsent(protocol, k -> dict.size());
        if (isDomain) {
          builder.add("." + host, p);
          domains[0]++;
        }
        builder.add(host, p);
      });
      return build(builder, dict, domains[0], candidate);
    }

    /** Load all rules into a TreeMap first as done in the CC prototype */
    static Compact loadViaTreeMap(Reader reader) throws IOException {
      Map<String, String> sorted = new TreeMap<>();
      Map<String, String> protocolStrings = new HashMap<>();
      parse(reader, (host, isDomain, protocol) -> {
        protocol = protocolStrings.computeIfAbsent(protocol, k -> k);
        if (isDomain) {
          sorted.put("." + host, protocol);
        }
        sorted.put(host, protocol);
      });
      Checkpoint.mark("treemap loaded");
      KeyIndexBuilder builder = new KeyIndexBuilder();
      Map<String, Integer> dict = new LinkedHashMap<>();
      int domains = 0;
      for (Map.Entry<String, String> e : sorted.entrySet()) {
        builder.add(e.getKey(), dict.computeIfAbsent(e.getValue(), k -> dict.size()));
        if (e.getKey().startsWith(".")) {
          domains++;
        }
      }
      Compact c = build(builder, dict, domains, Candidate.SORTED_BLOB);
      Checkpoint.mark("built, treemap still referenced");
      sorted.clear();
      return c;
    }

    private static Compact build(KeyIndexBuilder builder,
        Map<String, Integer> dict, int domains, Candidate candidate) {
      KeyIndex index = builder.build(candidate);
      return new Compact(index, dict.keySet().toArray(new String[0]), domains);
    }

    @Override
    public String lookup(String host) {
      int v = index.get(host);
      if (v == KeyIndex.NOT_FOUND) {
        // longest matching domain suffix ".example.com" first
        int pos = host.indexOf('.');
        while (pos != -1) {
          v = index.get(host, pos);
          if (v != KeyIndex.NOT_FOUND) {
            break;
          }
          pos = host.indexOf('.', pos + 1);
        }
        if (v == KeyIndex.NOT_FOUND) {
          return null;
        }
      }
      return protocols[v];
    }

    @Override
    public int[] counts() {
      // note: with duplicate domain rules the number of keys may be lower
      return new int[] { index.size() - domains, domains };
    }

    @Override
    public Map<String, Object> memoryParts() {
      Map<String, Object> parts = new LinkedHashMap<>();
      parts.put("index", index);
      parts.put("protocols", protocols);
      return parts;
    }
  }
}
