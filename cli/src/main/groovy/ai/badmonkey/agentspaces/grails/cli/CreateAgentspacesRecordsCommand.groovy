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

import java.lang.reflect.RecordComponent
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.util.regex.Pattern

/**
 * Generator command {@code create-agentspaces-records <name>} (GL-S-12, §3.10).
 *
 * <p>Generates a pure Java 21 records subproject ({@code <name>-records}) shared by a Grails
 * application and its satellites, complete with a {@code WireRecordsTest} that refuses any
 * credential-named record component.
 */
@CompileStatic
class CreateAgentspacesRecordsCommand implements ApplicationCommand {

    private static final Pattern NAME_PATTERN = Pattern.compile('[a-z][a-z0-9-]*')

    static final Set<String> FORBIDDEN_CREDENTIAL_TOKENS = Set.of(
            'password', 'passwd', 'secret', 'token', 'apikey', 'api_key',
            'credential', 'privatekey', 'private_key', 'authorization',
            'cookie', 'session', 'bearer'
    )

    private ConfigurableApplicationContext applicationContext

    @Override
    String getName() {
        'create-agentspaces-records'
    }

    @Override
    String getDescription() {
        'Generates a shared Java 21 records subproject (<name>-records) with a WireRecordsTest credential guard.'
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
            System.err.println('Usage: create-agentspaces-records <name>')
            return false
        }
        generate(appRoot, args.get(0))
        true
    }

    /**
     * Checks whether any component of a Java record class carries a credential-like name (§3.10).
     */
    static List<String> findCredentialComponents(Class<?> recordClass) {
        if (recordClass == null || !recordClass.isRecord()) {
            return Collections.emptyList()
        }
        List<String> violations = new ArrayList<>()
        for (RecordComponent rc : recordClass.getRecordComponents()) {
            String lower = rc.name.toLowerCase(Locale.ROOT)
            for (String forbidden : FORBIDDEN_CREDENTIAL_TOKENS) {
                if (lower.contains(forbidden)) {
                    violations.add("${recordClass.simpleName}.${rc.name} (matched '${forbidden}')".toString())
                    break
                }
            }
        }
        violations
    }

    static Path generate(Path parentDir, String rawName) {
        if (rawName == null || !NAME_PATTERN.matcher(rawName.trim()).matches()) {
            throw new IllegalArgumentException("Invalid records subproject name '${rawName}' (expected kebab-case [a-z][a-z0-9-]*)")
        }
        String name = rawName.trim()
        String dirName = name.endsWith('-records') ? name : "${name}-records"
        String stem = name.endsWith('-records') ? name.substring(0, name.length() - '-records'.length()) : name
        Path projectDir = parentDir.resolve(dirName)
        if (Files.exists(projectDir)) {
            throw new IllegalStateException("Refusing to overwrite existing records subproject: ${projectDir}")
        }

        String pkg = "${stem.replace('-', '.')}.records"
        String pkgPath = pkg.replace('.', '/')

        String buildGradle = """plugins {
    id 'java-library'
}

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(21)
    }
}

repositories {
    mavenCentral()
}

dependencies {
    testImplementation 'org.junit.jupiter:junit-jupiter:5.11.4'
    testRuntimeOnly 'org.junit.platform:junit-platform-launcher'
}

tasks.withType(Test).configureEach {
    useJUnitPlatform()
}
"""

        String workItemJava = """package ${pkg};

/**
 * Shared wire record exchanged between the Grails application and its satellites.
 */
public record WorkItem(String itemId, String kind, String reference) {
}
"""

        String workResultJava = """package ${pkg};

/**
 * Shared result record written back by satellite workers.
 */
public record WorkResult(String itemId, String status) {
}
"""

        String wireRecordsTestJava = """package ${pkg};

import org.junit.jupiter.api.Test;

import java.lang.reflect.RecordComponent;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Verifies no shared wire record declares a credential-named component (§3.10, GL-S-12).
 */
class WireRecordsTest {

    private static final Set<String> FORBIDDEN = Set.of(
            "password", "passwd", "secret", "token", "apikey", "api_key",
            "credential", "privatekey", "private_key", "authorization",
            "cookie", "session", "bearer"
    );

    @Test
    void noWireRecordCarriesCredentialNamedComponents() {
        List<Class<?>> records = List.of(WorkItem.class, WorkResult.class);
        for (Class<?> rec : records) {
            assertTrue(rec.isRecord(), rec.getName() + " must be a Java record");
            for (RecordComponent rc : rec.getRecordComponents()) {
                String lower = rc.getName().toLowerCase(Locale.ROOT);
                for (String token : FORBIDDEN) {
                    assertTrue(!lower.contains(token),
                            "Wire record " + rec.getSimpleName() + "." + rc.getName()
                                    + " must not carry credential-named data (" + token + ")");
                }
            }
        }
    }
}
"""

        write(projectDir.resolve('build.gradle'), buildGradle)
        write(projectDir.resolve("src/main/java/${pkgPath}/WorkItem.java"), workItemJava)
        write(projectDir.resolve("src/main/java/${pkgPath}/WorkResult.java"), workResultJava)
        write(projectDir.resolve("src/test/java/${pkgPath}/WireRecordsTest.java"), wireRecordsTestJava)
        projectDir
    }

    private static void write(Path path, String content) {
        Files.createDirectories(path.parent)
        Files.writeString(path, content, StandardCharsets.UTF_8)
    }
}
