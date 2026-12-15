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

import ai.badmonkey.agentspaces.agent.AgentBinder
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import org.springframework.context.SmartLifecycle

import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Unbinds tracked agent artefacts before {@code AgentSpacesLifecycle} stops the peer (GL-K-02).
 *
 * <p>{@code AgentSpacesLifecycle} uses phase {@code Integer.MAX_VALUE - 1024}; this lifecycle uses
 * {@code Integer.MAX_VALUE - 512} so Spring stops it earlier, interrupting take loops cleanly
 * within {@code grails.agentspaces.drain-timeout}.
 */
class AgentDrain implements SmartLifecycle {

    private static final Logger LOG = LoggerFactory.getLogger(AgentDrain)
    static final int PHASE = Integer.MAX_VALUE - 512

    private final Duration drainTimeout
    private final List<AutoCloseable> boundHandles = new CopyOnWriteArrayList<>()
    private final List<BoundAgentInfo> boundAgents = new CopyOnWriteArrayList<>()
    private final AtomicBoolean running = new AtomicBoolean(false)
    private final AtomicBoolean draining = new AtomicBoolean(false)

    static final class BoundAgentInfo {
        final String beanName
        final String className
        final Set<String> spaces

        BoundAgentInfo(String beanName, String className, Set<String> spaces) {
            this.beanName = beanName
            this.className = className
            this.spaces = Set.copyOf(spaces ?: Collections.emptySet())
        }

        @Override
        String toString() {
            "${beanName}(${className}, spaces=${spaces})"
        }
    }

    AgentDrain(Duration drainTimeout) {
        this.drainTimeout = drainTimeout ?: Duration.ofSeconds(10)
    }

    void track(Collection<? extends AutoCloseable> handles) {
        if (handles != null) {
            boundHandles.addAll(handles)
        }
    }

    void recordBoundAgent(String beanName, Class<?> beanClass, Set<String> spaces) {
        boundAgents.add(new BoundAgentInfo(beanName, beanClass.name, spaces))
    }

    List<BoundAgentInfo> boundAgents() {
        List.copyOf(boundAgents)
    }

    void untrack(Collection<? extends AutoCloseable> handles) {
        if (handles != null) {
            boundHandles.removeAll(handles)
        }
    }

    int trackedCount() {
        boundHandles.size()
    }

    boolean isDraining() {
        draining.get()
    }

    @Override
    void start() {
        draining.set(false)
        running.set(true)
    }

    @Override
    void stop() {
        if (!running.compareAndSet(true, false)) {
            return
        }
        draining.set(true)
        List<AutoCloseable> snapshot = new ArrayList<>(boundHandles)
        boundHandles.clear()
        if (snapshot.isEmpty()) {
            return
        }
        LOG.info("Draining {} AgentSpaces binding(s) (timeout {})...", snapshot.size(), drainTimeout)
        ExecutorService exec = Executors.newVirtualThreadPerTaskExecutor()
        try {
            List<Future<?>> futures = snapshot.collect { AutoCloseable handle ->
                exec.submit({
                    try {
                        handle.close()
                    } catch (Throwable t) {
                        LOG.warn("Error closing AgentSpaces binding during drain: {}", t.message)
                    }
                } as Runnable)
            }
            long deadlineNanos = System.nanoTime() + drainTimeout.toNanos()
            for (Future<?> f : futures) {
                long remaining = Math.max(1L, deadlineNanos - System.nanoTime())
                try {
                    f.get(remaining, TimeUnit.NANOSECONDS)
                } catch (Throwable t) {
                    LOG.warn("AgentSpaces binding did not close within drain-timeout {}: {}", drainTimeout, t.class.simpleName)
                }
            }
        } finally {
            exec.shutdownNow()
        }
    }

    @Override
    boolean isRunning() {
        running.get()
    }

    @Override
    int getPhase() {
        PHASE
    }
}
