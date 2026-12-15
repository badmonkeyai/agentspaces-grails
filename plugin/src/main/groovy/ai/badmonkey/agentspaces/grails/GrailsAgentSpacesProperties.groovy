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

import ai.badmonkey.agentspaces.api.space.SpaceEvent
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.core.env.ConfigurableEnvironment
import org.springframework.core.env.EnumerablePropertySource
import org.springframework.core.env.PropertySource

import java.time.Duration

/**
 * Plugin-owned properties under {@code grails.agentspaces.*} (GL-C-02, Appendix B).
 *
 * <p>The starter's {@code agentspaces.*} tree stays untouched. Unknown keys under
 * {@code grails.agentspaces.*} fail startup with a message naming the offending key, the nearest
 * known key, and the README anchor.
 */
@ConfigurationProperties(prefix = 'grails.agentspaces')
class GrailsAgentSpacesProperties {

    static final String PREFIX = 'grails.agentspaces.'

    static final Set<String> KNOWN_ROOT_KEYS = Set.of(
            'default-group', 'defaultGroup',
            'agents', 'drain-timeout', 'drainTimeout',
            'events', 'events-enabled', 'eventsEnabled',
            'transactional', 'reload', 'dev-defaults', 'devDefaults',
            'required', 'blocking-warning', 'blockingWarning',
            'scripts', 'cards', 'cards-enabled', 'cardsEnabled'
    )

    String defaultGroup
    Agents agents = new Agents()
    Duration drainTimeout = Duration.ofSeconds(10)
    List<EventSubscription> events = []
    boolean eventsEnabled = true
    boolean transactional = true
    Reload reload = new Reload()
    boolean devDefaults = true
    boolean required = false
    boolean blockingWarning = true
    Scripts scripts = new Scripts()

    static class Agents {
        boolean enabled = true
    }

    static class Reload {
        boolean enabled = true
    }

    static class Scripts {
        String dir = 'scripts/agentspaces'
        boolean production = false
    }

    static class EventSubscription {
        String group
        String space
        String type
        List<SpaceEvent.Kind> kinds = [SpaceEvent.Kind.WRITTEN]
        Duration lease = Duration.ofHours(1)
    }

    /**
     * Rejects unknown top-level keys under {@code grails.agentspaces.*} (GL-C-02, GL-Q-USE-02).
     */
    static void validateEnvironment(ConfigurableEnvironment env) {
        if (env == null) {
            return
        }
        for (PropertySource<?> ps : env.propertySources) {
            if (!(ps instanceof EnumerablePropertySource)) {
                continue
            }
            for (String rawName : ((EnumerablePropertySource<?>) ps).propertyNames) {
                if (!rawName.startsWith(PREFIX)) {
                    continue
                }
                String tail = rawName.substring(PREFIX.length())
                String segment = extractTopSegment(tail)
                if (!KNOWN_ROOT_KEYS.contains(segment)) {
                    String nearest = nearestKey(segment)
                    Object val = env.getProperty(rawName)
                    throw new IllegalStateException(
                            "Unknown configuration key '${rawName}' (value '${val}'); " +
                            "did you mean 'grails.agentspaces.${nearest}'? See README#configuration")
                }
            }
        }
    }

    private static String extractTopSegment(String tail) {
        int dot = tail.indexOf('.')
        int bracket = tail.indexOf('[')
        int cut = tail.length()
        if (dot >= 0) cut = Math.min(cut, dot)
        if (bracket >= 0) cut = Math.min(cut, bracket)
        tail.substring(0, cut)
    }

    static String nearestKey(String unknown) {
        List<String> canonical = [
                'default-group', 'agents', 'drain-timeout', 'events', 'events-enabled',
                'transactional', 'reload', 'dev-defaults', 'required', 'blocking-warning',
                'scripts', 'cards', 'cards-enabled'
        ]
        String best = canonical[0]
        int bestDist = Integer.MAX_VALUE
        for (String candidate : canonical) {
            int d = levenshtein(unknown.toLowerCase(Locale.ROOT), candidate)
            if (d < bestDist) {
                bestDist = d
                best = candidate
            }
        }
        best
    }

    private static int levenshtein(String a, String b) {
        int[] prev = new int[b.length() + 1]
        int[] curr = new int[b.length() + 1]
        for (int j = 0; j <= b.length(); j++) prev[j] = j
        for (int i = 1; i <= a.length(); i++) {
            curr[0] = i
            for (int j = 1; j <= b.length(); j++) {
                int cost = a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1
                curr[j] = Math.min(Math.min(curr[j - 1] + 1, prev[j] + 1), prev[j - 1] + cost)
            }
            int[] tmp = prev; prev = curr; curr = tmp
        }
        prev[b.length()]
    }
}
