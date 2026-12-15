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
import ai.badmonkey.agentspaces.api.space.Lease
import ai.badmonkey.agentspaces.api.space.Space
import ai.badmonkey.agentspaces.api.space.SpaceEvent
import ai.badmonkey.agentspaces.api.space.SpaceListener
import ai.badmonkey.agentspaces.api.space.Subscription
import ai.badmonkey.agentspaces.api.space.Template
import grails.events.Event
import grails.events.bus.EventBus
import groovy.transform.CompileStatic
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.ObjectProvider
import org.springframework.context.SmartLifecycle

import java.time.Duration
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Bridges configured {@link Space#notify} subscriptions into Grails' in-process {@link EventBus}
 * under {@code agentspaces:<group>:<space>:<KIND>} (GL-E-01 to GL-E-04).
 *
 * <p>Strictly one-way and in-process: subscribes via {@code Space.notify} and publishes to
 * {@code EventBus.notify} only; never writes back to any space.
 */
@CompileStatic
class SpaceEventBridge implements SmartLifecycle {

    private static final Logger LOG = LoggerFactory.getLogger(SpaceEventBridge)
    static final int PHASE = AgentDrain.PHASE + 1

    private final ObjectProvider<AgentSpaces> spacesProvider
    private final ObjectProvider<EventBus> eventBusProvider
    private final GrailsAgentSpacesProperties properties
    private final List<ActiveSub> subscriptions = new CopyOnWriteArrayList<>()
    private final Map<String, Long> lastErrorLogMs = new ConcurrentHashMap<>()
    private final AtomicInteger loggedErrorCount = new AtomicInteger()
    private final AtomicBoolean running = new AtomicBoolean(false)
    private volatile ScheduledExecutorService renewer

    SpaceEventBridge(ObjectProvider<AgentSpaces> spacesProvider,
                     ObjectProvider<EventBus> eventBusProvider,
                     GrailsAgentSpacesProperties properties) {
        this.spacesProvider = spacesProvider
        this.eventBusProvider = eventBusProvider
        this.properties = properties
    }

    @Override
    void start() {
        if (!properties.eventsEnabled || properties.events.isEmpty()) {
            return
        }
        if (!running.compareAndSet(false, true)) {
            return
        }
        AgentSpaces spaces = spacesProvider.getIfAvailable()
        EventBus bus = eventBusProvider.getIfAvailable()
        if (spaces == null || bus == null) {
            running.set(false)
            return
        }
        renewer = Executors.newSingleThreadScheduledExecutor { Runnable r ->
            Thread.ofVirtual().name('agentspaces-grails-event-bridge').unstarted(r)
        }
        for (GrailsAgentSpacesProperties.EventSubscription row : properties.events) {
            openRow(spaces, bus, row)
        }
    }

    private void openRow(AgentSpaces spaces, EventBus bus, GrailsAgentSpacesProperties.EventSubscription row) {
        String groupName = resolveGroup(spaces, row.group)
        if (row.space == null || row.space.isBlank()) {
            throw new IllegalStateException("grails.agentspaces.events row is missing 'space'; see README#events")
        }
        Class<?> entryType = resolveType(row.type)
        Set<SpaceEvent.Kind> kinds = row.kinds == null || row.kinds.isEmpty()
                ? Set.of(SpaceEvent.Kind.WRITTEN)
                : Set.copyOf(row.kinds)
        Duration leaseDuration = row.lease ?: Duration.ofHours(1)
        Space space = spaces.group(groupName).space(row.space)
        ActiveSub active = new ActiveSub(groupName, row.space, entryType, kinds, leaseDuration, space, bus)
        active.open()
        subscriptions.add(active)
        long renewMs = Math.max(500L, (long) (leaseDuration.toMillis() / 2L))
        renewer.scheduleAtFixedRate({ active.renewOrReopen() } as Runnable, renewMs, renewMs, TimeUnit.MILLISECONDS)
    }

    private String resolveGroup(AgentSpaces spaces, String explicit) {
        if (explicit != null && !explicit.isBlank()) {
            return explicit.trim()
        }
        if (properties.defaultGroup != null && !properties.defaultGroup.isBlank()) {
            return properties.defaultGroup.trim()
        }
        Set<String> names = spaces.groupNames()
        if (names.size() == 1) {
            return names.iterator().next()
        }
        throw new IllegalStateException(
                "grails.agentspaces.events row must name 'group' or configure 'grails.agentspaces.default-group' (groups: ${names})")
    }

    private static Class<?> resolveType(String typeName) {
        if (typeName == null || typeName.isBlank()) {
            return Object
        }
        ClassLoader cl = Thread.currentThread().contextClassLoader ?: SpaceEventBridge.classLoader
        Class.forName(typeName.trim(), false, cl)
    }

    @Override
    void stop() {
        if (!running.compareAndSet(true, false)) {
            return
        }
        ScheduledExecutorService exec = renewer
        renewer = null
        if (exec != null) {
            exec.shutdownNow()
        }
        for (ActiveSub s : subscriptions) {
            s.close()
        }
        subscriptions.clear()
    }

    @Override
    boolean isRunning() {
        running.get()
    }

    @Override
    int getPhase() {
        PHASE
    }

    int activeSubscriptionCount() {
        subscriptions.size()
    }

    int loggedErrorCount() {
        loggedErrorCount.get()
    }

    static String eventId(String group, String space, SpaceEvent.Kind kind) {
        "agentspaces:${group}:${space}:${kind.name()}"
    }

    private void logSubscriberErrorRateLimited(String id, Throwable t) {
        long now = System.currentTimeMillis()
        Long prev = lastErrorLogMs.get(id)
        if (prev == null || (now - prev) >= 60_000L) {
            lastErrorLogMs.put(id, now)
            loggedErrorCount.incrementAndGet()
            LOG.warn("Grails EventBus subscriber failed for {}: {}", id, t.message, t)
        }
    }

    @CompileStatic
    private final class ActiveSub {
        final String groupName
        final String spaceName
        final Class<?> entryType
        final Set<SpaceEvent.Kind> kinds
        final Duration leaseDuration
        final Space space
        final EventBus bus
        volatile Subscription handle

        ActiveSub(String groupName, String spaceName, Class<?> entryType, Set<SpaceEvent.Kind> kinds,
                  Duration leaseDuration, Space space, EventBus bus) {
            this.groupName = groupName
            this.spaceName = spaceName
            this.entryType = entryType
            this.kinds = kinds
            this.leaseDuration = leaseDuration
            this.space = space
            this.bus = bus
        }

        @SuppressWarnings('unchecked')
        void open() {
            Template<Object> template = (Template<Object>) Template.of(entryType)
            SpaceListener<Object> listener = { SpaceEvent<Object> ev ->
                if (!kinds.contains(ev.kind())) {
                    return
                }
                String id = eventId(groupName, spaceName, ev.kind())
                try {
                    Map<String, Object> params = new LinkedHashMap<>()
                    params.put('group', groupName)
                    params.put('space', spaceName)
                    params.put('kind', ev.kind().name())
                    params.put('entryId', ev.entryId())
                    params.put('tags', ev.tags())
                    bus.notify(new Event<Object>(id, params, ev.entry()))
                } catch (Throwable t) {
                    logSubscriberErrorRateLimited(id, t)
                }
            } as SpaceListener<Object>
            handle = space.notify(template, listener, Lease.of(leaseDuration))
        }

        void renewOrReopen() {
            if (!running.get()) {
                return
            }
            Subscription sub = handle
            if (sub != null) {
                try {
                    sub.renew(leaseDuration)
                    return
                } catch (Throwable t) {
                    LOG.debug("SpaceEventBridge lease renewal failed for {}:{}; reopening: {}", groupName, spaceName, t.message)
                    try {
                        sub.close()
                    } catch (Throwable ignored) {
                    }
                }
            }
            try {
                open()
            } catch (Throwable t) {
                LOG.warn("SpaceEventBridge failed to reopen subscription for {}:{}: {}", groupName, spaceName, t.message)
            }
        }

        void close() {
            Subscription sub = handle
            handle = null
            if (sub != null) {
                try {
                    sub.close()
                } catch (Throwable ignored) {
                }
            }
        }
    }
}
