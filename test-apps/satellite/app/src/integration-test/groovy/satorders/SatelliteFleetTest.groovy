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
package satorders

import ai.badmonkey.agentspaces.grails.AgentspacesRunCommand
import ai.badmonkey.agentspaces.grails.AgentspacesSpaceCommand
import ai.badmonkey.agentspaces.grails.AgentspacesStatusCommand
import ai.badmonkey.agentspaces.grails.cli.CreateAgentspacesScriptCommand
import ai.badmonkey.agentspaces.grails.testing.FleetIntegration
import grails.testing.mixin.integration.Integration
import groovy.json.JsonSlurper
import orders.sat.records.Shipment
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.ConfigurableApplicationContext
import spock.lang.Specification
import spock.lang.TempDir

import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration

/**
 * Multi-process TCP acceptance suite for Phase 3 (SRAD §7.3 Acts 1 to 4):
 * - Act 1: generated satellite processes + agentspaces-run -> 10 orders -> 10 saved labels (GL-S-02..04, GL-Q-INT-01)
 * - Act 2: kill -9 mid-take lease-lapse recovery + 3s late arrival over TCP (GL-Q-REL-01, GL-Q-REL-06, GL-Q-REL-07)
 * - Act 3: missing env var exit 2 + graceful SIGTERM (GL-S-05, GL-S-10)
 * - Act 4: agentspaces-status --json + agentspaces-space + sentinel leak scan (GL-S-01, GL-S-06, GL-Q-SEC-02..03)
 */
@Integration
class SatelliteFleetTest extends Specification implements FleetIntegration {

    private static final String SENTINEL = 'CARRIER_SECRET_TOKEN_XYZ9911'

    @Autowired
    ConfigurableApplicationContext applicationContext

    @Autowired
    FulfilmentAgent fulfilmentAgent

    @TempDir
    Path tempWorkDir

    def cleanup() {
        closeFleetPeers()
    }

    private Path generateLabelPrinterScript() {
        Path appDir = Path.of(System.getProperty('user.dir')).toAbsolutePath().normalize()
        // Copy application.yml into tempWorkDir so create-agentspaces-script generates cleanly without touching repo tree
        Path confDir = Files.createDirectories(tempWorkDir.resolve('grails-app/conf'))
        Files.copy(appDir.resolve('grails-app/conf/application.yml'), confDir.resolve('application.yml'))

        Path generated = CreateAgentspacesScriptCommand.generateFromArgs(
                tempWorkDir,
                ['label-printer', '--records', 'orders.sat:records:0.8.0', '--env', 'PRINTER_API_TOKEN']
        )
        String base = Files.readString(generated, StandardCharsets.UTF_8)
        assert !base.contains(SENTINEL)

        // Wire the take clause into the generated FleetScript (preserving the generated header, env check, and fleet block)
        String withImports = "import orders.sat.records.*\n" + base
        String takeClause = '''
    String worker = System.getenv('SAT_WORKER_NAME') ?: 'label-printer'
    long holdMs = Long.parseLong(System.getenv('SAT_HOLD_MS') ?: '0')
    String takeLease = System.getenv('SAT_LEASE') ?: '5s'
    String token = System.getenv('PRINTER_API_TOKEN')
    assert token != null && !token.isBlank()
    take(Shipment, space: 'shipments', lease: takeLease, resultSpace: 'labels', resultLease: '10m', returns: Label) { Shipment s ->
        println "TAKEN:${s.shipmentId()} by ${worker}"
        System.out.flush()
        if (holdMs > 0) {
            Thread.sleep(holdMs)
        }
        new Label("lbl-${s.shipmentId()}", s.shipmentId(), s.orderId(), worker, System.currentTimeMillis())
    }
'''
        String finalScript = withImports.replace(
                "bind agent('label-printer', description: 'Satellite worker label-printer') {",
                "bind agent(System.getenv('SAT_WORKER_NAME') ?: 'label-printer', description: 'Prints labels for shipments') {\n" + takeClause
        )
        Files.writeString(generated, finalScript, StandardCharsets.UTF_8)
        generated
    }

