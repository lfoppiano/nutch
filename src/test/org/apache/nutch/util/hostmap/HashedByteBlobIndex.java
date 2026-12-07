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
 * Keys as reversed UTF-8 bytes in one <code>byte[]</code> (same layout as
 * {@link SortedByteBlobIndex}) plus an open-addressing hash table
 * (<code>int[]</code>, linear probing) holding entry numbers. Lookup is O(1)
 * and does not require <code>String</code> objects to be held in memory. The
 * table size is not restricted to powers of two, so that the memory overhead is
 * close to <code>4 bytes / loadFactor</code> per key.
 */
final class HashedByteBlobIndex implements KeyIndex {

  private final byte[] blob;
  private final int[] offsets;
  private final PackedValues values;
  // slot holds entry number + 1, 0 = empty
  private final int[] table;
  private final int n;

  HashedByteBlobIndex(byte[] blob, int[] offsets, PackedValues values,
      float loadFactor) {
    this.blob = blob;
    this.offsets = offsets;
    this.values = values;
    this.n = offsets.length - 1;
    int size = Math.max(n + 1, (int) Math.ceil(n / (double) loadFactor));
    this.table = new int[size];
    for (int e = 0; e < n; e++) {
      int slot = slot(hash(blob, offsets[e], offsets[e + 1]));
      while (table[slot] != 0) {
        if (++slot == table.length) {
          slot = 0;
        }
      }
      table[slot] = e + 1;
    }
  }

  @Override
  public int size() {
    return n;
  }

  @Override
  public int get(String key) {
    return find(KeyIndexBuilder.reversedUtf8(key, 0));
  }

  @Override
  public int get(String s, int from) {
    return find(KeyIndexBuilder.reversedUtf8(s, from));
  }

  private int find(byte[] q) {
    int slot = slot(hash(q, 0, q.length));
    int e;
    while ((e = table[slot]) != 0) {
      e--;
      int start = offsets[e];
      int end = offsets[e + 1];
      if (end - start == q.length
          && Arrays.equals(blob, start, end, q, 0, q.length)) {
        return values.get(e);
      }
      if (++slot == table.length) {
        slot = 0;
      }
    }
    return NOT_FOUND;
  }

  /** Map a 32-bit hash to [0, table.length) without modulo. */
  private int slot(int hash) {
    return (int) (((hash & 0xFFFFFFFFL) * table.length) >>> 32);
  }

  /** FNV-1a, finalized by the MurmurHash3 fmix32 avalanche. */
  static int hash(byte[] b, int from, int to) {
    int h = 0x811C9DC5;
    for (int i = from; i < to; i++) {
      h ^= b[i];
      h *= 0x01000193;
    }
    h ^= h >>> 16;
    h *= 0x85EBCA6B;
    h ^= h >>> 13;
    h *= 0xC2B2AE35;
    h ^= h >>> 16;
    return h;
  }
}
