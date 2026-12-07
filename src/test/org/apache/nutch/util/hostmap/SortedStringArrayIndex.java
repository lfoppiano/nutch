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

import java.util.Arrays;

/**
 * Sorted <code>String[]</code> and parallel packed values, looked up by binary
 * search. Corresponds to the prototype <code>SortedHostProtocolTable</code>,
 * with packed value indices instead of a parallel <code>String[]</code>.
 */
final class SortedStringArrayIndex implements KeyIndex {

  private final String[] keys;
  private final PackedValues values;

  private SortedStringArrayIndex(String[] keys, PackedValues values) {
    this.keys = keys;
    this.values = values;
  }

  /** @param keys distinct keys in any order */
  static SortedStringArrayIndex build(String[] keys, int[] values, int maxValue) {
    int n = keys.length;
    int[] perm = new int[n];
    for (int i = 0; i < n; i++) {
      perm[i] = i;
    }
    IntSorts.stableSort(perm, (a, b) -> keys[a].compareTo(keys[b]));
    String[] sortedKeys = new String[n];
    int[] sortedValues = new int[n];
    for (int i = 0; i < n; i++) {
      sortedKeys[i] = keys[perm[i]];
      sortedValues[i] = values[perm[i]];
    }
    return new SortedStringArrayIndex(sortedKeys,
        PackedValues.of(sortedValues, n, maxValue));
  }

  @Override
  public int size() {
    return keys.length;
  }

  @Override
  public int get(String key) {
    int i = Arrays.binarySearch(keys, key);
    return i >= 0 ? values.get(i) : NOT_FOUND;
  }
}