    def 'Act 1 & Act 4: two child-JVM satellites label 10 orders via agentspaces-run, status/space report cleanly, zero credential leak'() {
        given: 'a generated label-printer satellite script and two child-JVM processes joined over TCP'
        Path script = generateLabelPrinterScript()
        def sat1 = satellite(applicationContext, script, [
                PRINTER_API_TOKEN: SENTINEL,
                SAT_WORKER_NAME  : 'label-printer-1',
                SAT_HOLD_MS      : '0'
        ])
        def sat2 = satellite(applicationContext, script, [
                PRINTER_API_TOKEN: SENTINEL,
                SAT_WORKER_NAME  : 'label-printer-2',
                SAT_HOLD_MS      : '0'
        ])

        when: '10 orders are written through agentspaces-run seed-orders.groovy'
        Path appRoot = Path.of(System.getProperty('user.dir')).toAbsolutePath().normalize()
        def runOut = new ByteArrayOutputStream()
        def runErr = new ByteArrayOutputStream()
        boolean ranOk = AgentspacesRunCommand.execute(
                applicationContext, appRoot, ['seed-orders.groovy', '10', 'act1'],
                new PrintStream(runOut), new PrintStream(runErr))

        then: 'agentspaces-run succeeded and returned 10'
        ranOk
        runOut.toString(StandardCharsets.UTF_8).trim() == '10'

        and: 'all 10 labels are printed by child-JVM satellites over TCP and saved by LabelAgent within 30s (GL-S-04)'
        awaitCondition(Duration.ofSeconds(30), '10 act1 LabelRecord rows saved') {
            LabelRecord.withNewSession {
                LabelRecord.countByOrderIdLike('act1-%') == 10
            }
        }

        when: 'Act 4: agentspaces-status --json and agentspaces-space are run (GL-S-01, GL-S-06, GL-Q-SEC-02)'
        def statusOut = new ByteArrayOutputStream()
        boolean statusOk = AgentspacesStatusCommand.execute(applicationContext, ['--json', '--timeout', '10s'], new PrintStream(statusOut))
        String statusJson = statusOut.toString(StandardCharsets.UTF_8)
        def parsedStatus = new JsonSlurper().parseText(statusJson)

        def spaceOut = new ByteArrayOutputStream()
        boolean spaceOk = AgentspacesSpaceCommand.execute(applicationContext, ['labels', '--limit', '5'], new PrintStream(spaceOut))
        String spaceText = spaceOut.toString(StandardCharsets.UTF_8)

        then: 'status reports joined peer, groups, cards, and spaces with zero sentinel leak (GL-Q-SEC-02, GL-Q-SEC-03)'
        statusOk
        parsedStatus.joined == true
        parsedStatus.groups[0].name == 'orders'
        parsedStatus.groups[0].cards.size() >= 2
        spaceOk
        !spaceText.contains('payload=')
        !statusJson.contains(SENTINEL)
        !spaceText.contains(SENTINEL)
        !sat1.output().contains(SENTINEL)
        !sat2.output().contains(SENTINEL)
    }

    def 'Act 2: kill -9 mid-take recovers after lease lapse without duplicates, and 3s late arrival converges over TCP (GL-Q-REL-01, GL-Q-REL-06)'() {
        given: 'a generated satellite script'
        Path script = generateLabelPrinterScript()

        when: 'sat-crash holds a shipment mid-take for 20s and is killed with kill -9'
        def satCrash = satellite(applicationContext, script, [
                PRINTER_API_TOKEN: SENTINEL,
                SAT_WORKER_NAME  : 'label-printer-crash',
                SAT_LEASE        : '3s',
                SAT_HOLD_MS      : '20000'
        ])
        // Give sat-crash a moment to join TCP, then write the shipment
        awaitCondition(Duration.ofSeconds(15), 'sat-crash joined and took shp-crash-1') {
            if (!satCrash.output().contains('TAKEN:shp-crash-1')) {
                if (fulfilmentAgent.space('shipments').readAll(ai.badmonkey.agentspaces.api.space.Template.of(Shipment), 100).every { it.shipmentId() != 'shp-crash-1' }
                        && !LabelRecord.withNewSession { LabelRecord.findByShipmentId('shp-crash-1') != null }) {
                    fulfilmentAgent.space('shipments') << new Shipment('shp-crash-1', 'ord-crash-1', 'express', System.currentTimeMillis())
                }
                return false
            }
            true
        }
        satCrash.killForcibly()

        and: 'sat-backup starts to take the reappearing shipment after the 3s lease lapses'
        def satBackup = satellite(applicationContext, script, [
                PRINTER_API_TOKEN: SENTINEL,
                SAT_WORKER_NAME  : 'label-printer-backup',
                SAT_HOLD_MS      : '0'
        ])

        then: 'sat-backup labels shp-crash-1 once after lease lapse and LabelRecord holds it once (GL-Q-REL-01)'
        awaitCondition(Duration.ofSeconds(25), 'LabelRecord for shp-crash-1 saved by backup') {
            LabelRecord.withNewSession {
                def rows = LabelRecord.findAllByShipmentId('shp-crash-1')
                rows.size() == 1 && rows[0].printerWorker == 'label-printer-backup'
            }
        }
        satBackup.stopGracefully()

        when: 'a satellite delays 3s before answering over TCP (GL-Q-REL-06 late arrival)'
        def satSlow = satellite(applicationContext, script, [
                PRINTER_API_TOKEN: SENTINEL,
                SAT_WORKER_NAME  : 'label-printer-slow',
                SAT_LEASE        : '15s',
                SAT_HOLD_MS      : '3000'
        ])
        fulfilmentAgent.space('shipments') << new Shipment('shp-late-1', 'ord-late-1', 'standard', System.currentTimeMillis())

        then: 'wall-clock wait converges cleanly without wedging'
        awaitCondition(Duration.ofSeconds(25), 'LabelRecord for shp-late-1 saved after 3s delay') {
            LabelRecord.withNewSession {
                LabelRecord.findByShipmentId('shp-late-1')?.printerWorker == 'label-printer-slow'
            }
        }
        !satSlow.output().contains(SENTINEL)
    }

