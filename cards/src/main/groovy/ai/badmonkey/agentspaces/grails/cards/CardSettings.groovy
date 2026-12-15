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
package ai.badmonkey.agentspaces.grails.cards

import ai.badmonkey.agentspaces.agent.annotation.Durations
import groovy.transform.CompileStatic
import org.springframework.core.env.ConfigurableEnvironment
import org.springframework.core.env.EnumerablePropertySource
import org.springframework.core.env.Environment
import org.springframework.core.env.PropertySource

import java.time.Duration

/**
 * Per-card configuration view over {@code grails.agentspaces.cards.<name>.*} (GL-D-11, GL-Q-SEC-07).
 *
 * <p>Values are resolved by Spring's {@link Environment} (supporting {@code ${ENV}} placeholders).
 * {@link #toString()} intentionally omits all values so secrets never leak into logs, health, or
 * status output (GL-Q-SEC-07).
 */
@CompileStatic
final class CardSettings {

    static final Set<String> RESERVED_NAMES = Set.of(
            'advertised-url', 'clients', 'allow-ephemeral-identity', 'enabled', 'cards-enabled'
    )

    static final Duration DEFAULT_START_TIMEOUT = Duration.ofSeconds(30)

    final String cardName
    private final Map<String, Object> values

    CardSettings(String cardName, Map<String, Object> values) {
        this.cardName = Objects.requireNonNull(cardName, 'cardName')
        this.values = Collections.unmodifiableMap(new LinkedHashMap<>(values ?: Collections.emptyMap()))
    }

    static CardSettings forCard(String cardName, Environment env) {
        Map<String, Object> collected = new LinkedHashMap<>()
        String prefix = "grails.agentspaces.cards.${cardName}."
        if (env instanceof ConfigurableEnvironment) {
            for (PropertySource<?> ps : ((ConfigurableEnvironment) env).propertySources) {
                if (ps instanceof EnumerablePropertySource) {
                    for (String propName : ((EnumerablePropertySource<?>) ps).propertyNames) {
                        if (propName.startsWith(prefix)) {
                            String subKey = propName.substring(prefix.length())
                            if (!collected.containsKey(subKey)) {
                                Object resolved = env.getProperty(propName)
                                if (resolved != null) {
                                    collected.put(subKey, resolved)
                                }
                            }
                        }
                    }
                }
            }
        }
        new CardSettings(cardName, collected)
    }

    boolean isEnabled() {
        bool('enabled', true)
    }

    boolean isRequired() {
        bool('required', false)
    }

    Duration getStartTimeout() {
        String raw = string('start-timeout')
        if (raw == null || raw.isBlank()) {
            return DEFAULT_START_TIMEOUT
        }
        Durations.parse(raw.trim())
    }

    String getGroup() {
        string('group')
    }

    String string(String key, String defaultValue = null) {
        Object v = values.get(key)
        v == null ? defaultValue : String.valueOf(v)
    }

    int integer(String key, int defaultValue = 0) {
        String v = string(key)
        v == null || v.isBlank() ? defaultValue : Integer.parseInt(v.trim())
    }

    boolean bool(String key, boolean defaultValue = false) {
        String v = string(key)
        v == null || v.isBlank() ? defaultValue : Boolean.parseBoolean(v.trim())
    }

    List<String> list(String key) {
        List<String> out = new ArrayList<>()
        // Indexed Spring YAML properties: key[0], key[1], ...
        int idx = 0
        while (values.containsKey("${key}[${idx}]".toString())) {
            out.add(String.valueOf(values.get("${key}[${idx}]".toString())))
            idx++
        }
        if (!out.isEmpty()) {
            return Collections.unmodifiableList(out)
        }
        Object direct = values.get(key)
        if (direct instanceof Collection) {
            return Collections.unmodifiableList(((Collection<?>) direct).collect { String.valueOf(it) })
        }
        if (direct instanceof String && !((String) direct).isBlank()) {
            return Collections.unmodifiableList(((String) direct).split(',').collect { it.trim() }.findAll { !it.isEmpty() })
        }
        Collections.emptyList()
    }

    Set<String> keyNames() {
        Collections.unmodifiableSet(values.keySet())
    }

    @Override
    String toString() {
        // Never print setting values (GL-Q-SEC-07)
        "CardSettings[card=${cardName}, keys=${values.keySet()}]"
    }
}
