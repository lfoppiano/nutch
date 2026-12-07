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
 * All keys as reversed UTF-8 bytes, sorted in unsigned byte order and
 * concatenated into a single <code>byte[]</code>, plus an <code>int[]</code> of
 * offsets and packed values. Looked up by unsigned binary search over the
 * blob. Corresponds to the prototype <code>SortedBinaryHostProtocolTable</code>.
 */
final class SortedByteBlobIndex implements KeyIndex {

  private final byte[] blob;
  // key i occupies blob[offsets[i], offsets[i + 1])
  private final int[] offsets;
  private final PackedValues values;
  private final int n;

  SortedByteBlobIndex(byte[] blob, int[] offsets, PackedValues values) {
    this.blob = blob;
    this.offsets = offsets;
    this.values = values;
    this.n = offsets.length - 1;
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
    int lo = 0;
    int hi = n - 1;
    while (lo <= hi) {
      int mid = (lo + hi) >>> 1;
      int cmp = Arrays.compareUnsigned(blob, offsets[mid], offsets[mid + 1], q,
          0, q.length);
      if (cmp < 0) {
        lo = mid + 1;
      } else if (cmp > 0) {
        hi = mid - 1;
      } else {
        return values.get(mid);
      }
    }
    return NOT_FOUND;
  }
}