    def 'Act 3: generated satellite exits with code 2 naming missing env var, and SIGTERM stops cleanly (GL-S-05, GL-S-10)'() {
        given:
        Path script = generateLabelPrinterScript()

        when: 'launched without AGENTSPACES_SEEDS'
        def missingEnvProc = launchSatelliteScript(script, [PRINTER_API_TOKEN: SENTINEL])
        int exitCode = missingEnvProc.waitForExit(Duration.ofSeconds(15))

        then: 'prints missing variable name and exits 2 (GL-S-05)'
        exitCode == 2
        missingEnvProc.output().contains('AGENTSPACES_SEEDS')
        !missingEnvProc.output().contains(SENTINEL)

        when: 'launched normally and stopped with SIGTERM (GL-S-10)'
        def satTerm = satellite(applicationContext, script, [
                PRINTER_API_TOKEN: SENTINEL,
                SAT_WORKER_NAME  : 'label-printer-term',
                SAT_HOLD_MS      : '0'
        ])
        Thread.sleep(1500L)
        satTerm.stopGracefully(Duration.ofSeconds(5))

        then:
        !satTerm.isAlive()
    }

    def 'Act 3b: primary-down durability — satellite labels 5 shipments while Grails primary is stopped, restored on restart (GL-Q-REL-02)'() {
        given: 'an external Java peer and a child-JVM satellite connected to the group'
        Path script = generateLabelPrinterScript()
        def bridgePeer = startSecondPeer(applicationContext, 'orders')
        def satOffline = satellite(applicationContext, script, [
                PRINTER_API_TOKEN: SENTINEL,
                SAT_WORKER_NAME  : 'label-printer-offline',
                SAT_HOLD_MS      : '0'
        ])

        and: 'a headless Grails primary agent binding is paused (unbound via AgentDrain) while shipments arrive'
        def drain = applicationContext.getBean(ai.badmonkey.agentspaces.grails.AgentDrain)
        def spaces = applicationContext.getBean(ai.badmonkey.agentspaces.agent.AgentSpaces)
        def labelAgent = applicationContext.getBean(LabelAgent)
        drain.stop() // unbinds Grails agents, simulating Grails primary offline

        when: '5 shipments are written by an external Java peer while the Grails primary is down'
        def gBridge = bridgePeer.spaces().group('orders')
        (1..5).each { int i ->
            gBridge.space('shipments').write(
                    new Shipment("shp-down-${i}", "ord-down-${i}", 'express', System.currentTimeMillis()),
                    ai.badmonkey.agentspaces.api.space.Lease.of(Duration.ofMinutes(5)))
        }

        and: 'the running satellite labels all 5 into the labels space while Grails agents are down'
        awaitCondition(Duration.ofSeconds(20), 'satellite wrote 5 labels while primary was down') {
            gBridge.space('labels')
                    .readAll(ai.badmonkey.agentspaces.api.space.Template.of(orders.sat.records.Label), 200)
                    .count { it.orderId().startsWith('ord-down-') } == 5
        }
        assert LabelRecord.withNewSession { LabelRecord.countByOrderIdLike('ord-down-%') == 0 }

        and: 'the Grails primary resumes and rebinds LabelAgent and FulfilmentAgent'
        drain.start()
        drain.track(spaces.bind(labelAgent))
        drain.track(spaces.bind(fulfilmentAgent))

        then: 'all 5 labels produced while primary was down are persisted in Hibernate 7 within 30s (GL-Q-REL-02)'
        awaitCondition(Duration.ofSeconds(30), '5 ord-down LabelRecord rows saved after primary restart') {
            LabelRecord.withNewSession {
                LabelRecord.countByOrderIdLike('ord-down-%') == 5
            }
        }

        cleanup:
        satOffline?.stopGracefully(Duration.ofSeconds(5))
    }

