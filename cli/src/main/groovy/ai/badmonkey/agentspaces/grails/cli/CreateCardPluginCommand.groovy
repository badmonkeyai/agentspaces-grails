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
import java.util.regex.Pattern

/**
 * Generator command {@code create-card-plugin <name>} (GL-D-17).
 *
 * <p>Generates a standalone Grails 9 card plugin project with one sample card artefact,
 * its Spock spec, Gradle build files, plugin descriptor, and README documenting the
 * contributed card and its {@code grails.agentspaces.cards.<name>.*} settings.
 */
@CompileStatic
class CreateCardPluginCommand implements ApplicationCommand {

    private static final Pattern NAME_PATTERN = Pattern.compile('[a-z][a-z0-9-]*')
    private static final String DEFAULT_VERSION = '0.8.0'
    private static final String DEFAULT_GRAILS_VERSION = '9.0.0-M1'

    private ConfigurableApplicationContext applicationContext

    @Override
    String getName() {
        'create-card-plugin'
    }

    @Override
    String getDescription() {
        'Generates a standalone Grails 9 card plugin project with one card artefact, spec, and README.'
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
        Path baseDir = executionContext?.baseDir != null
                ? executionContext.baseDir.toPath()
                : Path.of(System.getProperty('user.dir'))
        List<String> args = executionContext?.commandLine?.remainingArgs ?: Collections.emptyList()
        if (args.isEmpty()) {
            System.err.println('Usage: create-card-plugin <name>')
            return false
        }
        generate(baseDir, args.get(0))
        true
    }

    static Path generate(Path parentDir, String pluginName) {
        if (pluginName == null || !NAME_PATTERN.matcher(pluginName.trim()).matches()) {
            throw new IllegalArgumentException("Invalid card plugin name '${pluginName}' (expected kebab-case [a-z][a-z0-9-]*)")
        }
        String name = pluginName.trim()
        Path projectDir = parentDir.resolve(name)
        if (Files.exists(projectDir)) {
            throw new IllegalStateException("Refusing to overwrite existing directory: ${projectDir}")
        }

        String camel = toPascalCase(name)
        String pkg = "cards.${name.replace('-', '.')}"
        String pkgPath = pkg.replace('.', '/')

        String settingsGradle = """pluginManagement {
    repositories {
        gradlePluginPortal()
        mavenCentral()
    }
}
rootProject.name = '${name}'
"""

        String buildGradle = """plugins {
    id 'groovy'
    id 'java-library'
    id 'org.apache.grails.gradle.grails-plugin' version '${DEFAULT_GRAILS_VERSION}'
}

group = 'com.example.cards'
version = '0.1.0-SNAPSHOT'

repositories {
    mavenLocal()
    mavenCentral()
}

dependencies {
    implementation platform('org.apache.grails:grails-bom:${DEFAULT_GRAILS_VERSION}')
    api 'ai.badmonkey.agentspaces:agentspaces-grails-cards:${DEFAULT_VERSION}'

    testImplementation 'org.spockframework:spock-core'
    testRuntimeOnly 'org.junit.platform:junit-platform-launcher'
}

tasks.withType(Test).configureEach {
    useJUnitPlatform()
}
"""

        String pluginGroovy = """package ${pkg}

import grails.plugins.Plugin

class ${camel}GrailsPlugin extends Plugin {
    def grailsVersion = '9.0.0-M1 > *'
    def title = '${camel} Card Plugin'
    def description = 'Grails 9 card plugin contributing ${name} cards to AgentSpaces.'
}
"""

        String cardGroovy = """package ${pkg}

import ai.badmonkey.agentspaces.connect.annotation.AssetQuery
import ai.badmonkey.agentspaces.connect.annotation.Limit
import ai.badmonkey.agentspaces.connect.annotation.Param
import ai.badmonkey.agentspaces.grails.cards.CardSettings

class ${camel}Card {

    static description = 'Example read-only card from ${name}'

    CardSettings settings

    @AssetQuery(name = '${name}', description = 'Queries ${name} entries')
    List<Map<String, String>> list(@Param(value = 'filter', required = false) String filter, @Limit int limit) {
        [[source: '${name}', filter: filter ?: 'all']]
    }
}
"""

        String specGroovy = """package ${pkg}

import spock.lang.Specification

class ${camel}CardSpec extends Specification {

    def '${camel}Card returns rows cleanly'() {
        given:
        def card = new ${camel}Card()

        when:
        def rows = card.list('west', 10)

        then:
        rows.size() == 1
        rows[0].filter == 'west'
    }
}
"""

        String readme = """# ${name}

Grails 9 AgentSpaces card plugin contributing `${camel}Card`.

## Contributed Cards

| Card | Logical Name | Kind |
|---|---|---|
| `${pkg}.${camel}Card` | `${name}` | AssetCard (read-only) |

## Settings (`grails.agentspaces.cards.${name}.*`)

```yaml
grails:
  agentspaces:
    cards:
      ${name}:
        enabled: true
        required: false
        start-timeout: 30s
```
"""

        write(projectDir.resolve('settings.gradle'), settingsGradle)
        write(projectDir.resolve('build.gradle'), buildGradle)
        write(projectDir.resolve("src/main/groovy/${pkgPath}/${camel}GrailsPlugin.groovy"), pluginGroovy)
        write(projectDir.resolve("grails-app/cards/${pkgPath}/${camel}Card.groovy"), cardGroovy)
        write(projectDir.resolve("src/test/groovy/${pkgPath}/${camel}CardSpec.groovy"), specGroovy)
        write(projectDir.resolve('README.md'), readme)
        projectDir
    }

    private static void write(Path path, String content) {
        Files.createDirectories(path.parent)
        Files.writeString(path, content, StandardCharsets.UTF_8)
    }

    private static String toPascalCase(String kebab) {
        kebab.split('-').collect { String part ->
            part.isEmpty() ? '' : Character.toUpperCase(part.charAt(0)).toString() + part.substring(1)
        }.join('')
    }
}
