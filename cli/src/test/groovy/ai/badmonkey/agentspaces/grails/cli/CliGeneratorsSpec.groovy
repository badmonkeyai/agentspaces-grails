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
package ai.badmonkey.agentspaces.grails.cli

import spock.lang.Specification
import spock.lang.TempDir

import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path

/**
 * Verifies Phase 5 CLI generators: create-agent (GL-A-06), create-card --from-domain (GL-D-02, GL-D-16),
 * and create-card-plugin (GL-D-17).
 */
class CliGeneratorsSpec extends Specification {

    @TempDir
    Path tempDir

    def 'create-agent generates grails-app/agents/*Agent.groovy and Spock spec and refuses overwrite (GL-A-06)'() {
        when:
        def out = CreateAgentCommand.generate(tempDir, 'orders.Fulfilment')
        String agentText = Files.readString(out.agentFile, StandardCharsets.UTF_8)
        String specText = Files.readString(out.specFile, StandardCharsets.UTF_8)

        then:
        out.agentFile.toString().endsWith('grails-app/agents/orders/FulfilmentAgent.groovy')
        out.specFile.toString().endsWith('src/test/groovy/orders/FulfilmentAgentSpec.groovy')
        agentText.contains('@SpaceAgent')
        agentText.contains('@SpaceTake')
        specText.contains('class FulfilmentAgentSpec extends Specification')

        when: 'invoked again on same name'
        CreateAgentCommand.generate(tempDir, 'orders.Fulfilment')

        then:
        thrown(IllegalStateException)
    }

    def 'create-card --from-domain generates read-only AssetCard with simple property @Param filters and @Limit (GL-D-16)'() {
        given: 'a GORM domain class with simple properties and an association'
        Path domainFile = tempDir.resolve('grails-app/domain/inventory/StockItem.groovy')
        Files.createDirectories(domainFile.parent)
        Files.writeString(domainFile, '''package inventory

class StockItem {
    String sku
    String warehouse
    int qty
    BigDecimal unitCost
    Set<Object> history

    static constraints = {
        sku blank: false
    }
}
''', StandardCharsets.UTF_8)

        when:
        def out = CreateCardCommand.generateFromArgs(tempDir, ['Stock', '--from-domain', 'StockItem'])
        String cardText = Files.readString(out.cardFile, StandardCharsets.UTF_8)

        then: 'read-only @AssetQuery has simple property @Param filters, @Limit, and zero @AssetOperation'
        out.cardFile.toString().endsWith('grails-app/cards/inventory/StockCard.groovy')
        cardText.contains('@AssetQuery')
        cardText.contains("@Param(value = 'sku', required = false)")
        cardText.contains("@Param(value = 'warehouse', required = false)")
        cardText.contains("@Param(value = 'qty', required = false)")
        cardText.contains("@Param(value = 'unitCost', required = false)")
        cardText.contains('@Limit int limit')
        !cardText.contains('history')
        !cardText.contains('@AssetOperation')
    }

    def 'create-card-plugin generates a standalone Grails 9 card plugin with card, spec, and README (GL-D-17)'() {
        when:
        Path pluginDir = CreateCardPluginCommand.generate(tempDir, 'inventory-feed')

        then:
        Files.isRegularFile(pluginDir.resolve('build.gradle'))
        Files.isRegularFile(pluginDir.resolve('settings.gradle'))
        Files.isRegularFile(pluginDir.resolve('README.md'))
        Files.isRegularFile(pluginDir.resolve('grails-app/cards/cards/inventory/feed/InventoryFeedCard.groovy'))
        Files.isRegularFile(pluginDir.resolve('src/test/groovy/cards/inventory/feed/InventoryFeedCardSpec.groovy'))
        Files.isRegularFile(pluginDir.resolve('src/main/groovy/cards/inventory/feed/InventoryFeedGrailsPlugin.groovy'))

        and: 'README documents the card and its settings key'
        String readme = Files.readString(pluginDir.resolve('README.md'), StandardCharsets.UTF_8)
        readme.contains('InventoryFeedCard')
        readme.contains('grails.agentspaces.cards.inventory-feed')

        when: 'invoked again on same directory'
        CreateCardPluginCommand.generate(tempDir, 'inventory-feed')

        then:
        thrown(IllegalStateException)
    }

