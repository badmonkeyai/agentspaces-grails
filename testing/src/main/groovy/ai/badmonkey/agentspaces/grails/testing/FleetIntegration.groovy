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
package ai.badmonkey.agentspaces.grails.testing

import ai.badmonkey.agentspaces.api.space.Lease
import ai.badmonkey.agentspaces.api.space.Space
import ai.badmonkey.agentspaces.api.space.Template
import ai.badmonkey.agentspaces.groovy.Fleet
import ai.badmonkey.agentspaces.peering.node.PeerNode
import ai.badmonkey.agentspaces.runtime.FleetRuntime
import ai.badmonkey.agentspaces.spring.AgentSpacesProperties
import org.springframework.context.ApplicationContext

import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.function.Predicate

/**
 * Spock trait for Grails {@code @Integration} specifications that need a second in-process peer
 * (GL-T-01), child-JVM satellite processes (GL-T-02), and deterministic wall-clock wait helpers.
 */
trait FleetIntegration {

    private final List<FleetRuntime> startedPeers = new CopyOnWriteArrayList<>()
    private final List<SatelliteProcess> startedSatellites = new CopyOnWriteArrayList<>()

    /**
     * Starts a second in-process peer on {@code 127.0.0.1:0} joined to the running application's
     * group via its advertised seed address (GL-T-01).
     */
    FleetRuntime startSecondPeer(ApplicationContext ctx, String groupName = null, Collection<String> extraSpaces = []) {
        AgentSpacesProperties appProps = ctx.getBean(AgentSpacesProperties)
        PeerNode appNode = ctx.getBean(PeerNode)

        AgentSpacesProperties.Group groupCfg = resolveGroupConfig(appProps, groupName)
        String seed = resolveSeedAddress(appNode)

        Set<String> spaceNames = new LinkedHashSet<>()
        for (def sc : groupCfg.spaces) {
            spaceNames.add(sc.name)
        }
        if (extraSpaces != null) {
            spaceNames.addAll(extraSpaces)
        }

        String profile = appProps.security?.profile ?: 'dev-local'
        String founding = groupCfg.founding ?: "${groupCfg.name}-v1"

        FleetRuntime peer = Fleet.start {
            bind '127.0.0.1:0'
            security {
                delegate.profile profile
            }
            group(groupCfg.name) {
                delegate.founding founding
                if (seed != null) {
                    seeds seed
                }
                for (String sn : spaceNames) {
                    space(sn)
                }
            }
        }
        startedPeers.add(peer)
        peer
    }

    /**
     * Launches a Groovy 6 {@code FleetScript} satellite in a child JVM with the running spec's
     * seed address and security profile (GL-T-02, GL-Q-TST-02). Runs completely offline by
     * stripping {@code @Grab} directives and reusing the current test classpath.
     */
    SatelliteProcess satellite(ApplicationContext ctx,
                               Path scriptPath,
                               Map<String, String> extraEnv = Collections.emptyMap(),
                               String groupName = null) {
        AgentSpacesProperties appProps = ctx.getBean(AgentSpacesProperties)
        PeerNode appNode = ctx.getBean(PeerNode)
        AgentSpacesProperties.Group groupCfg = resolveGroupConfig(appProps, groupName)
        String seed = resolveSeedAddress(appNode)
        String profile = appProps.security?.profile ?: 'dev-local'
        String founding = groupCfg.founding ?: "${groupCfg.name}-v1"

        Map<String, String> env = new LinkedHashMap<>()
        if (seed != null) {
            env['AGENTSPACES_SEEDS'] = seed
        }
        env['AGENTSPACES_PROFILE'] = profile
        env['AGENTSPACES_FOUNDING'] = founding
        env['AGENTSPACES_PORT'] = '0'
        if (extraEnv != null) {
            env.putAll(extraEnv)
        }
        launchSatelliteScript(scriptPath, env)
    }

