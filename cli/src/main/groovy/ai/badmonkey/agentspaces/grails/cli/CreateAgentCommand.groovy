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

import groovy.transform.CompileStatic
import org.apache.grails.core.cli.ApplicationCommand
import org.apache.grails.core.cli.ExecutionContext
import org.springframework.context.ConfigurableApplicationContext

import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path

/**
 * Generator command {@code create-agent <Name>} (GL-A-06).
 *
 * <p>Generates {@code grails-app/agents/<pkg>/<Name>Agent.groovy} with a commented
 * {@code @SpaceTake} reaction and a matching Spock spec under {@code src/test/groovy}.
 */
@CompileStatic
class CreateAgentCommand implements ApplicationCommand {

    private ConfigurableApplicationContext applicationContext

    @Override
    String getName() {
        'create-agent'
    }

    @Override
    String getDescription() {
        'Generates a Grails AgentSpaces agent artefact (grails-app/agents/*Agent.groovy) and Spock spec.'
    }

    @Override
    ConfigurableApplicationContext getApplicationContext() {
        applicationContext
    }

    @Override
    void setApplicationContext(ConfigurableApplicationContext applicationContext) {
        this.applicationContext = applicationContext
    }

    @Override
    boolean handle(ExecutionContext executionContext) {
        Path appRoot = executionContext?.baseDir != null
                ? executionContext.baseDir.toPath()
                : Path.of(System.getProperty('user.dir'))
        List<String> args = executionContext?.commandLine?.remainingArgs ?: Collections.emptyList()
        if (args.isEmpty()) {
            System.err.println('Usage: create-agent <Name>')
            return false
        }
        generate(appRoot, args.get(0))
        true
    }

    static GeneratedAgent generate(Path appRoot, String rawName) {
        if (rawName == null || rawName.isBlank()) {
            throw new IllegalArgumentException('Agent name is required (e.g. orders.Fulfilment or Fulfilment)')
        }
        String trimmed = rawName.trim()
        int lastDot = trimmed.lastIndexOf('.')
        String pkg = lastDot > 0 ? trimmed.substring(0, lastDot) : 'agents'
        String baseName = lastDot > 0 ? trimmed.substring(lastDot + 1) : trimmed
        String className = baseName.endsWith('Agent') ? capitalize(baseName) : "${capitalize(baseName)}Agent"
        String kebabName = toKebabCase(className.substring(0, className.length() - 'Agent'.length()))

        String pkgPath = pkg.replace('.', '/')
        Path agentPath = appRoot.resolve("grails-app/agents/${pkgPath}/${className}.groovy")
        Path specPath = appRoot.resolve("src/test/groovy/${pkgPath}/${className}Spec.groovy")
        if (Files.exists(agentPath)) {
            throw new IllegalStateException("Refusing to overwrite existing agent artefact: ${agentPath}")
        }
        if (Files.exists(specPath)) {
            throw new IllegalStateException("Refusing to overwrite existing agent spec: ${specPath}")
        }

        String agentSrc = """package ${pkg}

import ai.badmonkey.agentspaces.agent.annotation.SpaceAgent
import ai.badmonkey.agentspaces.agent.annotation.SpaceTake

/**
 * AgentSpaces agent artefact (runs verb methods inside a GORM transaction by default).
 */
@SpaceAgent(name = '${kebabName}', description = 'Handles ${kebabName} work items')
class ${className} {

    // Autowired Grails services and SpaceAware (space('work') << entry) are available automatically.
    // @SpaceTake(space = 'work', lease = '30s', resultSpace = 'results')
    // ResultRecord handle(WorkRecord item) {
    //     new ResultRecord(item.id())
    // }
}
"""

        String specSrc = """package ${pkg}

import spock.lang.Specification

class ${className}Spec extends Specification {

    def '${className} can be instantiated cleanly'() {
        when:
        def agent = new ${className}()

        then:
        agent != null
    }
}
"""

        Files.createDirectories(agentPath.parent)
        Files.createDirectories(specPath.parent)
        Files.writeString(agentPath, agentSrc, StandardCharsets.UTF_8)
        Files.writeString(specPath, specSrc, StandardCharsets.UTF_8)
        new GeneratedAgent(agentPath, specPath)
    }

    private static String capitalize(String s) {
        s.isEmpty() ? s : Character.toUpperCase(s.charAt(0)).toString() + s.substring(1)
    }

    private static String toKebabCase(String s) {
        s.replaceAll(/([a-z0-9])([A-Z])/, '$1-$2').toLowerCase(Locale.ROOT)
    }

    @CompileStatic
    static final class GeneratedAgent {
        final Path agentFile
        final Path specFile

        GeneratedAgent(Path agentFile, Path specFile) {
            this.agentFile = agentFile
            this.specFile = specFile
        }
    }
}