    def 'create-agentspaces-script emits seedless beacon form when application.yml configures a beacon (GL-S-08)'() {
        given:
        Path yml = tempDir.resolve('grails-app/conf/application.yml')
        Files.createDirectories(yml.parent)
        Files.writeString(yml, '''agentspaces:
  bootstrap:
    url: https://beacon.example.internal/.well-known/agentspaces-beacon.json
  groups:
    - name: orders
      join: aspace://zOrdersGroupId123
      founding: orders-v1
      spaces:
        - { name: shipments }
        - { name: labels }
''', StandardCharsets.UTF_8)

        when:
        Path script = CreateAgentspacesScriptCommand.generateFromArgs(tempDir, ['beacon-worker'])
        String text = Files.readString(script, StandardCharsets.UTF_8)

        then: 'beacon join is emitted with AGENTSPACES_BEACON_URL and no seed address'
        text.contains('AGENTSPACES_BEACON_URL')
        text.contains("join System.getenv('AGENTSPACES_JOIN') ?: 'aspace://zOrdersGroupId123'")
        !text.contains('AGENTSPACES_SEEDS')
        !text.contains('beacon.example.internal')
    }

    def 'create-agentspaces-script --jar scaffolds runnable Gradle application subproject (GL-S-11)'() {
        given:
        Path yml = tempDir.resolve('grails-app/conf/application.yml')
        Files.createDirectories(yml.parent)
        Files.writeString(yml, '''agentspaces:
  groups:
    - name: orders
      founding: orders-v1
      spaces:
        - { name: shipments }
        - { name: labels }
''', StandardCharsets.UTF_8)

        when:
        Path script = CreateAgentspacesScriptCommand.generateFromArgs(
                tempDir, ['label-printer', '--jar', '--records', 'com.example:orders-records:1.0.0'])
        Path jarDir = tempDir.resolve('satellites/label-printer')

        then:
        Files.isRegularFile(script)
        Files.isRegularFile(jarDir.resolve('settings.gradle'))
        Files.isRegularFile(jarDir.resolve('build.gradle'))
        Files.isRegularFile(jarDir.resolve('src/main/groovy/satellites/LabelPrinterMain.groovy'))
        Files.readString(jarDir.resolve('build.gradle'), StandardCharsets.UTF_8).contains("id 'application'")
        Files.readString(jarDir.resolve('build.gradle'), StandardCharsets.UTF_8).contains('com.example:orders-records:1.0.0')
    }

    static record GoodWireRecord(String orderId, String warehouse) {}
    static record BadWireRecord(String orderId, String apiToken, String userPassword) {}

    def 'create-agentspaces-records generates Java 21 subproject with WireRecordsTest credential guard (GL-S-12)'() {
        when:
        Path dir = CreateAgentspacesRecordsCommand.generate(tempDir, 'orders')

        then:
        Files.isRegularFile(dir.resolve('build.gradle'))
        Files.isRegularFile(dir.resolve('src/main/java/orders/records/WorkItem.java'))
        Files.isRegularFile(dir.resolve('src/main/java/orders/records/WorkResult.java'))
        Files.isRegularFile(dir.resolve('src/test/java/orders/records/WireRecordsTest.java'))
        Files.readString(dir.resolve('src/test/java/orders/records/WireRecordsTest.java'), StandardCharsets.UTF_8)
                .contains('noWireRecordCarriesCredentialNamedComponents')

        and: 'credential component check accepts clean records and flags secret-named components'
        CreateAgentspacesRecordsCommand.findCredentialComponents(GoodWireRecord).isEmpty()
        CreateAgentspacesRecordsCommand.findCredentialComponents(BadWireRecord).size() == 2

        when: 'invoked again on same directory'
        CreateAgentspacesRecordsCommand.generate(tempDir, 'orders')

        then:
        thrown(IllegalStateException)
    }
}
