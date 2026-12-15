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

import ai.badmonkey.agentspaces.api.ad.ModelCard
import ai.badmonkey.agentspaces.api.space.Lease
import ai.badmonkey.agentspaces.api.space.Space
import ai.badmonkey.agentspaces.api.space.TakenEntry
import ai.badmonkey.agentspaces.api.space.Template
import ai.badmonkey.agentspaces.common.id.GroupId
import ai.badmonkey.agentspaces.discovery.DiscoveryService
import ai.badmonkey.agentspaces.discovery.ModelCardPublisher
import ai.badmonkey.agentspaces.identity.PeerIdentity
import groovy.transform.CompileStatic
import org.slf4j.Logger
import org.slf4j.LoggerFactory

import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.lang.reflect.RecordComponent
import java.time.Duration
import java.time.InstantSource
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Validates, publishes, and serves ModelCard artefacts declaring
 * {@code static card = [kind: 'model', ...]} with one {@code predict(Req) Resp} method over
 * Java records carrying a {@code String requestId} component (GL-D-04, GL-D-15).
 */
@CompileStatic
final class ModelCards {

    private static final Logger LOG = LoggerFactory.getLogger(ModelCards)

    private ModelCards() {}

    static boolean isModelCardClass(Class<?> clazz) {
        Map<String, Object> meta = GrailsCardDeclarationReader.readStaticMap(clazz, 'card')
        'model'.equalsIgnoreCase(String.valueOf(meta.get('kind')))
    }

    /**
     * Validates a ModelCard artefact class without advertising it (§3.12 Step 1, GL-D-04).
     */
    static ModelSpec validate(Class<?> clazz) {
        Map<String, Object> meta = GrailsCardDeclarationReader.readStaticMap(clazz, 'card')
        if (!'model'.equalsIgnoreCase(String.valueOf(meta.get('kind')))) {
            throw new IllegalArgumentException("Class ${clazz.name} does not declare static card = [kind: 'model', ...]")
        }
        String name = meta.get('name') != null
                ? String.valueOf(meta.get('name')).trim()
                : CardArtefactHandler.defaultSourceName(clazz)
        if (CardSettings.RESERVED_NAMES.contains(name)) {
            throw new IllegalArgumentException("ModelCard ${clazz.name} uses reserved name '${name}'")
        }
        String version = GrailsCardDeclarationReader.readStaticString(clazz, 'version')
                ?: (meta.get('version') != null ? String.valueOf(meta.get('version')) : '1')
        String engine = meta.get('engine') != null ? String.valueOf(meta.get('engine')).trim() : 'provider'
        String modality = meta.get('modality') != null ? String.valueOf(meta.get('modality')).trim() : 'text'
        String spaceName = meta.get('space') != null ? String.valueOf(meta.get('space')).trim() : 'data'
        Duration ttl = meta.get('ttl') != null
                ? GrailsCardDeclarationReader.parseDuration(String.valueOf(meta.get('ttl')), "ModelCard ${clazz.name} ttl")
                : ModelCardPublisher.DEFAULT_TTL

        List<String> tasks = extractTasks(clazz, meta)
        for (String t : tasks) {
            if (!ModelCard.TASKS.contains(t)) {
                throw new IllegalArgumentException(
                        "ModelCard ${clazz.name} declares unsupported task '${t}'; allowed ModelCard.TASKS are ${ModelCard.TASKS} (GL-D-04)")
            }
        }

        List<Method> predicts = new ArrayList<>()
        for (Method m : clazz.declaredMethods) {
            if (m.name == 'predict' && !Modifier.isStatic(m.modifiers) && !m.isSynthetic() && !m.isBridge()) {
                predicts.add(m)
            }
        }
        if (predicts.size() != 1) {
            throw new IllegalArgumentException(
                    "ModelCard ${clazz.name} must declare exactly one predict(Request) Response method; found ${predicts.size()} (GL-D-04)")
        }
        Method predict = predicts.get(0)
        if (predict.parameterCount != 1) {
            throw new IllegalArgumentException(
                    "ModelCard ${clazz.name}#predict must accept exactly one request record parameter (GL-D-04)")
        }
        Class<?> reqType = predict.parameterTypes[0]
        Class<?> respType = predict.returnType
        requireRecordWithRequestId(clazz, reqType, 'request')
        requireRecordWithRequestId(clazz, respType, 'response')

        new ModelSpec(clazz, name, version, tasks, modality, engine, spaceName, ttl, predict, reqType, respType)
    }

    private static List<String> extractTasks(Class<?> clazz, Map<String, Object> meta) {
        List<String> out = new ArrayList<>()
        Object multi = meta.get('tasks')
        if (multi instanceof Collection) {
            for (Object o : (Collection<?>) multi) {
                out.add(String.valueOf(o).trim())
            }
        }
        Object single = meta.get('task')
        if (single != null && !String.valueOf(single).isBlank()) {
            out.add(String.valueOf(single).trim())
        }
        if (out.isEmpty()) {
            throw new IllegalArgumentException(
                    "ModelCard ${clazz.name} must declare task: or tasks: from ${ModelCard.TASKS} (GL-D-04)")
        }
        out
    }

