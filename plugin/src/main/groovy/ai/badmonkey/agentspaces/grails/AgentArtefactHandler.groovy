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

import grails.core.ArtefactHandlerAdapter
import org.codehaus.groovy.ast.ClassNode

import java.lang.reflect.Modifier

/**
 * Recognizes {@code grails-app/agents/*Agent.groovy} classes as Grails {@code Agent} artefacts (GL-A-01).
 */
class AgentArtefactHandler extends ArtefactHandlerAdapter {

    static final String TYPE = 'Agent'
    static final String SUFFIX = 'Agent'

    AgentArtefactHandler() {
        super(TYPE, GrailsAgentClass, DefaultGrailsAgentClass, SUFFIX, false)
    }

    @Override
    String getPluginName() {
        'agentspaces'
    }

    @Override
    boolean isArtefactClass(Class clazz) {
        if (clazz == null) {
            return false
        }
        int mods = clazz.modifiers
        if (Modifier.isAbstract(mods) || Modifier.isInterface(mods)) {
            return false
        }
        isAgentClassName(clazz.name)
    }

    @Override
    protected boolean isValidArtefactClassNode(ClassNode classNode, int modifiers) {
        classNode != null && !Modifier.isAbstract(modifiers) && !Modifier.isInterface(modifiers) &&
                isAgentClassName(classNode.name)
    }

    static boolean isAgentClassName(String className) {
        className != null && className.endsWith(SUFFIX) && className.length() > SUFFIX.length()
    }
}
