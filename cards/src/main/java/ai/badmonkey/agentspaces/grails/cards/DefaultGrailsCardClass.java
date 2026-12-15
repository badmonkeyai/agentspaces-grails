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
package ai.badmonkey.agentspaces.grails.cards;

import grails.core.DefaultGrailsClass;

/**
 * Default {@link GrailsCardClass} descriptor for {@code *Card} artefacts.
 *
 * <p>Implemented in Java to avoid Groovy 6 {@code AbstractGrailsClass.getMetaClass()} recursion
 * on {@code GroovyObject} subclasses.
 */
public class DefaultGrailsCardClass extends DefaultGrailsClass implements GrailsCardClass {

    public DefaultGrailsCardClass(Class<?> clazz) {
        super(clazz, "Card");
    }
}
