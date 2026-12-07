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

import java.util.function.Consumer;

/**
 * Marks the points during loading where the live heap reaches a local
 * maximum (e.g., all rules parsed into temporary structures, final structure
 * built while temporaries are still referenced). {@link HostRuleMapMemory}
 * installs a hook which forces a full GC and records the used heap, which
 * gives a deterministic measure of the peak live heap during loading. No-op
 * otherwise.
 */
final class Checkpoint {

  private static volatile Consumer<String> hook = null;

  private Checkpoint() {
  }

  static void setHook(Consumer<String> h) {
    hook = h;
  }

  static void mark(String phase) {
    Consumer<String> h = hook;
    if (h != null) {
      h.accept(phase);
    }
  }
}
