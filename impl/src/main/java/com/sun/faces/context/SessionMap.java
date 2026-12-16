/*
 * Copyright (c) 1997, 2020 Oracle and/or its affiliates. All rights reserved.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v. 2.0, which is available at
 * http://www.eclipse.org/legal/epl-2.0.
 *
 * This Source Code may also be made available under the following Secondary
 * Licenses when the conditions for such availability set forth in the
 * Eclipse Public License v. 2.0 are satisfied: GNU General Public License,
 * version 2 with the GNU Classpath Exception, which is available at
 * https://www.gnu.org/software/classpath/license.html.
 *
 * SPDX-License-Identifier: EPL-2.0 OR GPL-2.0 WITH Classpath-exception-2.0
 */

package com.sun.faces.context;

import java.io.Serializable;
import java.util.Collections;
import java.util.Enumeration;
import java.util.Iterator;
import java.util.Map;
import java.util.function.Function;
import java.util.logging.Level;
import java.util.logging.Logger;

import com.sun.faces.util.FacesLogger;
import com.sun.faces.util.Util;

import jakarta.faces.application.ProjectStage;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;

/**
 * @see jakarta.faces.context.ExternalContext#getSessionMap()
 */
public class SessionMap extends BaseContextMap<Object> {

    private static final Logger LOGGER = FacesLogger.APPLICATION.getLogger();
    private static final String MUTEX = SessionMap.class.getName()+".MUTEX";

    private final HttpServletRequest request;
    private final ProjectStage stage;

    // ------------------------------------------------------------ Constructors

    public SessionMap(HttpServletRequest request, ProjectStage stage) {
        this.request = request;
        this.stage = stage;
    }

    // -------------------------------------------------------- Methods from Map

    @Override
    public void clear() {
        HttpSession session = getSessionIfExists();
        if (session != null) {
            try {
                for (Enumeration<String> e = session.getAttributeNames(); e.hasMoreElements(); ) {
                    String name = e.nextElement();
                    session.removeAttribute(name);
                }
            }
            // expired in the meantime, end of the story
            catch (IllegalStateException ignored) {}
        }
    }

    // Supported by maps if overridden
    @Override
    public void putAll(Map<? extends String, ?> map) {
        HttpSession session = getSessionOrCreate();
        for (Map.Entry<? extends String, ?> entry : map.entrySet()) {
            String key = entry.getKey();
            if (key != null) {
                Object value = entry.getValue();
                session.setAttribute(key, value);

                // Development warning
                if (ProjectStage.Development.equals(stage) && !(value instanceof Serializable)) {
                    if (LOGGER.isLoggable(Level.WARNING)) {
                        LOGGER.log(Level.WARNING, "faces.context.extcontext.sessionmap.nonserializable", new Object[]{key, value.getClass().getName()});
                    }
                }
            }
        }
    }

    @Override
    public Object get(Object key) {
        Util.notNull("key", key);
        return getAttribute(getSessionIfExists(), key);
    }

    @Override
    public Object put(String key, Object value) {
        Util.notNull("key", key);
        HttpSession session = getSessionOrCreate();
        Object currentValue = session.getAttribute(key);
        if (value != null && ProjectStage.Development.equals(stage) && !(value instanceof Serializable)) {
            if (LOGGER.isLoggable(Level.WARNING)) {
                LOGGER.log(Level.WARNING, "faces.context.extcontext.sessionmap.nonserializable", new Object[] { key, value.getClass().getName() });
            }
        }

        // set the value only if the currentValue is null or not the exact same object
        final boolean doSet = currentValue == null || currentValue != value;

        if (doSet) {
            session.setAttribute(key, value);
        }
        return currentValue;
    }

    @Override
    public Object remove(Object key) {
        if (key == null) {
            return null;
        }
        return removeAttribute(getSessionIfExists(), key);
    }

    @Override
    public boolean containsKey(Object key) {
        return getAttribute(getSessionIfExists(), key) != null;
    }

