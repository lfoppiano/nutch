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

import java.io.IOException;
import java.net.MalformedURLException;
import java.net.URL;
import java.util.concurrent.TimeUnit;

import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Level;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OperationsPerInvocation;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.Warmup;
import org.openjdk.jmh.infra.Blackhole;

/**
 * CPU time per lookup of the {@link Candidate} implementations of protocol and
 * urlfilter-fast rule sets. Run by <code>ant benchmark-hostmap-cpu</code>.
 *
 * <ul>
 * <li><code>protocolLookup</code>: <code>ProtocolURLNormalizer</code> rule
 * lookup for a host name (exact host, then longest domain suffix)</li>
 * <li><code>protocolNormalize</code>: full
 * <code>ProtocolURLNormalizer.normalize(url)</code> incl. URL parsing</li>
 * <li><code>fastLookup</code>: all <code>FastURLFilter</code> rule lookups for
 * a host name (host, domain, every domain suffix, global), without regex
 * matching</li>
 * <li><code>fastFilter</code>: full <code>FastURLFilter.filter(url)</code> incl.
 * URL parsing and regex matching</li>
 * <li><code>urlParse</code>: reference, parsing the URL and extracting the
 * host name only</li>
 * </ul>
 *
 * Query sets (parameter <code>queries</code>) are described in
 * {@link BenchmarkData#hosts}. Each invocation processes a batch of
 * {@value #BATCH} queries cycling through the query set, scores are per query.
 */
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 3, time = 2)
@Measurement(iterations = 5, time = 2)
@Fork(1)
public class HostRuleMapBenchmark {

  static final int BATCH = 1024;

  static int querySetSize() {
    return Integer.getInteger("queries.size", 1 << 20);
  }

  @State(Scope.Thread)
  public static class ProtocolState {
    @Param({ "BASELINE", "HASHMAP", "FASTUTIL", "SORTED_STRINGS", "SORTED_BLOB",
        "HASHED_BLOB" })
    public String candidate;

    @Param({ "hit", "domain", "miss", "mixed" })
    public String queries;

    ProtocolRules rules;
    String[] hosts;
    String[] urls;
    int cursor = 0;

    @Setup(Level.Trial)
    public void setup() throws IOException {
      rules = BenchmarkData.loadProtocolRules(Candidate.valueOf(candidate));
      hosts = BenchmarkData.hosts(
          BenchmarkData.readKeys(BenchmarkData.DATASET_PROTOCOL), queries,
          querySetSize());
      urls = BenchmarkData.urls(hosts, "http");
    }
  }

  @State(Scope.Thread)
  public static class FastState {
    @Param({ "BASELINE", "HASHMAP", "FASTUTIL", "SORTED_STRINGS", "SORTED_BLOB",
        "HASHED_BLOB" })
    public String candidate;

    @Param({ "hit", "domain", "miss", "mixed" })
    public String queries;

    FastRules rules;
    String[] hosts;
    String[] urls;
    int cursor = 0;

    @Setup(Level.Trial)
    public void setup() throws IOException {
      rules = BenchmarkData.loadFastRules(Candidate.valueOf(candidate));
      hosts = BenchmarkData.hosts(
          BenchmarkData.readKeys(BenchmarkData.DATASET_FAST), queries,
          querySetSize());
      urls = BenchmarkData.urls(hosts, "https");
    }
  }

  @State(Scope.Thread)
  public static class UrlState {
    @Param({ "mixed" })
    public String queries;

    String[] urls;
    int cursor = 0;

    @Setup(Level.Trial)
    public void setup() throws IOException {
      urls = BenchmarkData.urls(BenchmarkData.hosts(
          BenchmarkData.readKeys(BenchmarkData.DATASET_FAST), queries,
          querySetSize()), "https");
    }
  }

  @Benchmark
  @OperationsPerInvocation(BATCH)
  public void protocolLookup(ProtocolState s, Blackhole bh) {
    String[] q = s.hosts;
    int c = s.cursor;
    for (int i = 0; i < BATCH; i++) {
      bh.consume(s.rules.lookup(q[c]));
      if (++c == q.length) {
        c = 0;
      }
    }
    s.cursor = c;
  }

  @Benchmark
  @OperationsPerInvocation(BATCH)
  public void protocolNormalize(ProtocolState s, Blackhole bh)
      throws MalformedURLException {
    String[] q = s.urls;
    int c = s.cursor;
    for (int i = 0; i < BATCH; i++) {
      bh.consume(s.rules.normalize(q[c]));
      if (++c == q.length) {
        c = 0;
      }
    }
    s.cursor = c;
  }

  @Benchmark
  @OperationsPerInvocation(BATCH)
  public void fastLookup(FastState s, Blackhole bh) {
    String[] q = s.hosts;
    int c = s.cursor;
    for (int i = 0; i < BATCH; i++) {
      bh.consume(s.rules.lookup(q[c]));
      if (++c == q.length) {
        c = 0;
      }
    }
    s.cursor = c;
  }

  @Benchmark
  @OperationsPerInvocation(BATCH)
  public void fastFilter(FastState s, Blackhole bh) {
    String[] q = s.urls;
    int c = s.cursor;
    for (int i = 0; i < BATCH; i++) {
      bh.consume(s.rules.filter(q[c]));
      if (++c == q.length) {
        c = 0;
      }
    }
    s.cursor = c;
  }

  @Benchmark
  @OperationsPerInvocation(BATCH)
  public void urlParse(UrlState s, Blackhole bh) throws MalformedURLException {
    String[] q = s.urls;
    int c = s.cursor;
    for (int i = 0; i < BATCH; i++) {
      bh.consume(new URL(q[c]).getHost());
      if (++c == q.length) {
        c = 0;
      }
    }
    s.cursor = c;
  }
}
