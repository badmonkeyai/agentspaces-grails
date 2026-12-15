/*
 * Copyright 2026 Bad Monkey, Inc.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package examples.cards

import ai.badmonkey.agentspaces.connect.annotation.AssetQuery
import ai.badmonkey.agentspaces.connect.annotation.Limit
import ai.badmonkey.agentspaces.grails.cards.CardSettings

import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path

/**
 * Reference table-profile AssetCard using only JDK and Groovy (GL-D-14).
 */
class TableProfileCard {

    static transactional = false
    static version = '1'
    static description = 'Column summary statistics for a configured CSV table'

    CardSettings settings

    @AssetQuery(name = 'table-profile', description = 'Per-column non-empty and distinct counts')
    List<Map<String, String>> profile(@Limit int limit) {
        String configuredPath = settings?.string('path')
        List<String> lines = (configuredPath != null && Files.isRegularFile(Path.of(configuredPath)))
                ? Files.readAllLines(Path.of(configuredPath), StandardCharsets.UTF_8)
                : ['sku,warehouse,qty', 'SKU-100,east,42', 'SKU-200,west,15', 'SKU-300,east,8']
        if (lines.size() < 2) {
            return Collections.emptyList()
        }
        String[] headers = lines.get(0).split(',')
        List<Map<String, String>> out = new ArrayList<>()
        int cap = limit > 0 ? Math.min(limit, headers.length) : headers.length
        for (int c = 0; c < cap; c++) {
            Set<String> distinct = new LinkedHashSet<>()
            int nonEmpty = 0
            for (int r = 1; r < lines.size(); r++) {
                String[] cols = lines.get(r).split(',', -1)
                if (c < cols.length && !cols[c].trim().isEmpty()) {
                    nonEmpty++
                    distinct.add(cols[c].trim())
                }
            }
            out.add([
                    column       : headers[c].trim(),
                    nonEmptyCount: String.valueOf(nonEmpty),
                    distinctCount: String.valueOf(distinct.size())
            ])
        }
        out
    }
}
