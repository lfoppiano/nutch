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

/**
 * Array of non-negative int values stored with the smallest element width
 * (1, 2 or 4 bytes) that can hold the maximum value. Values are typically
 * indices into a dictionary of distinct rule values: two for the protocol
 * normalizer (http, https), a few hundred rule lists for urlfilter-fast.
 */
final class PackedValues {

  private final byte[] bytes;
  private final short[] shorts;
  private final int[] ints;

  private PackedValues(byte[] bytes, short[] shorts, int[] ints) {
    this.bytes = bytes;
    this.shorts = shorts;
    this.ints = ints;
  }

  /**
   * @param values
   *          values, only the first <code>n</code> are used, all must be
   *          non-negative
   * @param n
   *          number of values
   * @param maxValue
   *          maximum of all values
   */
  static PackedValues of(int[] values, int n, int maxValue) {
    if (maxValue <= 0xFF) {
      byte[] b = new byte[n];
      for (int i = 0; i < n; i++) {
        b[i] = (byte) values[i];
      }
      return new PackedValues(b, null, null);
    } else if (maxValue <= 0xFFFF) {
      short[] s = new short[n];
      for (int i = 0; i < n; i++) {
        s[i] = (short) values[i];
      }
      return new PackedValues(null, s, null);
    }
    int[] a = new int[n];
    System.arraycopy(values, 0, a, 0, n);
    return new PackedValues(null, null, a);
  }

  int get(int i) {
    if (bytes != null) {
      return bytes[i] & 0xFF;
    } else if (shorts != null) {
      return shorts[i] & 0xFFFF;
    }
    return ints[i];
  }

  /** @return width of one element in bytes */
  int width() {
    return bytes != null ? 1 : (shorts != null ? 2 : 4);
  }
}
