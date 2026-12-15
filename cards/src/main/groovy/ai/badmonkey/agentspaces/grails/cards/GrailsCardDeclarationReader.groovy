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
import ai.badmonkey.agentspaces.connect.annotation.AssetOperation
import ai.badmonkey.agentspaces.connect.annotation.AssetQuery
import ai.badmonkey.agentspaces.connect.annotation.AssetSource
import ai.badmonkey.agentspaces.connect.annotation.Assets
import ai.badmonkey.agentspaces.connect.annotation.Changes
import ai.badmonkey.agentspaces.connect.annotation.InvocationId
import ai.badmonkey.agentspaces.connect.annotation.Limit
import ai.badmonkey.agentspaces.connect.annotation.Param
import ai.badmonkey.agentspaces.connect.annotation.Params
import ai.badmonkey.agentspaces.connect.annotation.Requester
import ai.badmonkey.agentspaces.connect.spi.AssetDeclaration
import ai.badmonkey.agentspaces.connect.spi.AssetDeclarationReader
import groovy.transform.CompileStatic

import java.lang.reflect.Field
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.lang.reflect.Parameter
import java.time.Duration
import java.time.format.DateTimeParseException

/**
 * {@link AssetDeclarationReader} discovered via {@link ServiceLoader} that turns a Grails
 * {@code *Card} artefact carrying {@code @AssetQuery}/{@code @AssetOperation} methods into an
 * {@link AssetDeclaration} using Grails conventions (GL-D-03, §3.11).
 *
 * <p>Conventions:
 * <ul>
 *   <li>Source name: {@code static card = [name: '...']} or class name minus {@code Card} in kebab-case</li>
 *   <li>Description: {@code static description = '...'} (appending {@code (v<version>)} when {@code static version} is declared)</li>
 *   <li>Freshness / TTL: {@code static card = [freshness: '5m', ttl: '15m']} (defaults matching {@code @AssetSource}: 5m / 15m)</li>
 * </ul>
 */
@CompileStatic
class GrailsCardDeclarationReader implements AssetDeclarationReader {

    static final Duration DEFAULT_FRESHNESS = Duration.ofMinutes(5)
    static final Duration DEFAULT_TTL = Duration.ofMinutes(15)

    @Override
    int order() {
        10 // Run right after built-in AnnotationAssetReader (0) so @AssetSource classes still work natively
    }

    @Override
    Optional<AssetDeclaration> read(Class<?> userClass) {
        if (userClass == null || userClass.isAnnotationPresent(AssetSource)) {
            return Optional.empty()
        }
        Map<String, Object> cardMeta = readStaticMap(userClass, 'card')
        if ('model'.equalsIgnoreCase(String.valueOf(cardMeta.get('kind')))) {
            return Optional.empty()
        }

        List<AssetDeclaration.Query> queries = new ArrayList<>()
        List<AssetDeclaration.Operation> operations = new ArrayList<>()
        Method assetsMethod = null
        Method changesMethod = null

        for (Method m : declaredCandidateMethods(userClass)) {
            AssetQuery q = m.getAnnotation(AssetQuery)
            AssetOperation o = m.getAnnotation(AssetOperation)
            boolean a = m.isAnnotationPresent(Assets)
            boolean c = m.isAnnotationPresent(Changes)
            int marks = (q != null ? 1 : 0) + (o != null ? 1 : 0) + (a ? 1 : 0) + (c ? 1 : 0)
            if (marks == 0) {
                continue
            }
            if (marks > 1) {
                throw new IllegalArgumentException("${where(m)} carries more than one of @AssetQuery, @AssetOperation, @Assets, @Changes")
            }
            if (Modifier.isStatic(m.modifiers)) {
                throw new IllegalArgumentException("${where(m)} is static; a card method belongs to the card instance")
            }
            if (q != null) {
                Duration qFresh = q.freshness().isBlank() ? null : parseDuration(q.freshness(), "@AssetQuery freshness on ${where(m)}")
                queries.add(new AssetDeclaration.Query(
                        m, q.name(), q.description(), q.shape(), q.uri(), qFresh, q.maxRows(),
                        readParameters(m), q.typed(), q.schema(), q.key()))
            } else if (o != null) {
                operations.add(new AssetDeclaration.Operation(
                        m, o.asset(), o.name(), o.description(), o.effects(), o.hitl(),
                        readParameters(m)))
            } else if (a) {
                if (assetsMethod != null) {
                    throw new IllegalArgumentException("${where(m)}: a card has at most one @Assets method")
                }
                assetsMethod = m
            } else {
                if (changesMethod != null) {
                    throw new IllegalArgumentException("${where(m)}: a card has at most one @Changes method")
                }
                changesMethod = m
            }
        }

        if (queries.isEmpty() && operations.isEmpty() && assetsMethod == null) {
            return Optional.empty()
        }

        String sourceName = cardMeta.get('name') != null
                ? String.valueOf(cardMeta.get('name')).trim()
                : CardArtefactHandler.defaultSourceName(userClass)
        if (CardSettings.RESERVED_NAMES.contains(sourceName)) {
            throw new IllegalArgumentException(
                    "Card ${userClass.name} uses reserved card name '${sourceName}'; reserved names are ${CardSettings.RESERVED_NAMES}")
        }

        String version = readStaticString(userClass, 'version') ?: (cardMeta.get('version') != null ? String.valueOf(cardMeta.get('version')) : '1')
        String rawDesc = readStaticString(userClass, 'description') ?: (cardMeta.get('description') != null ? String.valueOf(cardMeta.get('description')) : '')
        String fullDesc = rawDesc.isBlank() ? "v${version}" : "${rawDesc} (v${version})"

        Duration freshness = cardMeta.get('freshness') != null
                ? parseDuration(String.valueOf(cardMeta.get('freshness')), "static card.freshness on ${userClass.name}")
                : DEFAULT_FRESHNESS
        Duration ttl = cardMeta.get('ttl') != null
                ? parseDuration(String.valueOf(cardMeta.get('ttl')), "static card.ttl on ${userClass.name}")
                : DEFAULT_TTL

        AssetDeclaration.Source src = new AssetDeclaration.Source(sourceName, fullDesc, freshness, ttl)
        Optional.of(new AssetDeclaration(src, queries, operations, assetsMethod, changesMethod))
    }

