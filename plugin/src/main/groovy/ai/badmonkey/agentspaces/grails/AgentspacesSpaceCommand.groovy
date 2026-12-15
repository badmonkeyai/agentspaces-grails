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
import ai.badmonkey.agentspaces.api.space.Template
import groovy.transform.CompileStatic
import org.apache.grails.core.cli.ApplicationCommand
import org.apache.grails.core.cli.ExecutionContext
import org.springframework.context.ConfigurableApplicationContext

import java.time.Instant

/**
 * Grails 9 application command {@code agentspaces-space <space>} (GL-S-06, GL-Q-SEC-02).
 *
 * <p>Lists up to {@code --limit} (default 50, max 500) live entries newest first: id, schema name,
 * writer, lease expiry, and tags. Entry payloads print only when {@code --payload} is passed,
 * capped at 2,000 characters each.
 */
@CompileStatic
class AgentspacesSpaceCommand implements ApplicationCommand {

    static final int DEFAULT_LIMIT = 50
    static final int MAX_LIMIT = 500
    static final int MAX_PAYLOAD_CHARS = 2000

    private ConfigurableApplicationContext applicationContext

    @Override
    String getName() {
        'agentspaces-space'
    }

    @Override
    String getDescription() {
        'Lists entries in one space newest first (--group, --limit, --payload).'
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
        if (applicationContext == null) {
            System.err.println('agentspaces-space requires an active ApplicationContext')
            return false
        }
        List<String> args = executionContext?.commandLine?.remainingArgs ?: Collections.emptyList()
        execute(applicationContext, args, System.out)
    }

    static boolean execute(ConfigurableApplicationContext ctx, List<String> args, PrintStream out) {
        String spaceName = null
        String groupName = null
        int limit = DEFAULT_LIMIT
        boolean showPayload = false

        List<String> safeArgs = args ?: Collections.emptyList()
        for (int i = 0; i < safeArgs.size(); i++) {
            String a = safeArgs.get(i)
            if (a == '--payload') {
                showPayload = true
            } else if (a == '--limit' && i + 1 < safeArgs.size()) {
                limit = parseLimit(safeArgs.get(++i))
            } else if (a.startsWith('--limit=')) {
                limit = parseLimit(a.substring('--limit='.length()))
            } else if (a == '--group' && i + 1 < safeArgs.size()) {
                groupName = safeArgs.get(++i)
            } else if (a.startsWith('--group=')) {
                groupName = a.substring('--group='.length())
            } else if (!a.startsWith('--') && spaceName == null) {
                spaceName = a
            }
        }

        if (spaceName == null || spaceName.isBlank()) {
            out.println('Usage: agentspaces-space <space> [--group <group>] [--limit <1..500>] [--payload]')
            return false
        }

        AgentSpaces spaces = ctx.getBeanProvider(AgentSpaces).getIfAvailable()
        if (spaces == null) {
            out.println('AgentSpaces facade is not available')
            return false
        }
        GrailsAgentSpacesProperties props = ctx.getBeanProvider(GrailsAgentSpacesProperties).getIfAvailable()
        String resolvedGroup = resolveGroup(spaces, props, groupName)
        Space space = spaces.group(resolvedGroup).space(spaceName)

        List<Space.Entry<Object>> entries = new ArrayList<>(space.readAllEntries(Template.of(Object), MAX_LIMIT))
        entries.sort { Space.Entry<Object> a, Space.Entry<Object> b ->
            if (a.issued() == null && b.issued() == null) return 0
            if (a.issued() == null) return 1
            if (b.issued() == null) return -1
            b.issued().compareTo(a.issued())
        }
        if (entries.size() > limit) {
            entries = entries.subList(0, limit)
        }

        out.println("Space ${resolvedGroup}:${spaceName} (${entries.size()} entries)")
        for (Space.Entry<Object> e : entries) {
            String expiry = e.lease() != null ? Instant.ofEpochMilli(e.lease().expiresAtMillis()).toString() : 'none'
            StringBuilder line = new StringBuilder()
            line.append("  id=").append(e.entryId())
                    .append(" schema=").append(e.type())
                    .append(" writer=").append(e.issuer())
                    .append(" expires=").append(expiry)
                    .append(" tags=").append(e.tags())
            if (showPayload) {
                String payload = String.valueOf(e.value())
                if (payload.length() > MAX_PAYLOAD_CHARS) {
                    payload = payload.substring(0, MAX_PAYLOAD_CHARS) + '...(truncated)'
                }
                line.append(" payload=").append(payload)
            }
            out.println(line.toString())
        }
        true
    }

    private static int parseLimit(String raw) {
        int v = Integer.parseInt(raw.trim())
        Math.max(1, Math.min(MAX_LIMIT, v))
    }

    private static String resolveGroup(AgentSpaces spaces, GrailsAgentSpacesProperties props, String explicit) {
        if (explicit != null && !explicit.isBlank()) {
            return explicit.trim()
        }
        if (props?.defaultGroup != null && !props.defaultGroup.isBlank()) {
            return props.defaultGroup.trim()
        }
        Set<String> names = spaces.groupNames()
        if (names.size() == 1) {
            return names.iterator().next()
        }
        throw new IllegalStateException("Pass --group <name> or configure grails.agentspaces.default-group (groups: ${names})")
    }
}
