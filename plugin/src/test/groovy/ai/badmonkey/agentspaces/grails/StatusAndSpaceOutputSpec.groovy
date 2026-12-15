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
package ai.badmonkey.agentspaces.grails

import ai.badmonkey.agentspaces.agent.AgentSpaces
import ai.badmonkey.agentspaces.api.entry.EntryId
import ai.badmonkey.agentspaces.api.entry.LeaseInfo
import ai.badmonkey.agentspaces.api.entry.LeaseKind
import ai.badmonkey.agentspaces.api.space.Space
import ai.badmonkey.agentspaces.api.space.Template
import ai.badmonkey.agentspaces.common.hlc.HlcTimestamp
import ai.badmonkey.agentspaces.common.id.AgentId
import ai.badmonkey.agentspaces.common.id.GroupId
import ai.badmonkey.agentspaces.identity.PeerIdentity
import groovy.json.JsonSlurper
import org.apache.grails.core.cli.ApplicationContextCommandRegistry
import org.springframework.context.annotation.AnnotationConfigApplicationContext
import org.springframework.core.env.MapPropertySource
import spock.lang.Specification

import java.nio.charset.StandardCharsets
import java.time.InstantSource

/**
 * Verifies agentspaces-status (text + --json + --timeout + no secret/payload leak) and
 * agentspaces-space (newest first, --limit, --payload capped at 2,000 chars)
 * (GL-S-01, GL-S-06, GL-Q-SEC-02, GL-Q-REL-07).
 */
class StatusAndSpaceOutputSpec extends Specification {

    def 'ApplicationContextCommandRegistry discovers all four agentspaces commands'() {
        expect:
        ApplicationContextCommandRegistry.instance.findCommand('agentspaces-work') instanceof AgentspacesWorkCommand
        ApplicationContextCommandRegistry.instance.findCommand('agentspaces-status') instanceof AgentspacesStatusCommand
        ApplicationContextCommandRegistry.instance.findCommand('agentspaces-space') instanceof AgentspacesSpaceCommand
        ApplicationContextCommandRegistry.instance.findCommand('agentspaces-run') instanceof AgentspacesRunCommand
    }

    def 'agentspaces-status --json prints structured status with zero payloads and zero secrets (GL-S-01, GL-Q-SEC-02)'() {
        given:
        String sentinel = 'SUPER_SECRET_SENTINEL_998877'
        AgentId writer = PeerIdentity.generate().agentIdentity('order-writer').id()
        Space.Entry<Object> e1 = mockEntry('payload-' + sentinel, writer, 1000L)
        Space space = Mock(Space) {
            readAllEntries(_ as Template, _ as Integer) >> [e1]
        }

        def ctx = new AnnotationConfigApplicationContext()
        ctx.environment.propertySources.addFirst(new MapPropertySource('test', [
                'agentspaces.security.profile': 'dev-local',
                'my.secret.token'             : sentinel
        ]))
        def spaces = new AgentSpaces(PeerIdentity.generate(), InstantSource.system())
        spaces.register('orders', GroupId.of('orders'), null, null).space('orders', space)
        ctx.beanFactory.registerSingleton('agentSpaces', spaces)
        ctx.refresh()

        def outBuf = new ByteArrayOutputStream()

        when:
        boolean ok = AgentspacesStatusCommand.execute(ctx, ['--json', '--timeout', '2s'], new PrintStream(outBuf))
        String jsonText = outBuf.toString(StandardCharsets.UTF_8)
        def parsed = new JsonSlurper().parseText(jsonText)

        then:
        ok
        parsed.joined == true
        parsed.profile == 'dev-local'
        parsed.groups.size() == 1
        parsed.groups[0].name == 'orders'
        parsed.groups[0].spaces[0].name == 'orders'
        parsed.groups[0].spaces[0].waiting == 1
        !jsonText.contains(sentinel)

        cleanup:
        ctx.close()
    }

    def 'agentspaces-status exits false within wall-clock --timeout when unjoined (GL-Q-REL-07)'() {
        given:
        def ctx = new AnnotationConfigApplicationContext()
        def emptySpaces = new AgentSpaces(PeerIdentity.generate(), InstantSource.system())
        ctx.beanFactory.registerSingleton('agentSpaces', emptySpaces)
        ctx.refresh()
        def outBuf = new ByteArrayOutputStream()

        when:
        long startMs = System.currentTimeMillis()
        boolean ok = AgentspacesStatusCommand.execute(ctx, ['--timeout', '200ms'], new PrintStream(outBuf))
        long elapsedMs = System.currentTimeMillis() - startMs

        then:
        !ok
        elapsedMs < 3000L

        cleanup:
        ctx.close()
    }

    def 'agentspaces-space orders newest-first, hides payloads by default, and caps --payload at 2000 chars (GL-S-06, GL-Q-SEC-02)'() {
        given:
        AgentId writer = PeerIdentity.generate().agentIdentity('w').id()
        String hugePayload = 'X' * 2500
        Space.Entry<Object> older = mockEntry('OLDER_PAYLOAD_SECRET', writer, 1000L)
        Space.Entry<Object> newer = mockEntry(hugePayload, writer, 5000L)
        Space space = Mock(Space) {
            readAllEntries(_ as Template, _ as Integer) >> [older, newer]
        }

        def ctx = new AnnotationConfigApplicationContext()
        def spaces = new AgentSpaces(PeerIdentity.generate(), InstantSource.system())
        spaces.register('orders', GroupId.of('orders'), null, null).space('labels', space)
        ctx.beanFactory.registerSingleton('agentSpaces', spaces)
        ctx.refresh()

        when: 'default invocation without --payload'
        def noPayloadOut = new ByteArrayOutputStream()
        boolean ok1 = AgentspacesSpaceCommand.execute(ctx, ['labels', '--limit', '1'], new PrintStream(noPayloadOut))
        String text1 = noPayloadOut.toString(StandardCharsets.UTF_8)

        then:
        ok1
        text1.contains('(1 entries)')
        !text1.contains('OLDER_PAYLOAD_SECRET')
        !text1.contains('payload=')

        when: 'invocation with --payload'
        def payloadOut = new ByteArrayOutputStream()
        boolean ok2 = AgentspacesSpaceCommand.execute(ctx, ['labels', '--limit', '1', '--payload'], new PrintStream(payloadOut))
        String text2 = payloadOut.toString(StandardCharsets.UTF_8)

        then:
        ok2
        text2.contains('payload=')
        text2.contains('...(truncated)')
        !text2.contains('X' * 2100)

        cleanup:
        ctx.close()
    }

    private static Space.Entry<Object> mockEntry(Object value, AgentId writer, long physicalMs) {
        EntryId id = EntryId.newId()
        LeaseInfo lease = new LeaseInfo(writer, System.currentTimeMillis() + 60_000L, LeaseKind.WRITE)
        HlcTimestamp ts = new HlcTimestamp(physicalMs, 0, 'node-1')
        new Space.Entry<Object>() {
            @Override Object value() { value }
            @Override EntryId entryId() { id }
            @Override AgentId issuer() { writer }
            @Override Space.Attestation attestation() { Space.Attestation.PEER_ASSERTED }
            @Override Map<String, String> tags() { [env: 'test'] }
            @Override LeaseInfo lease() { lease }
            @Override HlcTimestamp issued() { ts }
        }
    }
}
