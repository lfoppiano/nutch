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
 * Immutable map from a host name, domain name or other string key to a
 * non-negative int value, usually an index into a dictionary of distinct rule
 * values. Implementations differ only in memory layout and lookup algorithm,
 * see {@link Candidate}.
 */
public interface KeyIndex {

  /** Returned by lookups if the key is not contained in the index. */
  int NOT_FOUND = -1;

  /** @return number of keys */
  int size();

  /**
   * @return value of the key or {@link #NOT_FOUND}
   */
  int get(String key);

  /**
   * Look up the suffix of <code>s</code> starting at <code>from</code>, i.e.
   * <code>s.substring(from)</code>. Implementations which do not hold
   * <code>String</code> objects may override this to avoid the substring
   * allocation.
   *
   * @return value of the key or {@link #NOT_FOUND}
   */
  default int get(String s, int from) {
    return get(from == 0 ? s : s.substring(from));
  }
}