    private static void requireRecordWithRequestId(Class<?> cardClass, Class<?> recordType, String role) {
        if (recordType == null || !recordType.isRecord()) {
            throw new IllegalArgumentException(
                    "ModelCard ${cardClass.name}#predict ${role} type ${recordType?.name} must be a Java record carrying String requestId (GL-D-04)")
        }
        boolean found = false
        for (RecordComponent rc : recordType.recordComponents) {
            if (rc.name == 'requestId' && rc.type == String) {
                found = true
                break
            }
        }
        if (!found) {
            throw new IllegalArgumentException(
                    "ModelCard ${cardClass.name}#predict ${role} record ${recordType.name} is missing a 'String requestId' component (GL-D-04)")
        }
    }

    /**
     * Starts publishing the {@link ModelCard} and serving {@code predict} over the request space.
     */
    static RunningModel start(ModelSpec spec,
                              Object bean,
                              PeerIdentity identity,
                              GroupId groupId,
                              DiscoveryService discovery,
                              Space requestSpace,
                              InstantSource clock) {
        ModelCardPublisher.Details details = new ModelCardPublisher.Details(
                spec.tasks, spec.version, spec.modality, '', spec.engine, Map.of('requestSpace', spec.spaceName))
        ModelCardPublisher publisher = new ModelCardPublisher(
                identity, groupId, discovery, List.of(spec.name), details, spec.ttl, clock)
        publisher.publish()
        RunningModel running = new RunningModel(spec, bean, publisher, requestSpace)
        running.startLoop()
        running
    }

    @CompileStatic
    static final class ModelSpec {
        final Class<?> cardClass
        final String name
        final String version
        final List<String> tasks
        final String modality
        final String engine
        final String spaceName
        final Duration ttl
        final Method predictMethod
        final Class<?> requestType
        final Class<?> responseType

        ModelSpec(Class<?> cardClass, String name, String version, List<String> tasks, String modality,
                  String engine, String spaceName, Duration ttl, Method predictMethod,
                  Class<?> requestType, Class<?> responseType) {
            this.cardClass = cardClass
            this.name = name
            this.version = version
            this.tasks = List.copyOf(tasks)
            this.modality = modality
            this.engine = engine
            this.spaceName = spaceName
            this.ttl = ttl
            this.predictMethod = predictMethod
            this.requestType = requestType
            this.responseType = responseType
        }

        String digestInput() {
            "model:${name}:${version}:${tasks}:${modality}:${engine}:${spaceName}:${requestType.name}:${responseType.name}"
        }
    }

    @CompileStatic
    static final class RunningModel implements AutoCloseable {
        final ModelSpec spec
        final Object bean
        final ModelCardPublisher publisher
        final Space requestSpace
        private final AtomicBoolean active = new AtomicBoolean(false)
        private volatile Thread worker

        RunningModel(ModelSpec spec, Object bean, ModelCardPublisher publisher, Space requestSpace) {
            this.spec = spec
            this.bean = bean
            this.publisher = publisher
            this.requestSpace = requestSpace
        }

        @SuppressWarnings('unchecked')
        void startLoop() {
            if (!active.compareAndSet(false, true)) {
                return
            }
            spec.predictMethod.setAccessible(true)
            Template<Object> template = (Template<Object>) Template.of(spec.requestType)
            worker = Thread.ofVirtual().name("model-card-${spec.name}").start {
                while (active.get() && !Thread.currentThread().isInterrupted()) {
                    try {
                        Optional<TakenEntry<Object>> opt = requestSpace.take(template, Lease.of(Duration.ofSeconds(60)), Duration.ofMillis(250))
                        if (opt.isPresent()) {
                            TakenEntry<Object> taken = opt.get()
                            try {
                                Object response = spec.predictMethod.invoke(bean, taken.entry())
                                if (response != null) {
                                    requestSpace.complete(taken, response, Lease.of(Duration.ofMinutes(5)))
                                } else {
                                    requestSpace.complete(taken)
                                }
                            } catch (Throwable t) {
                                LOG.warn("ModelCard '{}' predict failed; take lease will lapse: {}", spec.name, t.message)
                            }
                        }
                    } catch (Throwable t) {
                        if (active.get()) {
                            LOG.debug("ModelCard '{}' take loop error: {}", spec.name, t.message)
                        }
                    }
                }
            }
        }

        void renew() {
            if (active.get()) {
                publisher.publish()
            }
        }

        @Override
        void close() {
            active.set(false)
            Thread t = worker
            worker = null
            if (t != null) {
                t.interrupt()
            }
            try {
                publisher.close()
            } catch (Throwable ignored) {
            }
        }
    }
}