    def 'PolyglotPeerTest: Python peer takes Shipment from Grails and writes Label saved by Grails LabelAgent (GL-Q-INT-03)'() {
        given: 'monorepo agentspaces-python venv is available'
        Path repoRoot = Path.of(System.getProperty('user.dir')).toAbsolutePath().normalize().parent.parent.parent.parent
        Path pyDir = repoRoot.resolve('agentspaces-python')
        Path pyBin = pyDir.resolve('.venv/bin/python')
        org.junit.jupiter.api.Assumptions.assumeTrue(Files.isExecutable(pyBin), "Skipping Python interop: ${pyBin} not present")

        String seed = seedAddressOf(applicationContext)
        String[] hostPort = seed.split(':')
        String host = hostPort[0]
        int port = Integer.parseInt(hostPort[1])

        String pyScript = """
import sys, time
from dataclasses import dataclass
sys.path.insert(0, "${pyDir.toString().replace('\\', '\\\\')}")
from agentspaces.identity import Identity, group_id_from_founding
from agentspaces.peer import Peer
from agentspaces.space import Space, Template, entry, eq

@entry("orders.sat.records.Shipment#v1")
@dataclass
class Shipment:
    shipmentId: str
    orderId: str
    carrier: str
    createdAtMs: int

@entry("orders.sat.records.Label#v1")
@dataclass
class Label:
    labelId: str
    shipmentId: str
    orderId: str
    printerWorker: str
    printedAtMs: int

peer = Peer(Identity.generate(), group_id_from_founding(b"orders-sat-v1"))
peer.connect("${host}", ${port})
try:
    shipments = Space(peer, "shipments")
    labels = Space(peer, "labels")
    taken = shipments.take(Template(Shipment, where={"shipmentId": eq("shp-py-1")}), lease="30s", timeout="15s")
    assert taken is not None, "Python peer did not receive shp-py-1"
    s = taken.value
    lbl = Label("lbl-py-1", s.shipmentId, s.orderId, "python-worker", int(time.time() * 1000))
    labels.write(lbl, lease="5m")
    shipments.complete(taken)
    time.sleep(1.0)
    print("PYTHON_POLYGLOT_OK:" + lbl.labelId)
finally:
    peer.close()
"""

        when: 'Python peer connects over TCP and Grails writes a Shipment'
        Process proc = new ProcessBuilder(pyBin.toString(), '-u', '-c', pyScript)
                .redirectErrorStream(true)
                .start()
        Thread.sleep(800L)
        fulfilmentAgent.space('shipments') << new Shipment('shp-py-1', 'ord-py-1', 'polyglot', System.currentTimeMillis())

        boolean finished = proc.waitFor(30, java.util.concurrent.TimeUnit.SECONDS)
        String pyOut = new String(proc.inputStream.readAllBytes(), StandardCharsets.UTF_8)
        if (!finished) {
            proc.destroyForcibly()
        }

        then: 'Python peer processed the Shipment and Grails LabelAgent saved the Python-written Label'
        assert finished : "Python peer timed out:\n${pyOut}"
        assert proc.exitValue() == 0 : "Python peer exited ${proc.exitValue()}:\n${pyOut}"
        pyOut.contains('PYTHON_POLYGLOT_OK:lbl-py-1')
        awaitCondition(Duration.ofSeconds(20), 'Grails saved LabelRecord produced by Python peer') {
            LabelRecord.withNewSession {
                LabelRecord.findByShipmentId('shp-py-1')?.printerWorker == 'python-worker'
            }
        }
    }
}
