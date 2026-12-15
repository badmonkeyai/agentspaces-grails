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
import org.yaml.snakeyaml.Yaml

import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.util.regex.Pattern

/**
 * Generator command {@code create-agentspaces-script <name>} (GL-S-03, GL-S-05, GL-Q-SEC-03).
 *
 * <p>Reads group, founding reference, and space names from {@code grails-app/conf/application.yml}
 * and writes {@code scripts/satellites/<name>.groovy} as a standalone {@code FleetScript}.
 * Never copies seeds, keystores, tokens, passwords, or secrets from configuration; refuses to
 * overwrite an existing file.
 */
@CompileStatic
class CreateAgentspacesScriptCommand implements ApplicationCommand {

    static final String DEFAULT_PLUGIN_VERSION = '0.8.0'
    private static final Pattern NAME_PATTERN = Pattern.compile('[a-zA-Z0-9][a-zA-Z0-9_-]*')
    private static final Pattern PLACEHOLDER_DEFAULT = Pattern.compile('\\$\\{[^:}]+:([^}]*)\\}')

    private ConfigurableApplicationContext applicationContext

    @Override
    String getName() {
        'create-agentspaces-script'
    }

    @Override
    String getDescription() {
        'Generates scripts/satellites/<name>.groovy from the application\'s agentspaces configuration.'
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
            System.err.println('Usage: create-agentspaces-script <name> [--records <group:artifact:version>] [--env <VAR>]')
            return false
        }
        generateFromArgs(appRoot, args)
        true
    }

    static Path generateFromArgs(Path appRoot, List<String> args) {
        String scriptName = null
        String recordsCoord = null
        String groupOverride = null
        boolean jarProject = false
        List<String> requiredEnvVars = new ArrayList<>()
        for (int i = 0; i < args.size(); i++) {
            String a = args.get(i)
            if (a == '--records' && i + 1 < args.size()) {
                recordsCoord = args.get(++i)
            } else if (a.startsWith('--records=')) {
                recordsCoord = a.substring('--records='.length())
            } else if (a == '--group' && i + 1 < args.size()) {
                groupOverride = args.get(++i)
            } else if (a.startsWith('--group=')) {
                groupOverride = a.substring('--group='.length())
            } else if (a == '--env' && i + 1 < args.size()) {
                requiredEnvVars.add(args.get(++i))
            } else if (a.startsWith('--env=')) {
                requiredEnvVars.add(a.substring('--env='.length()))
            } else if (a == '--jar') {
                jarProject = true
            } else if (!a.startsWith('--') && scriptName == null) {
                scriptName = a
            }
        }
        if (scriptName == null || !NAME_PATTERN.matcher(scriptName).matches()) {
            throw new IllegalArgumentException("Invalid satellite script name: '${scriptName}' (expected [a-zA-Z0-9][a-zA-Z0-9_-]*)")
        }
        Path script = generate(appRoot, scriptName, recordsCoord, groupOverride, requiredEnvVars, DEFAULT_PLUGIN_VERSION)
        if (jarProject) {
            generateJarSubproject(appRoot, scriptName, recordsCoord, groupOverride, requiredEnvVars, DEFAULT_PLUGIN_VERSION)
        }
        script
    }

    static Path generateJarSubproject(Path appRoot,
                                      String scriptName,
                                      String recordsCoord = null,
                                      String groupOverride = null,
                                      List<String> extraRequiredEnv = Collections.emptyList(),
                                      String agentspacesVersion = DEFAULT_PLUGIN_VERSION) {
        Path projectDir = appRoot.resolve("satellites/${scriptName}")
        if (Files.exists(projectDir)) {
            throw new IllegalStateException("Refusing to overwrite existing satellite jar subproject: ${projectDir}")
        }
        AppGroupSpec spec = readGroupFromApplicationYml(appRoot, groupOverride)
        String pascal = toPascalCase(scriptName)
        String mainClassName = "satellites.${pascal}Main"

        String settingsGradle = "rootProject.name = '${scriptName}-satellite'\n"
        String recordsDep = (recordsCoord != null && !recordsCoord.isBlank())
                ? "    implementation '${recordsCoord.trim()}'\n"
                : ''
        String buildGradle = """plugins {
    id 'groovy'
    id 'application'
}

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(21)
    }
}

repositories {
    mavenLocal()
    mavenCentral()
}

dependencies {
    implementation 'ai.badmonkey.agentspaces:agentspaces-groovy:${agentspacesVersion}'
${recordsDep}}

application {
    mainClass = '${mainClassName}'
}
"""

        String scriptBody = renderScript(scriptName, spec, recordsCoord, extraRequiredEnv, agentspacesVersion)
                .readLines()
                .findAll { !it.startsWith('@Grab(') && !it.startsWith('@groovy.transform.BaseScript') }
                .join('\n')

        String mainSrc = """package satellites

import ai.badmonkey.agentspaces.groovy.Fleet

/**
 * Runnable JAR satellite generated by create-agentspaces-script --jar (GL-S-11).
 */
class ${pascal}Main {
    static void main(String[] args) {
        def runtime = Fleet.start {
            bind "127.0.0.1:\${System.getenv('AGENTSPACES_PORT') ?: 0}"
            security { profile System.getenv('AGENTSPACES_PROFILE') ?: 'mtls' }
            group('${spec.groupName}') {
                founding System.getenv('AGENTSPACES_FOUNDING') ?: '${spec.founding}'
                ${spec.beaconJoin != null ? "join System.getenv('AGENTSPACES_JOIN') ?: '${spec.beaconJoin}'" : "seeds System.getenv('AGENTSPACES_SEEDS')"}
                ${spec.spaces.collect { "space('${it}')" }.join('; ')}
            }
        }
        Runtime.runtime.addShutdownHook(new Thread({ runtime.close() }))
        Thread.currentThread().join()
    }
}
"""
        Files.createDirectories(projectDir.resolve('src/main/groovy/satellites'))
        Files.writeString(projectDir.resolve('settings.gradle'), settingsGradle, StandardCharsets.UTF_8)
        Files.writeString(projectDir.resolve('build.gradle'), buildGradle, StandardCharsets.UTF_8)
        Files.writeString(projectDir.resolve("src/main/groovy/satellites/${pascal}Main.groovy"), mainSrc, StandardCharsets.UTF_8)
        projectDir
    }

    static Path generate(Path appRoot,
                         String scriptName,
                         String recordsCoord = null,
                         String groupOverride = null,
                         List<String> extraRequiredEnv = Collections.emptyList(),
                         String agentspacesVersion = DEFAULT_PLUGIN_VERSION) {
        Path outDir = appRoot.resolve('scripts/satellites')
        Path target = outDir.resolve("${scriptName}.groovy")
        if (Files.exists(target)) {
            throw new IllegalStateException("Refusing to overwrite existing satellite script: ${target}")
        }

        AppGroupSpec spec = readGroupFromApplicationYml(appRoot, groupOverride)
        String content = renderScript(scriptName, spec, recordsCoord, extraRequiredEnv, agentspacesVersion)
        Files.createDirectories(outDir)
        Files.writeString(target, content, StandardCharsets.UTF_8)
        target
    }

    @SuppressWarnings('unchecked')
    static AppGroupSpec readGroupFromApplicationYml(Path appRoot, String groupOverride = null) {
        Path ymlPath = appRoot.resolve('grails-app/conf/application.yml')
        String groupName = groupOverride ?: 'default'
        String founding = "${groupName}-v1"
        String beaconJoin = null
        List<String> spaces = new ArrayList<>()

        if (Files.isRegularFile(ymlPath)) {
            Object parsed = new Yaml().load(Files.readString(ymlPath, StandardCharsets.UTF_8))
            if (parsed instanceof Map) {
                Object asSection = ((Map) parsed).get('agentspaces')
                if (asSection instanceof Map) {
                    Map asMap = (Map) asSection
                    boolean hasBeaconConfig = asMap.containsKey('beacon') || asMap.containsKey('bootstrap')
                    Object groupsObj = asMap.get('groups')
                    if (groupsObj instanceof List && !((List) groupsObj).isEmpty()) {
                        Map<String, Object> chosen = null
                        for (Object item : (List) groupsObj) {
                            if (item instanceof Map) {
                                Map<String, Object> g = (Map<String, Object>) item
                                if (groupOverride == null || groupOverride == String.valueOf(g.get('name'))) {
                                    chosen = g
                                    break
                                }
                            }
                        }
                        if (chosen != null) {
                            if (chosen.get('name') != null) {
                                groupName = String.valueOf(chosen.get('name'))
                            }
                            if (chosen.get('founding') != null) {
                                founding = sanitizeFounding(String.valueOf(chosen.get('founding')), groupName)
                            } else {
                                founding = "${groupName}-v1"
                            }
                            if (chosen.get('join') != null) {
                                String rawJoin = sanitizeFounding(String.valueOf(chosen.get('join')), groupName)
                                if (rawJoin.startsWith('aspace://')) {
                                    beaconJoin = rawJoin
                                }
                            } else if (hasBeaconConfig) {
                                beaconJoin = "aspace://${groupName}"
                            }
                            Object spacesObj = chosen.get('spaces')
                            if (spacesObj instanceof List) {
                                for (Object s : (List) spacesObj) {
                                    if (s instanceof Map && ((Map) s).get('name') != null) {
                                        spaces.add(String.valueOf(((Map) s).get('name')))
                                    } else if (s instanceof String) {
                                        spaces.add((String) s)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        if (spaces.isEmpty()) {
            spaces.add('work')
        }
        new AppGroupSpec(groupName, founding, spaces, beaconJoin)
    }

    private static String sanitizeFounding(String raw, String groupName) {
        // Extract default from ${VAR:default}, never copy an unresolved env secret or file path with credentials
        def matcher = PLACEHOLDER_DEFAULT.matcher(raw.trim())
        if (matcher.matches()) {
            String defVal = matcher.group(1).trim()
            return defVal.isEmpty() ? "${groupName}-v1" : defVal
        }
        if (raw.contains('${')) {
            return "${groupName}-v1"
        }
        raw.trim()
    }

    static String renderScript(String scriptName,
                               AppGroupSpec spec,
                               String recordsCoord,
                               List<String> extraRequiredEnv,
                               String agentspacesVersion) {
        List<String> requiredVars = new ArrayList<>()
        boolean beaconMode = spec.beaconJoin != null && !spec.beaconJoin.isBlank()
        requiredVars.add(beaconMode ? 'AGENTSPACES_BEACON_URL' : 'AGENTSPACES_SEEDS')
        if (extraRequiredEnv != null) {
            for (String v : extraRequiredEnv) {
                if (v != null && !v.isBlank() && !requiredVars.contains(v.trim())) {
                    requiredVars.add(v.trim())
                }
            }
        }

        StringBuilder sb = new StringBuilder()
        sb.append("// Generated by create-agentspaces-script (GL-S-03, GL-S-05, GL-S-08)\n")
        sb.append("@Grab('ai.badmonkey.agentspaces:agentspaces-groovy:").append(agentspacesVersion).append("')\n")
        if (recordsCoord != null && !recordsCoord.isBlank()) {
            sb.append("@Grab('").append(recordsCoord.trim()).append("')\n")
        }
        sb.append("@groovy.transform.BaseScript ai.badmonkey.agentspaces.groovy.FleetScript _\n\n")

        // Fail fast with exit status 2 naming any missing required environment variable (GL-S-05)
        sb.append("for (String envVar : [")
        sb.append(requiredVars.collect { "'${it}'" }.join(', '))
        sb.append("]) {\n")
        sb.append("    String v = System.getenv(envVar)\n")
        sb.append("    if (v == null || v.isBlank()) {\n")
        sb.append("        System.err.println(\"Missing required environment variable: \${envVar}\")\n")
        sb.append("        System.exit(2)\n")
        sb.append("    }\n")
        sb.append("}\n\n")

        sb.append("fleet {\n")
        sb.append("    bind \"127.0.0.1:\${System.getenv('AGENTSPACES_PORT') ?: 0}\"\n")
        sb.append("    security { profile System.getenv('AGENTSPACES_PROFILE') ?: 'mtls' }\n")
        if (beaconMode) {
            sb.append("    bootstrap { url System.getenv('AGENTSPACES_BEACON_URL') }\n")
        }
        sb.append("    group('").append(spec.groupName).append("') {\n")
        sb.append("        founding System.getenv('AGENTSPACES_FOUNDING') ?: '").append(spec.founding).append("'\n")
        if (beaconMode) {
            sb.append("        join System.getenv('AGENTSPACES_JOIN') ?: '").append(spec.beaconJoin).append("'\n")
        } else {
            sb.append("        seeds System.getenv('AGENTSPACES_SEEDS')\n")
        }
        sb.append("        ").append(spec.spaces.collect { "space('${it}')" }.join('; ')).append("\n")
        sb.append("    }\n")
        sb.append("}\n\n")

        sb.append("bind agent('").append(scriptName).append("', description: 'Satellite worker ").append(scriptName).append("') {\n")
        sb.append("    // take(YourRequest, space: '").append(spec.spaces.first()).append("', lease: '1m', resultSpace: '")
                .append(spec.spaces.size() > 1 ? spec.spaces.get(1) : spec.spaces.first())
                .append("', returns: YourResult) { req ->\n")
        sb.append("    //     new YourResult(...)\n")
        sb.append("    // }\n")
        sb.append("}\n")
        sb.append("serve()\n")
        sb.toString()
    }

    private static String toPascalCase(String raw) {
        raw.split('[-_]').collect { String part ->
            part.isEmpty() ? '' : Character.toUpperCase(part.charAt(0)).toString() + part.substring(1)
        }.join('')
    }

    @CompileStatic
    static final class AppGroupSpec {
        final String groupName
        final String founding
        final List<String> spaces
        final String beaconJoin

        AppGroupSpec(String groupName, String founding, List<String> spaces, String beaconJoin = null) {
            this.groupName = groupName
            this.founding = founding
            this.spaces = List.copyOf(spaces)
            this.beaconJoin = beaconJoin
        }
    }
}
