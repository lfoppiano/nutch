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
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryMXBean;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.openjdk.jol.info.GraphStats;

/**
 * Measures the heap memory used by the {@link Candidate} implementations of
 * protocol and urlfilter-fast rule sets. Every candidate is measured in a fresh
 * JVM:
 * <ol>
 * <li>cold load time (first load in the JVM, as when a Nutch task starts)</li>
 * <li>retained size of the loaded rule set, measured by JOL (object graph
 * walk) and cross-checked by the difference of used heap after full GCs</li>
 * <li>peak live heap during loading: used heap after a full GC at the
 * {@link Checkpoint}s where temporary structures are still referenced</li>
 * </ol>
 *
 * Run by <code>ant benchmark-hostmap-memory</code>. System properties (in
 * addition to those of {@link BenchmarkData}):
 * <ul>
 * <li><code>hostmap.datasets</code>: comma-separated, default
 * <code>fast,protocol</code></li>
 * <li><code>hostmap.candidates</code>: comma-separated, default all</li>
 * <li><code>hostmap.xmx</code>: max. heap of the child JVMs, default
 * <code>16g</code></li>
 * <li><code>hostmap.report</code>: write the Markdown report to this file</li>
 * </ul>
 */
public class HostRuleMapMemory {

  private static final double MIB = 1024.0 * 1024.0;
  private static final String RESULT = "RESULT\t";
  private static final String[] PASS_THROUGH_PROPERTIES = { "fast.rules",
      "protocol.rules" };

  public static void main(String[] args) throws Exception {
    if (args.length == 3 && args[0].equals("--child")) {
      child(args[1], Candidate.valueOf(args[2]));
      return;
    }
    driver();
  }

  private static void driver() throws Exception {
    String[] datasets = System.getProperty("hostmap.datasets", "fast,protocol")
        .split(",");
    String candidatesProp = System.getProperty("hostmap.candidates", "");
    String xmx = System.getProperty("hostmap.xmx", "16g");
    String java = Paths.get(System.getProperty("java.home"), "bin", "java")
        .toString();

    StringBuilder report = new StringBuilder();
    report.append("## Heap memory of per-host rule maps\n\n");
    environment(report);

    for (String dataset : datasets) {
      String rules = BenchmarkData.rulesPath(dataset); // generate synthetic
      BenchmarkData.Keys keys = BenchmarkData.readKeys(dataset);
      int numKeys = keys.all.size();
      report.append(String.format(Locale.ROOT,
          "### Dataset `%s`: %s%n%n- rule file: `%s`%n- distinct keys: %,d (%,d exact, %,d domain)%n%n",
          dataset,
          dataset.equals(BenchmarkData.DATASET_PROTOCOL)
              ? (BenchmarkData.isProtocolRulesSynthetic()
                  ? "urlnormalizer-protocol (SYNTHETIC rules derived from urlfilter-fast keys)"
                  : "urlnormalizer-protocol")
              : "urlfilter-fast",
          rules, numKeys, keys.exact.size(), keys.domains.size()));
      keys = null;
      report.append(
          "| candidate | load time (s) | retained (MiB, JOL) | bytes/key | retained (MiB, GC delta) | peak live during load (MiB) | components (MiB) |\n");
      report.append("|---|---:|---:|---:|---:|---:|---|\n");

      List<Candidate> candidates = new ArrayList<>();
      for (Candidate c : Candidate.values()) {
        if (c == Candidate.SORTED_BLOB_VIA_TREEMAP
            && !dataset.equals(BenchmarkData.DATASET_PROTOCOL)) {
          continue;
        }
        if (candidatesProp.isEmpty()
            || Arrays.asList(candidatesProp.split(",")).contains(c.name())) {
          candidates.add(c);
        }
      }

      for (Candidate c : candidates) {
        List<String> cmd = new ArrayList<>();
        cmd.add(java);
        cmd.add("-Xmx" + xmx);
        cmd.add("-Djdk.attach.allowAttachSelf=true");
        cmd.add("-XX:+EnableDynamicAgentLoading");
        // required to walk lambdas (hidden classes) referenced by
        // java.util.regex.Pattern
        cmd.add("-Djol.magicFieldOffset=true");
        for (String p : PASS_THROUGH_PROPERTIES) {
          if (System.getProperty(p) != null) {
            cmd.add("-D" + p + "=" + System.getProperty(p));
          }
        }
        cmd.add("-cp");
        cmd.add(System.getProperty("java.class.path"));
        cmd.add(HostRuleMapMemory.class.getName());
        cmd.add("--child");
        cmd.add(dataset);
        cmd.add(c.name());
        System.err.println("Measuring " + dataset + " " + c);
        Process proc = new ProcessBuilder(cmd)
            .redirectError(ProcessBuilder.Redirect.INHERIT).start();
        String result = null;
        try (BufferedReader r = new BufferedReader(new InputStreamReader(
            proc.getInputStream(), StandardCharsets.UTF_8))) {
          String line;
          while ((line = r.readLine()) != null) {
            System.err.println("  " + line);
            if (line.startsWith(RESULT)) {
              result = line.substring(RESULT.length());
            }
          }
        }
        int exit = proc.waitFor();
        if (exit != 0 || result == null) {
          report.append(String.format(Locale.ROOT,
              "| %s | failed (exit code %d) | | | | | |%n", c, exit));
          continue;
        }
        // loadSec, jolBytes, gcBytes, peakBytes, parts
        String[] f = result.split("\t");
        long jol = Long.parseLong(f[1]);
        report.append(String.format(Locale.ROOT,
            "| %s | %.2f | %.1f | %.1f | %.1f | %.1f | %s |%n", c,
            Double.parseDouble(f[0]), jol / MIB, jol / (double) numKeys,
            Long.parseLong(f[2]) / MIB, Long.parseLong(f[3]) / MIB,
            f.length > 4 ? f[4] : ""));
      }
      report.append("\n");
    }

    System.out.println();
    System.out.println(report);
    String reportFile = System.getProperty("hostmap.report");
    if (reportFile != null && !reportFile.isEmpty()) {
      Files.writeString(Paths.get(reportFile), report);
      System.err.println("Report written to " + reportFile);
    }
  }

