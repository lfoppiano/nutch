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

import java.lang.ref.Reference;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.function.IntBinaryOperator;

import it.unimi.dsi.fastutil.objects.Object2ByteOpenHashMap;
import it.unimi.dsi.fastutil.objects.Object2IntOpenHashMap;
import it.unimi.dsi.fastutil.objects.Object2ShortOpenHashMap;

/**
 * Collects key-value pairs and builds a {@link KeyIndex} of any
 * {@link Candidate} type.
 *
 * <p>
 * Keys are stored directly as reversed UTF-8 bytes in one growing byte array,
 * no <code>String</code> or map entry objects are held while loading, which
 * keeps the peak heap during loading close to the size of the final compact
 * structure. Duplicate keys are resolved in insertion order by a merge function
 * (default: last value wins, same as <code>Map.put</code>).
 */
public final class KeyIndexBuilder {

  /** Merge function keeping the value added last. */
  public static final IntBinaryOperator LAST_WINS = (older, newer) -> newer;

  private final IntBinaryOperator merge;

  private byte[] blob = new byte[1 << 16];
  // entry i occupies blob[offsets[i], offsets[i + 1])
  private int[] offsets = new int[1 << 12];
  private int[] values = new int[1 << 12];
  private int n = 0;

  public KeyIndexBuilder() {
    this(LAST_WINS);
  }

  /**
   * @param merge
   *          called for duplicate keys with the value of the earlier and the
   *          later occurrence, returns the value to keep
   */
  public KeyIndexBuilder(IntBinaryOperator merge) {
    this.merge = merge;
  }

  public int size() {
    return n;
  }

  /**
   * @param key
   *          the key
   * @param value
   *          non-negative value
   */
  public void add(String key, int value) {
    if (value < 0) {
      throw new IllegalArgumentException("Negative value " + value);
    }
    byte[] k = key.getBytes(StandardCharsets.UTF_8);
    int start = offsets[n];
    if (start + k.length > blob.length) {
      long newLength = Math.max(2L * blob.length, (long) start + k.length);
      if (newLength > Integer.MAX_VALUE - 8) {
        throw new IllegalStateException("Keys exceed maximum blob size of 2 GiB");
      }
      blob = Arrays.copyOf(blob, (int) newLength);
    }
    for (int i = 0, j = start + k.length - 1; i < k.length; i++, j--) {
      blob[j] = k[i];
    }
    if (n + 2 > offsets.length) {
      offsets = Arrays.copyOf(offsets, 2 * offsets.length);
      values = Arrays.copyOf(values, 2 * values.length);
    }
    values[n] = value;
    n++;
    offsets[n] = start + k.length;
  }

  /** Build an index of the given type. The builder must not be reused. */
  public KeyIndex build(Candidate type) {
    Sorted s = sortAndMerge();
    KeyIndex index;
    switch (type) {
    case SORTED_BLOB:
    case SORTED_BLOB_VIA_TREEMAP:
      index = new SortedByteBlobIndex(s.blob, s.offsets, s.packedValues());
      break;
    case HASHED_BLOB:
      index = new HashedByteBlobIndex(s.blob, s.offsets, s.packedValues(), 0.75f);
      break;
    case SORTED_STRINGS:
      index = SortedStringArrayIndex.build(s.keys(), s.values, s.maxValue);
      break;
    case HASHMAP:
      index = new HashMapIndex(s.keys(), s.values);
      break;
    case FASTUTIL:
      index = FastutilIndex.build(s.keys(), s.values, s.maxValue);
      break;
    default:
      throw new IllegalArgumentException("Cannot build " + type);
    }
    Checkpoint.mark("index built");
    Reference.reachabilityFence(s);
    return index;
  }

  /** Keys sorted by reversed UTF-8 bytes (unsigned), duplicates merged. */
  static final class Sorted {
    final byte[] blob;
    final int[] offsets;
    final int[] values;
    final int maxValue;

    Sorted(byte[] blob, int[] offsets, int[] values, int maxValue) {
      this.blob = blob;
      this.offsets = offsets;
      this.values = values;
      this.maxValue = maxValue;
    }

    int size() {
      return values.length;
    }

    PackedValues packedValues() {
      return PackedValues.of(values, values.length, maxValue);
    }

    String[] keys() {
      String[] keys = new String[size()];
      for (int i = 0; i < keys.length; i++) {
        keys[i] = decode(blob, offsets[i], offsets[i + 1]);
      }
      return keys;
    }
  }

