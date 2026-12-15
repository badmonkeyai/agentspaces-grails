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

import org.springframework.boot.context.properties.ConfigurationProperties

/**
 * Configuration properties under {@code grails.agentspaces.cards.*} (Appendix B, GL-D-05, GL-D-11, GL-D-12).
 */
@ConfigurationProperties(prefix = 'grails.agentspaces.cards')
class GrailsCardsProperties {

    String advertisedUrl
    Boolean allowEphemeralIdentity
    List<ClientConfig> clients = []

    static class ClientConfig {
        String name
        String group
        String issuer
    }

    static String clientBeanName(String logicalName) {
        if (logicalName == null || logicalName.isBlank()) {
            throw new IllegalArgumentException("Card client entry is missing 'name'")
        }
        String[] parts = logicalName.trim().split('[-_\\s]+')
        StringBuilder sb = new StringBuilder()
        for (int i = 0; i < parts.length; i++) {
            String part = parts[i]
            if (part.isEmpty()) continue
            if (sb.length() == 0) {
                sb.append(part.toLowerCase(Locale.ROOT))
            } else {
                sb.append(Character.toUpperCase(part.charAt(0)))
                if (part.length() > 1) {
                    sb.append(part.substring(1).toLowerCase(Locale.ROOT))
                }
            }
        }
        sb.append('Card')
        sb.toString()
    }
}