    /**
     * Launches a satellite script in a child JVM with an explicit environment map (useful for
     * testing missing-env-var exit status 2 or explicit seed addresses).
     */
    SatelliteProcess launchSatelliteScript(Path scriptPath, Map<String, String> env) {
        String raw = Files.readString(scriptPath, StandardCharsets.UTF_8)
        // Strip @Grab lines so child JVM runs offline against the current classpath (GL-Q-TST-02)
        String offlineScript = raw.readLines().collect { String line ->
            line.trim().startsWith('@Grab') ? "// stripped-offline: ${line}" : line
        }.join('\n')
        Path tempScript = Files.createTempFile('agentspaces-sat-', '.groovy')
        Files.writeString(tempScript, offlineScript, StandardCharsets.UTF_8)

        String javaBin = Path.of(System.getProperty('java.home'), 'bin', 'java').toString()
        String classpath = System.getProperty('java.class.path')

        ProcessBuilder pb = new ProcessBuilder(
                javaBin,
                '-cp', classpath,
                'groovy.ui.GroovyMain',
                tempScript.toAbsolutePath().toString()
        )
        pb.redirectErrorStream(true)
        pb.environment().remove('AGENTSPACES_SEEDS')
        pb.environment().remove('AGENTSPACES_PROFILE')
        pb.environment().remove('AGENTSPACES_FOUNDING')
        pb.environment().remove('AGENTSPACES_PORT')
        if (env != null) {
            env.each { String k, String v ->
                if (v == null) {
                    pb.environment().remove(k)
                } else {
                    pb.environment().put(k, v)
                }
            }
        }

        Process proc = pb.start()
        SatelliteProcess handle = new SatelliteProcess(proc, tempScript)
        startedSatellites.add(handle)
        handle
    }

    /**
     * Writes {@code entry} to {@code writeSpace} and waits until a matching {@code expectedType}
     * entry appears in {@code readSpace} within the wall-clock {@code timeout}.
     */
    <T> T writeAndAwait(Space writeSpace,
                        Object entry,
                        Space readSpace,
                        Class<T> expectedType,
                        Duration timeout = Duration.ofSeconds(10),
                        Predicate<T> matcher = null,
                        Duration writeLease = Duration.ofMinutes(2)) {
        writeSpace.write(entry, Lease.of(writeLease))
        awaitEntry(readSpace, expectedType, timeout, matcher)
    }

    /**
     * Waits until an entry of {@code expectedType} (optionally satisfying {@code matcher}) is
     * readable from {@code readSpace} within the wall-clock {@code timeout}.
     */
    <T> T awaitEntry(Space readSpace,
                     Class<T> expectedType,
                     Duration timeout = Duration.ofSeconds(10),
                     Predicate<T> matcher = null) {
        long deadlineNanos = System.nanoTime() + timeout.toNanos()
        Template<T> template = Template.of(expectedType)
        while (System.nanoTime() < deadlineNanos) {
            long remainingMs = Math.max(10L, (long) ((deadlineNanos - System.nanoTime()) / 1_000_000L))
            Duration step = Duration.ofMillis(Math.min(250L, remainingMs))
            Optional<T> found = readSpace.read(template, step)
            if (found.isPresent()) {
                T value = found.get()
                if (matcher == null || matcher.test(value)) {
                    return value
                }
                List<T> all = readSpace.readAll(template, 100)
                for (T candidate : all) {
                    if (matcher.test(candidate)) {
                        return candidate
                    }
                }
                Thread.sleep(Math.min(50L, remainingMs))
            }
        }
        throw new AssertionError(
                "Timed out after ${timeout} waiting for ${expectedType.simpleName} in space '${readSpace.name()}'")
    }