  private Sorted sortAndMerge() {
    final byte[] b = blob;
    final int[] off = offsets;
    Checkpoint.mark("builder loaded");
    int[] perm = new int[n];
    for (int i = 0; i < n; i++) {
      perm[i] = i;
    }
    IntSorts.stableSort(perm,
        (x, y) -> Arrays.compareUnsigned(b, off[x], off[x + 1], b, off[y], off[y + 1]));

    // count distinct keys and their total length
    int m = 0;
    long total = 0;
    for (int i = 0; i < n; i++) {
      if (i == 0 || !equalKeys(perm[i - 1], perm[i])) {
        m++;
        total += off[perm[i] + 1] - off[perm[i]];
      }
    }

    byte[] sortedBlob = new byte[(int) total];
    int[] sortedOffsets = new int[m + 1];
    int[] sortedValues = new int[m];
    int maxValue = 0;
    int j = -1;
    int pos = 0;
    for (int i = 0; i < n; i++) {
      int e = perm[i];
      if (i == 0 || !equalKeys(perm[i - 1], e)) {
        j++;
        int len = off[e + 1] - off[e];
        System.arraycopy(b, off[e], sortedBlob, pos, len);
        sortedOffsets[j] = pos;
        pos += len;
        sortedValues[j] = values[e];
      } else {
        // stable sort: duplicates appear in insertion order
        sortedValues[j] = merge.applyAsInt(sortedValues[j], values[e]);
      }
    }
    sortedOffsets[m] = pos;
    for (int v : sortedValues) {
      maxValue = Math.max(maxValue, v);
    }
    Checkpoint.mark("builder sorted");
    // release the builder arrays
    blob = null;
    offsets = null;
    values = null;
    return new Sorted(sortedBlob, sortedOffsets, sortedValues, maxValue);
  }

  private boolean equalKeys(int x, int y) {
    return Arrays.equals(blob, offsets[x], offsets[x + 1], blob, offsets[y],
        offsets[y + 1]);
  }

  /**
   * Encode <code>s.substring(from)</code> as reversed UTF-8 bytes, without
   * creating the substring for (the usual) ASCII host names.
   */
  static byte[] reversedUtf8(String s, int from) {
    int end = s.length();
    byte[] out = new byte[end - from];
    for (int i = 0, j = end - 1; j >= from; i++, j--) {
      char c = s.charAt(j);
      if (c >= 0x80) {
        return reversedUtf8Slow(s, from);
      }
      out[i] = (byte) c;
    }
    return out;
  }

  private static byte[] reversedUtf8Slow(String s, int from) {
    byte[] k = s.substring(from).getBytes(StandardCharsets.UTF_8);
    for (int i = 0, j = k.length - 1; i < j; i++, j--) {
      byte t = k[i];
      k[i] = k[j];
      k[j] = t;
    }
    return k;
  }

  /** Decode reversed UTF-8 bytes <code>b[from, to)</code>. */
  static String decode(byte[] b, int from, int to) {
    byte[] k = new byte[to - from];
    for (int i = 0, j = to - 1; j >= from; i++, j--) {
      k[i] = b[j];
    }
    return new String(k, StandardCharsets.UTF_8);
  }

  /** HashMap&lt;String,Integer&gt;, sharing boxed values. */
  static final class HashMapIndex implements KeyIndex {
    private final HashMap<String, Integer> map;

    HashMapIndex(String[] keys, int[] values) {
      map = new HashMap<>((int) (keys.length / 0.75f) + 1);
      Map<Integer, Integer> boxes = new HashMap<>();
      for (int i = 0; i < keys.length; i++) {
        map.put(keys[i], boxes.computeIfAbsent(values[i], Integer::valueOf));
      }
    }

    @Override
    public int size() {
      return map.size();
    }

    @Override
    public int get(String key) {
      Integer v = map.get(key);
      return v == null ? NOT_FOUND : v;
    }
  }

  /** fastutil open hash map with byte, short or int values. */
  abstract static class FastutilIndex implements KeyIndex {

    static FastutilIndex build(String[] keys, int[] values, int maxValue) {
      if (maxValue < 0xFF) {
        return new ByteValues(keys, values);
      } else if (maxValue < 0xFFFF) {
        return new ShortValues(keys, values);
      }
      return new IntValues(keys, values);
    }

    static final class ByteValues extends FastutilIndex {
      private final Object2ByteOpenHashMap<String> map;

      ByteValues(String[] keys, int[] values) {
        map = new Object2ByteOpenHashMap<>(keys.length);
        map.defaultReturnValue((byte) 0xFF); // 0xFF reserved for "not found"
        for (int i = 0; i < keys.length; i++) {
          map.put(keys[i], (byte) values[i]);
        }
        map.trim();
      }

      @Override
      public int size() {
        return map.size();
      }

      @Override
      public int get(String key) {
        int v = map.getByte(key) & 0xFF;
        return v == 0xFF ? NOT_FOUND : v;
      }
    }

    static final class ShortValues extends FastutilIndex {
      private final Object2ShortOpenHashMap<String> map;

      ShortValues(String[] keys, int[] values) {
        map = new Object2ShortOpenHashMap<>(keys.length);
        map.defaultReturnValue((short) 0xFFFF);
        for (int i = 0; i < keys.length; i++) {
          map.put(keys[i], (short) values[i]);
        }
        map.trim();
      }

      @Override
      public int size() {
        return map.size();
      }

      @Override
      public int get(String key) {
        int v = map.getShort(key) & 0xFFFF;
        return v == 0xFFFF ? NOT_FOUND : v;
      }
    }

    static final class IntValues extends FastutilIndex {
      private final Object2IntOpenHashMap<String> map;

      IntValues(String[] keys, int[] values) {
        map = new Object2IntOpenHashMap<>(keys.length);
        map.defaultReturnValue(NOT_FOUND);
        for (int i = 0; i < keys.length; i++) {
          map.put(keys[i], values[i]);
        }
        map.trim();
      }

      @Override
      public int size() {
        return map.size();
      }

      @Override
      public int get(String key) {
        return map.getInt(key);
      }
    }
  }
}
