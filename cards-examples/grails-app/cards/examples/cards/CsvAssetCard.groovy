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
import ai.badmonkey.agentspaces.connect.annotation.Param
import ai.badmonkey.agentspaces.grails.cards.CardSettings

import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path

/**
 * Reference CSV file AssetCard using only JDK and Groovy (GL-D-14).
 */
class CsvAssetCard {

    static transactional = false
    static version = '1'
    static description = 'Reads rows from a configured CSV file (JDK + Groovy only)'

    CardSettings settings

    @AssetQuery(name = 'csv-rows', description = 'Rows from the configured CSV dataset')
    List<Map<String, String>> rows(@Param(value = 'filter', required = false) String filter, @Limit int limit) {
        List<String> lines = readLines()
        if (lines.size() < 2) {
            return Collections.emptyList()
        }
        String[] headers = lines.get(0).split(',')
        List<Map<String, String>> out = new ArrayList<>()
        int cap = limit > 0 ? limit : 100
        for (int i = 1; i < lines.size() && out.size() < cap; i++) {
            String line = lines.get(i).trim()
            if (line.isEmpty()) continue
            if (filter != null && !filter.isBlank() && !line.contains(filter)) continue
            String[] cols = line.split(',', -1)
            Map<String, String> row = new LinkedHashMap<>()
            for (int c = 0; c < headers.length; c++) {
                row.put(headers[c].trim(), c < cols.length ? cols[c].trim() : '')
            }
            out.add(row)
        }
        out
    }

    private List<String> readLines() {
        String configuredPath = settings?.string('path')
        if (configuredPath != null && !configuredPath.isBlank()) {
            Path p = Path.of(configuredPath)
            if (Files.isRegularFile(p)) {
                return Files.readAllLines(p, StandardCharsets.UTF_8)
            }
        }
        ['sku,warehouse,qty', 'SKU-100,east,42', 'SKU-200,west,15', 'SKU-300,east,8']
    }
}