    private static List<Method> declaredCandidateMethods(Class<?> type) {
        List<Method> out = new ArrayList<>()
        for (Method m : type.methods) {
            if (m.declaringClass == Object || m.isBridge() || m.isSynthetic()) {
                continue
            }
            if (m.name.startsWith('$tt__')) {
                continue
            }
            out.add(m)
        }
        out.sort { Method a, Method b -> a.name <=> b.name }
        out
    }

    private static List<AssetDeclaration.Parameter> readParameters(Method m) {
        List<AssetDeclaration.Parameter> out = new ArrayList<>()
        for (Parameter p : m.parameters) {
            Param param = p.getAnnotation(Param)
            boolean isParams = p.isAnnotationPresent(Params)
            boolean isLimit = p.isAnnotationPresent(Limit)
            boolean isInvId = p.isAnnotationPresent(InvocationId)
            boolean isReq = p.isAnnotationPresent(Requester)
            int count = (param != null ? 1 : 0) + (isParams ? 1 : 0) + (isLimit ? 1 : 0) + (isInvId ? 1 : 0) + (isReq ? 1 : 0)
            if (count != 1) {
                throw new IllegalArgumentException(
                        "${where(m)} parameter '${p.name}' must carry exactly one of @Param, @Params, @Limit, @InvocationId, @Requester")
            }
            if (param != null) {
                out.add(new AssetDeclaration.Parameter(AssetDeclaration.Kind.PARAM, param.value(), param.required(), p.parameterizedType))
            } else if (isParams) {
                out.add(new AssetDeclaration.Parameter(AssetDeclaration.Kind.PARAMS, '', false, p.parameterizedType))
            } else if (isLimit) {
                out.add(new AssetDeclaration.Parameter(AssetDeclaration.Kind.LIMIT, '', false, p.parameterizedType))
            } else if (isInvId) {
                out.add(new AssetDeclaration.Parameter(AssetDeclaration.Kind.INVOCATION_ID, '', false, p.parameterizedType))
            } else {
                out.add(new AssetDeclaration.Parameter(AssetDeclaration.Kind.REQUESTER, '', false, p.parameterizedType))
            }
        }
        out
    }

    static Duration parseDuration(String text, String context) {
        try {
            return Durations.parse(text.trim())
        } catch (IllegalArgumentException e) {
            try {
                return Duration.parse(text.trim())
            } catch (DateTimeParseException ignored) {
                throw new IllegalArgumentException("Invalid duration '${text}' in ${context}: ${e.message}", e)
            }
        }
    }

    @SuppressWarnings('unchecked')
    static Map<String, Object> readStaticMap(Class<?> type, String fieldName) {
        Object val = readStaticProperty(type, fieldName)
        if (val instanceof Map) {
            Map<String, Object> copy = new LinkedHashMap<>()
            ((Map) val).each { k, v -> copy.put(String.valueOf(k), v) }
            return copy
        }
        Collections.emptyMap()
    }

    static String readStaticString(Class<?> type, String fieldName) {
        Object val = readStaticProperty(type, fieldName)
        val == null ? null : String.valueOf(val)
    }

    static List<String> readStaticStringList(Class<?> type, String fieldName) {
        Object val = readStaticProperty(type, fieldName)
        if (val instanceof Collection) {
            return ((Collection<?>) val).collect { String.valueOf(it) }
        }
        Collections.emptyList()
    }

    static Object readStaticProperty(Class<?> type, String fieldName) {
        String getter = 'get' + Character.toUpperCase(fieldName.charAt(0)) + fieldName.substring(1)
        try {
            Method m = type.getMethod(getter)
            if (Modifier.isStatic(m.modifiers)) {
                return m.invoke(null)
            }
        } catch (NoSuchMethodException ignored) {
        } catch (Throwable ignored) {
        }
        try {
            Field f = type.getDeclaredField(fieldName)
            if (Modifier.isStatic(f.modifiers)) {
                f.setAccessible(true)
                return f.get(null)
            }
        } catch (NoSuchFieldException ignored) {
        } catch (Throwable ignored) {
        }
        null
    }

    private static String where(Method m) {
        "${m.declaringClass.name}#${m.name}"
    }
}