    /**
     * Atomic with respect to the other invocations of {@link #putIfAbsent(String, Object)} and
     * {@link #computeIfAbsent(String, Function)} on the session map of the same session: the check and the put happen
     * while holding the session mutex, see {@link #getMutex(Object)}. The default {@link Map} implementation is a plain
     * check-then-act. Creates the session if it does not exist yet and the value has to be put, as {@link #put(String, Object)} does.
     */
    @Override
    public Object putIfAbsent(String key, Object value) {
        Util.notNull("key", key);
        Object current = getAttribute(getSessionIfExists(), key);        // fast path: no lock and no session creation once the value exists
        if (current != null) {
            return current;
        }
        HttpSession session = getSessionOrCreate();
        synchronized (getMutex(session)) {                                // the same mutex every session scoped manager of Mojarra already uses
            current = getAttribute(session, key);                         // double check under lock
            if (current == null) {
                put(key, value);                                          // put: keeps the non serializable warning in Development stage
            }
            return current;
        }
    }

    /**
     * Atomic with respect to the other invocations of {@link #putIfAbsent(String, Object)} and
     * {@link #computeIfAbsent(String, Function)} on the session map of the same session, see
     * {@link #putIfAbsent(String, Object)}. The mapping function runs while holding the session mutex: it may read or
     * write other keys of this map (the lock is reentrant), but it must not block on another thread which needs this
     * mutex. The session is created only when the value has to be computed.
     */
    @Override
    public Object computeIfAbsent(String key, Function<? super String, ?> mappingFunction) {
        Util.notNull("key", key);
        Util.notNull("mappingFunction", mappingFunction);
        Object current = getAttribute(getSessionIfExists(), key);        // fast path: no lock and no session creation once the value exists
        if (current != null) {
            return current;
        }
        HttpSession session = getSessionOrCreate();
        synchronized (getMutex(session)) {
            current = getAttribute(session, key);                         // double check under lock
            if (current == null) {
                current = mappingFunction.apply(key);
                if (current != null) {                                    // as per Map contract: a null result records no mapping
                    put(key, current);
                }
            }
            return current;
        }
    }

    /**
     * Atomic with respect to the other invocations of {@link #putIfAbsent(String, Object)} and
     * {@link #computeIfAbsent(String, Function)} on the session map of the same session, as the check and the put happen
     * while holding the session mutex, see {@link #getMutex(Object)}. The default implementation of {@link Map} is a plain
     * check-then-act. Creates the session if it does not exist yet and the value has to be put, as {@link #put(String, Object)} does.
     */
    @Override
    public Object putIfAbsent(String key, Object value) {
        Util.notNull("key", key);
        Object current = get(key);
        if (current != null) {
            return current;
        }
        HttpSession session = getSession(true);
        synchronized (getMutex(session)) {
            current = session.getAttribute(key);
            if (current == null) {
                put(key, value);
            }
            return current;
        }
    }

    /**
     * Atomic with respect to the other invocations of {@link #putIfAbsent(String, Object)} and
     * {@link #computeIfAbsent(String, Function)} on the session map of the same session, as the check and the put happen
     * while holding the session mutex, see {@link #getMutex(Object)}. The mapping function is invoked while holding that
     * mutex: it may access other keys of this map, but it must not wait for another thread which needs that mutex. The
     * session is created only when the value has to be computed.
     */
    @Override
    public Object computeIfAbsent(String key, Function<? super String, ?> mappingFunction) {
        Util.notNull("key", key);
        Util.notNull("mappingFunction", mappingFunction);
        Object current = get(key);
        if (current != null) {
            return current;
        }
        HttpSession session = getSession(true);
        synchronized (getMutex(session)) {
            current = session.getAttribute(key);
            if (current == null) {
                current = mappingFunction.apply(key);
                if (current != null) {
                    put(key, current);
                }
            }
            return current;
        }
    }

    @Override
    public boolean equals(Object obj) {
        return obj instanceof SessionMap && super.equals(obj);
    }

