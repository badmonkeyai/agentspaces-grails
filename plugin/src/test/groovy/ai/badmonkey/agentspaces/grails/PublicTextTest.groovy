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

import spock.lang.Specification

import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.util.regex.Pattern

/**
 * Verifies no internal application or closed-platform name appears anywhere in agentspaces-grails
 * sources, tests, build scripts, or documentation (GL-O-03).
 */
class PublicTextTest extends Specification {

    private static final List<Pattern> FORBIDDEN = [
            Pattern.compile('(?i)' + 'marketing' + 'mania'),
            Pattern.compile('(?i)' + 'market' + 'mania'),
            Pattern.compile('(?i)\\b' + 'evo' + 'lution\\b'),
            Pattern.compile('(?i)\\b' + 'enterprise' + '-platform\\b')
    ]

    private static final Set<String> TEXT_EXTENSIONS = [
            '.groovy', '.java', '.gradle', '.properties', '.yml', '.yaml',
            '.md', '.txt', '.json', '.xml', '.gsp', '.imports', '.factories'
    ] as Set<String>

    def 'no public file under agentspaces-grails contains internal platform or app names (GL-O-03)'() {
        given:
        Path root = Path.of(System.getProperty('user.dir')).toAbsolutePath().normalize()
        if (root.fileName.toString() == 'plugin') {
            root = root.parent
        }
        List<String> hits = []

        when:
        Files.walk(root).withCloseable { stream ->
            stream.filter { Path p -> Files.isRegularFile(p) }
                    .filter { Path p ->
                        String rel = root.relativize(p).toString()
                        !rel.contains('/build/') && !rel.startsWith('build/') &&
                                !rel.contains('/.gradle/') && !rel.startsWith('.gradle/') &&
                                !rel.contains('/gradle/wrapper/') && !rel.startsWith('gradle/wrapper/')
                    }
                    .filter { Path p ->
                        String name = p.fileName.toString()
                        TEXT_EXTENSIONS.any { String ext -> name.endsWith(ext) } ||
                                name == 'LICENSE' || name == 'NOTICE' || name == 'README'
                    }
                    .forEach { Path p ->
                        String content = Files.readString(p, StandardCharsets.UTF_8)
                        for (Pattern pat : FORBIDDEN) {
                            if (pat.matcher(content).find()) {
                                hits.add("${root.relativize(p)} matched ${pat.pattern()}")
                            }
                        }
                    }
        }

        then:
        hits.isEmpty()
    }
}
