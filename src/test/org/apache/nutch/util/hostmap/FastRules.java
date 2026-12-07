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
import java.net.URL;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import org.apache.commons.lang3.StringUtils;

import com.google.common.collect.LinkedHashMultimap;
import com.google.common.collect.Multimap;

/**
 * Rules of the plugin urlfilter-fast: per host or domain a list of deny rules
 * (regular expressions on the URL path or path and query). Parsing, lookup and
 * filtering replicate <code>org.apache.nutch.urlfilter.fast.FastURLFilter</code>
 * (length limits excluded).
 */
public abstract class FastRules implements Measurable {

  private static final Pattern CATCH_ALL_RULE = Pattern
      .compile("^\\s*DenyPath(?:Query)?\\s+\\.[*?]\\s*$");

  /**
   * Look up the rules for a host in the same order as
   * <code>FastURLFilter.filter()</code> (host rules, domain rules for the host
   * name, for every domain suffix, and global rules) without matching them.
   *
   * @return hash of the number of rules found per lookup, to be consumed by a
   *         black hole
   */
  public abstract int lookup(String host);

  /** @return true if the URL is rejected */
  public abstract boolean reject(URL u);

  /** @return number of host keys and domain keys */
  public abstract int[] counts();

  /** Same as <code>FastURLFilter.filter(url)</code> */
  public String filter(String url) {
    URL u;
    try {
      u = new URL(url);
    } catch (Exception e) {
      return null;
    }
    return reject(u) ? null : url;
  }

  public static FastRules load(Reader reader, Candidate candidate)
      throws IOException {
    if (candidate == Candidate.BASELINE) {
      return Baseline.load(reader);
    }
    return Compact.loadCompact(reader, candidate);
  }

  /** Callback for parsed rules */
  interface RuleConsumer {
    void accept(String key, boolean isHost, String ruleLine, int lineno);
  }

  /** Parse rule file as <code>FastURLFilter.reloadRules(Reader)</code> */
  static void parse(Reader rules, RuleConsumer consumer) throws IOException {
    BufferedReader reader = new BufferedReader(rules);
    String current = null;
    boolean host = false;
    int lineno = 0;
    String line;
    while ((line = reader.readLine()) != null) {
      lineno++;
      line = line.trim();
      if (line.indexOf("#") != -1) {
        line = line.substring(0, line.indexOf("#")).trim();
      }
      if (StringUtils.isBlank(line)) {
        continue;
      }
      if (line.startsWith("Host")) {
        host = true;
        current = line.split("\\s+")[1];
      } else if (line.startsWith("Domain")) {
        host = false;
        current = line.split("\\s+")[1];
      } else {
        if (current == null) {
          continue;
        }
        consumer.accept(current, host, line, lineno);
      }
    }
  }

  /** @return the rule or null if the line is not a valid rule */
  static Rule createRule(String line) {
    try {
      if (CATCH_ALL_RULE.matcher(line).matches()) {
        return DenyAllRule.getInstance();
      } else if (line.startsWith("DenyPathQuery")) {
        return new DenyPathQueryRule(line.split("\\s+")[1]);
      } else if (line.startsWith("DenyPath")) {
        return new DenyPathRule(line.split("\\s+")[1]);
      }
    } catch (Exception e) {
      // invalid regex
    }
    return null;
  }

  /** The data structures of the current FastURLFilter */
  static final class Baseline extends FastRules {

    private final Multimap<String, Rule> hostRules = LinkedHashMultimap.create();
    private final Multimap<String, Rule> domainRules = LinkedHashMultimap.create();

    static Baseline load(Reader reader) throws IOException {
      Baseline b = new Baseline();
      parse(reader, (key, isHost, line, lineno) -> {
        Rule rule = createRule(line);
        if (rule == null) {
          return;
        }
        if (isHost) {
          b.hostRules.put(key, rule);
        } else {
          b.domainRules.put(key, rule);
        }
      });
      return b;
    }