    /**
     * Polls {@code condition} until it returns truthy or the wall-clock {@code timeout} expires.
     */
    void awaitCondition(Duration timeout = Duration.ofSeconds(10), String description = 'condition', Closure<Boolean> condition) {
        long deadlineNanos = System.nanoTime() + timeout.toNanos()
        while (System.nanoTime() < deadlineNanos) {
            if (condition.call()) {
                return
            }
            Thread.sleep(50L)
        }
        throw new AssertionError("Timed out after ${timeout} waiting for ${description}")
    }

    /**
     * Closes every in-process peer and child-JVM satellite started during the spec.
     */
    void closeFleetPeers() {
        List<SatelliteProcess> sats = new ArrayList<>(startedSatellites)
        startedSatellites.clear()
        for (SatelliteProcess sat : sats) {
            sat.stopGracefully(Duration.ofSeconds(3))
        }
        List<FleetRuntime> copy = new ArrayList<>(startedPeers)
        startedPeers.clear()
        for (FleetRuntime peer : copy) {
            try {
                peer.close()
            } catch (Throwable ignored) {
            }
        }
    }

    static String seedAddressOf(ApplicationContext ctx) {
        resolveSeedAddress(ctx.getBean(PeerNode))
    }

    static String resolveSeedAddress(PeerNode node) {
        def endpoints = node.advertisedEndpoints()
        if (endpoints == null || endpoints.isEmpty()) {
            return null
        }
        endpoints.first().address()
    }

    private static AgentSpacesProperties.Group resolveGroupConfig(AgentSpacesProperties props, String groupName) {
        if (props.groups == null || props.groups.isEmpty()) {
            throw new IllegalStateException('No agentspaces.groups configured in ApplicationContext')
        }
        if (groupName == null || groupName.isBlank()) {
            return props.groups.first()
        }
        def found = props.groups.find { it.name == groupName }
        if (found == null) {
            throw new IllegalArgumentException("Group '${groupName}' not found in agentspaces.groups: ${props.groups*.name}")
        }
        found
    }

    /**
     * Handle for a child-JVM satellite process launched via {@link #satellite}.
     */
    static final class SatelliteProcess implements AutoCloseable {
        final Process process
        final Path tempScript
        private final StringBuffer outputBuffer = new StringBuffer()
        private final Thread readerThread

        SatelliteProcess(Process process, Path tempScript) {
            this.process = process
            this.tempScript = tempScript
            this.readerThread = Thread.ofVirtual().name("sat-log-${process.pid()}").start {
                try (BufferedReader br = new BufferedReader(new InputStreamReader(process.inputStream, StandardCharsets.UTF_8))) {
                    String line
                    while ((line = br.readLine()) != null) {
                        outputBuffer.append(line).append('\n')
                    }
                } catch (Throwable ignored) {
                }
            }
        }

        long pid() {
            process.pid()
        }

        boolean isAlive() {
            process.isAlive()
        }

        String output() {
            outputBuffer.toString()
        }

        int waitForExit(Duration timeout = Duration.ofSeconds(10)) {
            boolean exited = process.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS)
            if (!exited) {
                throw new AssertionError("Satellite pid=${pid()} did not exit within ${timeout}. Output:\n${output()}")
            }
            try {
                readerThread.join(1000L)
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt()
            }
            process.exitValue()
        }

        void stopGracefully(Duration wait = Duration.ofSeconds(5)) {
            if (process.isAlive()) {
                process.destroy()
                if (!process.waitFor(wait.toMillis(), TimeUnit.MILLISECONDS)) {
                    process.destroyForcibly()
                    process.waitFor(2, TimeUnit.SECONDS)
                }
            }
            cleanupTemp()
        }

        void killForcibly() {
            if (process.isAlive()) {
                process.destroyForcibly()
                process.waitFor(5, TimeUnit.SECONDS)
            }
            cleanupTemp()
        }

        private void cleanupTemp() {
            if (tempScript != null) {
                try {
                    Files.deleteIfExists(tempScript)
                } catch (Throwable ignored) {
                }
            }
        }

        @Override
        void close() {
            stopGracefully()
        }
    }
}