    @Override
    public int hashCode() {
        HttpSession session = getSessionIfExists();

        if (session != null) {
            try {
                int hashCode = 7 * session.hashCode();

                for (Map.Entry<String, Object> stringObjectEntry : entrySet()) {
                    hashCode += stringObjectEntry.hashCode();
                }

                return hashCode;
            }
            // expired in the meantime, end of the story
            catch (IllegalStateException ignored){}
        }

        return super.hashCode();
    }

    // --------------------------------------------- Methods from BaseContextMap

    @Override
    protected Iterator<Map.Entry<String, Object>> getEntryIterator() {
        HttpSession session = getSessionIfExists();
        if (session != null) {
            try {
                return new EntryIterator(session.getAttributeNames());
            }
            // expired in the meantime, end of the story
            catch (IllegalStateException ignored){}
        }

        return Collections.emptyIterator();
    }

    @Override
    protected Iterator<String> getKeyIterator() {
        HttpSession session = getSessionIfExists();
        if (session != null) {
            try {
                return new KeyIterator(session.getAttributeNames());
            }
            // expired in the meantime, end of the story
            catch (IllegalStateException ignored) {}
        }

        return Collections.emptyIterator();
    }

    @Override
    protected Iterator<Object> getValueIterator() {
        HttpSession session = getSessionIfExists();
        if (session != null) {
            try {
                return new ValueIterator(session.getAttributeNames());
            }
            // expired in the meantime, end of the story
            catch (IllegalStateException ignored) {}
        }

        return Collections.emptyIterator();
    }

    // --------------------------------------------------------- Private Methods

    private HttpSession getSessionIfExists() {
        return getSession(false);
    }

    private HttpSession getSessionOrCreate() {
        return getSession(true);
    }

    protected HttpSession getSession(boolean createNew) {
        return request.getSession(createNew);
    }

    // ----------------------------------------------------------- Session Mutex

    // PENDING: to be used when the session is null or invalidated during getMutex access
    private static final Object shared_mutex = new Object();

    public static void createMutex(HttpSession session) {
        session.setAttribute(MUTEX, new Object());
    }

    /**
     * Retrieve and return an Object from Session
     * that can be used as a mutex to synchronize operations between threads
     * <p>
     * NOTE: this method must never return a null value otherwise
     * it will cause a {@link NullPointerException}
     * in the synchronized block that is using the mutex.
     */
    public static Object getMutex(Object session) {
        if ( session == null ) return shared_mutex;             // to avoid NPE in synchronized blocks
        if ( session instanceof HttpSession httpSession ) {
            try {
                final Object mutex = httpSession.getAttribute(MUTEX);
                // if the mutex was removed in the meantime -> return the shared_mutex...?
                if ( mutex == null ) {
                    LOGGER.fine("getMutex(session) is returning a shared mutex because the Mutex attribute has been removed from session in the meantime");
                    return shared_mutex;
                }
                return mutex;
            }
            catch (IllegalStateException expired) {
                LOGGER.fine("getMutex(session) is returning a shared mutex because the session has been invalidated in the meantime");
                return shared_mutex;
            }
        }
        // it the session was not an HttpSession, return the shared mutex, which is the case? (Portlet?)
        LOGGER.fine("getMutex(session): session it's not an HttpSession. returning the shared lock as a mutex object");
        return shared_mutex;
    }

    // do we really need to remove the mutex from session?
    // this could create a race condition and / or a NPE in synchronized block calling getMutex
    public static void removeMutex(HttpSession session) {
        removeAttribute(session, MUTEX);
    }

    // ------------------------------------------------------------------- Utils

    private static Object getAttribute(HttpSession session, Object key) {
        if (session == null) {
            return null;
        }
        try {
            return session.getAttribute(key.toString());
        }
        // expired in the meantime, end of the story
        catch (IllegalStateException ignored) {}

        return null;
    }

    private static Object removeAttribute(HttpSession session, Object key) {
        if (session == null) {
            return null;
        }

        String keyString = key.toString();
        try {
            Object currentValue = session.getAttribute(keyString);
            session.removeAttribute(keyString);
            return currentValue;
        }
        // expired in the meantime, end of the story
        catch (IllegalStateException ignored) {}

        return null;
    }

} // END SessionMap