    @Override
    public int lookup(String hostname) {
      int h = hostRules.get(hostname).size();
      h = 31 * h + domainRules.get(hostname).size();
      int start = 0;
      int pos;
      while ((pos = hostname.indexOf('.', start)) != -1) {
        start = pos + 1;
        h = 31 * h + domainRules.get(hostname.substring(start)).size();
      }
      return 31 * h + domainRules.get(".").size();
    }

    @Override
    public boolean reject(URL u) {
      String hostname = u.getHost();
      for (Rule rule : hostRules.get(hostname)) {
        if (rule.match(u)) {
          return true;
        }
      }
      for (Rule rule : domainRules.get(hostname)) {
        if (rule.match(u)) {
          return true;
        }
      }
      int start = 0;
      int pos;
      while ((pos = hostname.indexOf('.', start)) != -1) {
        start = pos + 1;
        String domain = hostname.substring(start);
        for (Rule rule : domainRules.get(domain)) {
          if (rule.match(u)) {
            return true;
          }
        }
      }
      for (Rule rule : domainRules.get(".")) {
        if (rule.match(u)) {
          return true;
        }
      }
      return false;
    }

    @Override
    public int[] counts() {
      return new int[] { hostRules.keySet().size(), domainRules.keySet().size() };
    }

    @Override
    public Map<String, Object> memoryParts() {
      Map<String, Object> parts = new LinkedHashMap<>();
      parts.put("hostRules", hostRules);
      parts.put("domainRules", domainRules);
      return parts;
    }
  }

  /**
   * Two {@link KeyIndex}es (host and domain keys) with values pointing into a
   * dictionary of distinct rule lists. Rules are deduplicated (each regular
   * expression is compiled once), and so are rule lists.
   */
  static final class Compact extends FastRules {

    private static final Rule[] EMPTY = new Rule[0];

    private final KeyIndex hostIndex;
    private final KeyIndex domainIndex;
    private final Rule[][] ruleLists;
    private final Rule[] globalRules;

    private Compact(KeyIndex hostIndex, KeyIndex domainIndex, Rule[][] ruleLists) {
      this.hostIndex = hostIndex;
      this.domainIndex = domainIndex;
      this.ruleLists = ruleLists;
      int g = domainIndex.get(".");
      this.globalRules = g == KeyIndex.NOT_FOUND ? EMPTY : ruleLists[g];
    }

    /** Dictionaries used only while loading */
    private static final class Dictionary {
      final Map<String, Rule> rules = new HashMap<>();
      final Map<List<Rule>, Integer> listIds = new HashMap<>();
      final List<Rule[]> lists = new ArrayList<>();

      Rule rule(String line) {
        // rules are equal if type and regex are equal
        String[] parts = line.split("\\s+");
        String key = parts.length > 1 ? parts[0] + ' ' + parts[1] : line;
        if (CATCH_ALL_RULE.matcher(line).matches()) {
          key = "*";
        }
        Rule r = rules.get(key);
        if (r == null && !rules.containsKey(key)) {
          r = createRule(line);
          rules.put(key, r);
        }
        return r;
      }

      int listId(Collection<Rule> list) {
        List<Rule> l = new ArrayList<>(list);
        Integer id = listIds.get(l);
        if (id == null) {
          id = lists.size();
          lists.add(l.toArray(EMPTY));
          listIds.put(l, id);
        }
        return id;
      }

      /** Concatenate rule lists, keeping the first occurrence of a rule */
      int merge(int older, int newer) {
        Set<Rule> merged = new LinkedHashSet<>(Arrays.asList(lists.get(older)));
        merged.addAll(Arrays.asList(lists.get(newer)));
        return listId(merged);
      }
    }

