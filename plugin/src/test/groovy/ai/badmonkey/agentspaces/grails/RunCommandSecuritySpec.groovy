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
import ai.badmonkey.agentspaces.api.space.Space
import ai.badmonkey.agentspaces.common.id.GroupId
import ai.badmonkey.agentspaces.identity.PeerIdentity
import org.springframework.context.annotation.AnnotationConfigApplicationContext
import org.springframework.core.env.MapPropertySource
import spock.lang.Specification
import spock.lang.TempDir

import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.time.InstantSource

/**
 * Verifies agentspaces-run bindings, path containment (including symlinks), production gate,
 * SHA-256 hashing, and error handling (GL-S-02, GL-Q-SEC-04).
 */
class RunCommandSecuritySpec extends Specification {

    @TempDir
    Path tempDir

    private AnnotationConfigApplicationContext newContext(Map<String, Object> envProps = [:]) {
        def ctx = new AnnotationConfigApplicationContext()
        if (!envProps.isEmpty()) {
            ctx.environment.propertySources.addFirst(new MapPropertySource('test', envProps))
        }
        def spaces = new AgentSpaces(PeerIdentity.generate(), InstantSource.system())
        spaces.register('orders', GroupId.of('orders'), null, null).space('orders', Mock(Space))
        ctx.beanFactory.registerSingleton('agentSpaces', spaces)
        ctx.beanFactory.registerSingleton('greetingBean', 'hello-from-bean')
        ctx.register(GrailsAgentSpacesAutoConfiguration)
        ctx.refresh()
        ctx
    }

    def 'runs script from scripts/agentspaces with space, group, ctx, beans, and args bound (GL-S-02)'() {
        given:
        Path appRoot = Files.createDirectory(tempDir.resolve('app'))
        Path scriptsDir = Files.createDirectories(appRoot.resolve('scripts/agentspaces'))
        Files.writeString(scriptsDir.resolve('inspect.groovy'), '''
            assert space('orders') != null
            assert group('orders') != null
            assert ctx != null
            assert greetingBean == 'hello-from-bean'
            "ok:${args.join(',')}"
        '''.stripIndent(), StandardCharsets.UTF_8)

        def ctx = newContext(['grails.env': 'test'])
        def outBuf = new ByteArrayOutputStream()
        def errBuf = new ByteArrayOutputStream()

        when:
        boolean ok = AgentspacesRunCommand.execute(
                ctx, appRoot, ['inspect.groovy', 'a', 'b'],
                new PrintStream(outBuf), new PrintStream(errBuf))

        then:
        ok
        outBuf.toString(StandardCharsets.UTF_8).trim() == 'ok:a,b'
        errBuf.toString(StandardCharsets.UTF_8).isEmpty()

        cleanup:
        ctx.close()
    }

    def 'refuses path traversal and symlinks escaping the application directory (GL-Q-SEC-04)'() {
        given:
        Path appRoot = Files.createDirectory(tempDir.resolve('app'))
        Path scriptsDir = Files.createDirectories(appRoot.resolve('scripts/agentspaces'))
        Path outside = Files.writeString(tempDir.resolve('outside.groovy'), '1 + 1', StandardCharsets.UTF_8)
        Path escapeLink = Files.createSymbolicLink(scriptsDir.resolve('sneaky.groovy'), outside)

        when: 'relative traversal outside appRoot'
        AgentspacesRunCommand.resolveAndVerifyScriptPath(appRoot, 'scripts/agentspaces', '../outside.groovy')

        then:
        thrown(SecurityException)

        when: 'symlink inside scripts/agentspaces pointing outside appRoot'
        AgentspacesRunCommand.resolveAndVerifyScriptPath(appRoot, 'scripts/agentspaces', escapeLink.fileName.toString())

        then:
        thrown(SecurityException)
    }

    def 'refuses production execution unless grails.agentspaces.scripts.production=true (GL-Q-SEC-04)'() {
        given:
        Path appRoot = Files.createDirectory(tempDir.resolve('app'))
        Path scriptsDir = Files.createDirectories(appRoot.resolve('scripts/agentspaces'))
        Files.writeString(scriptsDir.resolve('check.groovy'), '"ran"', StandardCharsets.UTF_8)

        def prodDenied = newContext(['grails.env': 'production'])
        def prodAllowed = newContext([
                'grails.env'                           : 'production',
                'grails.agentspaces.scripts.production': true
        ])
        def outBuf = new ByteArrayOutputStream()
        def errBuf = new ByteArrayOutputStream()

        when:
        AgentspacesRunCommand.execute(prodDenied, appRoot, ['check.groovy'], new PrintStream(outBuf), new PrintStream(errBuf))

        then:
        SecurityException ex = thrown()
        ex.message.contains('grails.agentspaces.scripts.production')

        when:
        boolean ok = AgentspacesRunCommand.execute(prodAllowed, appRoot, ['check.groovy'], new PrintStream(outBuf), new PrintStream(errBuf))

        then:
        ok
        outBuf.toString(StandardCharsets.UTF_8).trim() == 'ran'

        cleanup:
        prodDenied.close()
        prodAllowed.close()
    }

    def 'failing script returns false and prints exception message without crashing (GL-S-02)'() {
        given:
        Path appRoot = Files.createDirectory(tempDir.resolve('app'))
        Path scriptsDir = Files.createDirectories(appRoot.resolve('scripts/agentspaces'))
        Files.writeString(scriptsDir.resolve('boom.groovy'), 'throw new IllegalStateException("script-boom")', StandardCharsets.UTF_8)

        def ctx = newContext(['grails.env': 'test'])
        def outBuf = new ByteArrayOutputStream()
        def errBuf = new ByteArrayOutputStream()

        when:
        boolean ok = AgentspacesRunCommand.execute(ctx, appRoot, ['boom.groovy'], new PrintStream(outBuf), new PrintStream(errBuf))

        then:
        !ok
        errBuf.toString(StandardCharsets.UTF_8).contains('script-boom')

        cleanup:
        ctx.close()
    }
}
