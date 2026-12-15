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
 * Verifies create-agentspaces-script output, overwrite refusal, and zero credential copying
 * (GL-S-03, GL-S-05, GL-Q-SEC-03).
 */
class CreateAgentspacesScriptCommandSpec extends Specification {

    @TempDir
    Path tempDir

    def 'generates satellite FleetScript from application.yml without copying seeds or secrets (GL-S-03, GL-S-05, GL-Q-SEC-03)'() {
        given:
        String secretSentinel = 'SENTINEL_CARRIER_SECRET_XYZ987'
        String seedSentinel = '10.99.88.77:7841'
        Path confDir = Files.createDirectories(tempDir.resolve('grails-app/conf'))
        Files.writeString(confDir.resolve('application.yml'), """
            agentspaces:
              keystore: /etc/secrets/${secretSentinel}.p12
              groups:
                - name: orders
                  founding: \${ORDERS_FOUNDING:orders-v1}
                  seeds: ${seedSentinel}
                  spaces:
                    - name: shipments
                    - name: labels
            printer:
              token: ${secretSentinel}
        """.stripIndent(), StandardCharsets.UTF_8)

        when:
        Path generated = CreateAgentspacesScriptCommand.generateFromArgs(
                tempDir,
                ['label-printer', '--records', 'com.example.orders:orders-records:1.0.0', '--env', 'PRINTER_API_TOKEN']
        )
        String text = Files.readString(generated, StandardCharsets.UTF_8)

        then:
        generated == tempDir.resolve('scripts/satellites/label-printer.groovy')
        text.contains("@Grab('ai.badmonkey.agentspaces:agentspaces-groovy:0.8.0')")
        text.contains("@Grab('com.example.orders:orders-records:1.0.0')")
        text.contains('FleetScript')
        text.contains("group('orders')")
        text.contains("founding System.getenv('AGENTSPACES_FOUNDING') ?: 'orders-v1'")
        text.contains("seeds System.getenv('AGENTSPACES_SEEDS')")
        text.contains("space('shipments'); space('labels')")
        text.contains("System.getenv('AGENTSPACES_PROFILE') ?: 'mtls'")
        text.contains('PRINTER_API_TOKEN')
        text.contains('System.exit(2)')
        !text.contains(secretSentinel)
        !text.contains(seedSentinel)

        when: 'invoked a second time for the same name'
        CreateAgentspacesScriptCommand.generateFromArgs(tempDir, ['label-printer'])

        then: 'refuses to overwrite existing file (GL-S-03)'
        IllegalStateException ex = thrown()
        ex.message.contains('Refusing to overwrite')
    }
}
