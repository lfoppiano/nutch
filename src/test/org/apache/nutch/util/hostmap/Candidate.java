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

/** Implementations of per-host rule maps compared by the benchmarks. */
public enum Candidate {

  /**
   * The data structures currently used by the plugins: urlnormalizer-protocol
   * (<code>HashMap</code> for hosts, <code>HashMap</code> and
   * <code>SuffixStringMatcher</code> trie for domains) and urlfilter-fast (two
   * Guava <code>LinkedHashMultimap</code>s).
   */
  BASELINE,

  /** <code>java.util.HashMap&lt;String,Integer&gt;</code> with shared boxed values. */
  HASHMAP,

  /**
   * fastutil <code>Object2ByteOpenHashMap</code> (or the short/int variant if
   * there are more distinct values), trimmed after loading.
   */
  FASTUTIL,

  /**
   * Sorted <code>String[]</code> plus packed value array, binary search
   * (prototype <code>SortedHostProtocolTable</code>).
   */
  SORTED_STRINGS,

  /**
   * All keys as reversed UTF-8 bytes concatenated into one sorted
   * <code>byte[]</code>, plus offsets and packed values, unsigned binary search
   * (prototype <code>SortedBinaryHostProtocolTable</code>).
   */
  SORTED_BLOB,

  /**
   * Same byte blob, offsets and values as {@link #SORTED_BLOB} plus an
   * open-addressing <code>int[]</code> hash table: O(1) lookup without
   * <code>String</code> objects.
   */
  HASHED_BLOB,

  /**
   * {@link #SORTED_BLOB} built as in the CC prototype: all rules are first
   * loaded into a <code>TreeMap&lt;String,String&gt;</code>. Same structure
   * and lookup as {@link #SORTED_BLOB}, only used to measure the peak heap
   * during loading. Protocol rules only.
   */
  SORTED_BLOB_VIA_TREEMAP;
}