  static void environment(StringBuilder report) {
    report.append(String.format(Locale.ROOT, "- JVM: %s %s (%s), max. heap %s%n",
        System.getProperty("java.vm.name"), System.getProperty("java.version"),
        System.getProperty("os.arch"),
        System.getProperty("hostmap.xmx", "16g")));
    report.append(String.format(Locale.ROOT, "- CPU: %s, %d cores%n", cpuModel(),
        Runtime.getRuntime().availableProcessors()));
    for (String entry : System.getProperty("java.class.path")
        .split(File.pathSeparator)) {
      if (new File(entry).getName().startsWith("fastutil")) {
        report.append(String.format(Locale.ROOT, "- fastutil jar: %s, %.1f MiB%n",
            new File(entry).getName(), new File(entry).length() / MIB));
      }
    }
    report.append("\n");
  }

  private static String cpuModel() {
    try {
      for (String line : Files.readAllLines(Paths.get("/proc/cpuinfo"))) {
        if (line.startsWith("model name")) {
          return line.substring(line.indexOf(':') + 1).trim();
        }
      }
    } catch (IOException e) {
      // ignore
    }
    return System.getProperty("os.arch");
  }

  private static Measurable load(String dataset, Candidate c) throws IOException {
    return dataset.equals(BenchmarkData.DATASET_PROTOCOL)
        ? BenchmarkData.loadProtocolRules(c)
        : BenchmarkData.loadFastRules(c);
  }

  private static void child(String dataset, Candidate c) throws Exception {
    MemoryMXBean mem = ManagementFactory.getMemoryMXBean();

    // 1. cold load time
    long t0 = System.nanoTime();
    Measurable m = load(dataset, c);
    double loadSec = (System.nanoTime() - t0) / 1e9;
    m = null;

    // 2. peak and retained heap
    final long base = usedAfterGc(mem);
    final long[] peak = { 0 };
    StringBuilder phases = new StringBuilder();
    Checkpoint.setHook(phase -> {
      long used = usedAfterGc(mem) - base;
      peak[0] = Math.max(peak[0], used);
      phases.append(String.format(Locale.ROOT, " [%s: %.1f MiB]", phase, used / MIB));
    });
    m = load(dataset, c);
    Checkpoint.setHook(null);
    long retainedGc = usedAfterGc(mem) - base;
    peak[0] = Math.max(peak[0], retainedGc);
    System.out.println("phases:" + phases);

    // 3. retained size per component
    long total = GraphStats.parseInstance(m).totalSize();
    StringBuilder parts = new StringBuilder();
    for (Map.Entry<String, Object> part : m.memoryParts().entrySet()) {
      long size = part.getValue() == null ? 0
          : GraphStats.parseInstance(part.getValue()).totalSize();
      if (parts.length() > 0) {
        parts.append(", ");
      }
      parts.append(String.format(Locale.ROOT, "%s %.1f", part.getKey(), size / MIB));
    }
    int[] counts = m instanceof ProtocolRules ? ((ProtocolRules) m).counts()
        : ((FastRules) m).counts();
    System.out.println("counts: " + Arrays.toString(counts));
    if (m instanceof FastRules.Compact) {
      System.out.println("distinct rule lists: " + ((FastRules.Compact) m).ruleLists());
    }
    System.out.println(RESULT
        + String.format(Locale.ROOT, "%.3f\t%d\t%d\t%d\t%s", loadSec, total,
            retainedGc, peak[0], parts));
    // keep m reachable until measured
    if (m.memoryParts().isEmpty()) {
      System.out.println();
    }
  }

  private static long usedAfterGc(MemoryMXBean mem) {
    for (int i = 0; i < 3; i++) {
      System.gc();
    }
    return mem.getHeapMemoryUsage().getUsed();
  }
}