    static Compact loadCompact(Reader reader, Candidate candidate) throws IOException {
      Dictionary dict = new Dictionary();
      KeyIndexBuilder hosts = new KeyIndexBuilder(dict::merge);
      KeyIndexBuilder domains = new KeyIndexBuilder(dict::merge);
      // rules of the current Host/Domain block
      Set<Rule> block = new LinkedHashSet<>();
      String[] current = new String[1];
      boolean[] currentIsHost = new boolean[1];
      Runnable flush = () -> {
        if (current[0] != null && !block.isEmpty()) {
          int id = dict.listId(block);
          (currentIsHost[0] ? hosts : domains).add(current[0], id);
        }
        block.clear();
      };
      parse(reader, (key, isHost, line, lineno) -> {
        // the parser does not report empty blocks, a new block starts if key
        // or type change. Consecutive blocks with same key are merged anyway.
        if (current[0] == null || !current[0].equals(key)
            || currentIsHost[0] != isHost) {
          flush.run();
          current[0] = key;
          currentIsHost[0] = isHost;
        }
        Rule rule = dict.rule(line);
        if (rule != null) {
          block.add(rule);
        }
      });
      flush.run();
      KeyIndex hostIndex = hosts.build(candidate);
      KeyIndex domainIndex = domains.build(candidate);
      Checkpoint.mark("built, dictionaries still referenced");
      return new Compact(hostIndex, domainIndex,
          dict.lists.toArray(new Rule[0][]));
    }

    @Override
    public int lookup(String hostname) {
      int h = size(hostIndex.get(hostname));
      h = 31 * h + size(domainIndex.get(hostname));
      int pos = hostname.indexOf('.');
      while (pos != -1) {
        h = 31 * h + size(domainIndex.get(hostname, pos + 1));
        pos = hostname.indexOf('.', pos + 1);
      }
      return 31 * h + globalRules.length;
    }

    private int size(int id) {
      return id == KeyIndex.NOT_FOUND ? 0 : ruleLists[id].length;
    }

    private static boolean matches(Rule[] rules, URL u) {
      for (Rule rule : rules) {
        if (rule.match(u)) {
          return true;
        }
      }
      return false;
    }

    private boolean matches(int id, URL u) {
      return id != KeyIndex.NOT_FOUND && matches(ruleLists[id], u);
    }

    @Override
    public boolean reject(URL u) {
      String hostname = u.getHost();
      if (matches(hostIndex.get(hostname), u)
          || matches(domainIndex.get(hostname), u)) {
        return true;
      }
      int pos = hostname.indexOf('.');
      while (pos != -1) {
        if (matches(domainIndex.get(hostname, pos + 1), u)) {
          return true;
        }
        pos = hostname.indexOf('.', pos + 1);
      }
      return matches(globalRules, u);
    }

    @Override
    public int[] counts() {
      return new int[] { hostIndex.size(), domainIndex.size() };
    }

    /** @return number of distinct rule lists */
    int ruleLists() {
      return ruleLists.length;
    }

    @Override
    public Map<String, Object> memoryParts() {
      Map<String, Object> parts = new LinkedHashMap<>();
      parts.put("hostIndex", hostIndex);
      parts.put("domainIndex", domainIndex);
      parts.put("ruleLists", ruleLists);
      return parts;
    }
  }

  /* Rule classes copied from FastURLFilter */

  public static class Rule {
    protected Pattern pattern;

    Rule() {
    }

    public Rule(String regex) {
      pattern = Pattern.compile(regex);
    }

    public boolean match(URL url) {
      return pattern.matcher(url.toString()).find();
    }

    @Override
    public String toString() {
      return pattern.toString();
    }
  }

  public static class DenyPathRule extends Rule {
    public DenyPathRule(String regex) {
      super(regex);
    }

    @Override
    public boolean match(URL url) {
      String haystack = url.getPath();
      return pattern.matcher(haystack).find();
    }
  }

  /** Rule for <code>DenyPath .*</code> or <code>DenyPath .?</code> */
  public static class DenyAllRule extends Rule {

    private static Rule instance = new DenyAllRule(".");

    private DenyAllRule(String regex) {
      super(regex);
    }

    public static Rule getInstance() {
      return instance;
    }

    @Override
    public boolean match(URL url) {
      return true;
    }
  }

  public static class DenyPathQueryRule extends Rule {
    public DenyPathQueryRule(String regex) {
      super(regex);
    }

    @Override
    public boolean match(URL url) {
      String haystack = url.getFile();
      return pattern.matcher(haystack).find();
    }
  }
}
