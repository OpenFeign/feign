/*
 * Copyright © 2012 The Feign Authors (feign@commonhaus.dev)
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package feign.querymap;

import feign.Param;
import feign.QueryMapEncoder;
import feign.codec.EncodeException;
import java.beans.IntrospectionException;
import java.beans.Introspector;
import java.beans.PropertyDescriptor;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.*;

/**
 * the query map will be generated using java beans accessible getter property as query parameter
 * names.
 *
 * <p>eg: "/uri?name={name}&number={number}"
 *
 * <p>order of included query parameters not guaranteed, and as usual, if any value is null, it will
 * be left out
 */
public class BeanQueryMapEncoder implements QueryMapEncoder {
  private final Map<Class<?>, ObjectParamMetadata> classToMetadata =
      new HashMap<Class<?>, ObjectParamMetadata>();

  @Override
  public Map<String, Object> encode(Object object) throws EncodeException {
    if (object == null) {
      return Collections.emptyMap();
    }
    try {
      ObjectParamMetadata metadata = getMetadata(object.getClass());
      Map<String, Object> propertyNameToValue = new HashMap<String, Object>();
      for (PropertyDescriptor pd : metadata.objectProperties) {
        Method method = pd.getReadMethod();
        Object value = method.invoke(object);
        if (value != null && value != object) {
          Param alias = method.getAnnotation(Param.class);
          String name = alias != null && !alias.value().isEmpty() ? alias.value() : pd.getName();
          Object expanded = expand(metadata.propertyToExpander.get(pd), value);
          if (expanded != null) {
            propertyNameToValue.put(name, expanded);
          }
        }
      }
      return propertyNameToValue;
    } catch (IllegalAccessException | IntrospectionException | InvocationTargetException e) {
      throw new EncodeException("Failure encoding object into query map", e);
    }
  }

  private Object expand(Param.Expander expander, Object value) {
    if (expander == null) {
      return value;
    }
    if (value instanceof Iterable) {
      List<String> values = new ArrayList<String>();
      for (Object element : (Iterable<?>) value) {
        values.add(element == null ? null : expander.expand(element));
      }
      return values;
    }
    return expander.expand(value);
  }

  private ObjectParamMetadata getMetadata(Class<?> objectType) throws IntrospectionException {
    ObjectParamMetadata metadata = classToMetadata.get(objectType);
    if (metadata == null) {
      metadata = ObjectParamMetadata.parseObjectType(objectType);
      classToMetadata.put(objectType, metadata);
    }
    return metadata;
  }

  private static class ObjectParamMetadata {

    private final List<PropertyDescriptor> objectProperties;
    private final Map<PropertyDescriptor, Param.Expander> propertyToExpander;

    private ObjectParamMetadata(
        List<PropertyDescriptor> objectProperties,
        Map<PropertyDescriptor, Param.Expander> propertyToExpander) {
      this.objectProperties = Collections.unmodifiableList(objectProperties);
      this.propertyToExpander = Collections.unmodifiableMap(propertyToExpander);
    }

    private static ObjectParamMetadata parseObjectType(Class<?> type)
        throws IntrospectionException {
      List<PropertyDescriptor> properties = new ArrayList<PropertyDescriptor>();
      Map<PropertyDescriptor, Param.Expander> propertyToExpander =
          new HashMap<PropertyDescriptor, Param.Expander>();

      for (PropertyDescriptor pd : propertyDescriptors(type)) {
        boolean isGetterMethod = pd.getReadMethod() != null && !"class".equals(pd.getName());
        if (isGetterMethod) {
          properties.add(pd);
          Param param = pd.getReadMethod().getAnnotation(Param.class);
          if (param != null && param.expander() != Param.ToStringExpander.class) {
            propertyToExpander.put(pd, newExpander(param.expander()));
          }
        }
      }

      return new ObjectParamMetadata(properties, propertyToExpander);
    }

    /**
     * Record accessors are named after their component ({@code name()}, not {@code getName()}),
     * which {@link Introspector} does not recognize, so a record would encode to an empty query
     * map. The {@link Introspector} properties are kept, so bean-style getters declared on a record
     * ({@code getFoo()} encoding as {@code foo}) still serialize as they did before record support,
     * and the component accessors are added on top of them. Bean classes keep the properties found
     * by {@link Introspector} as before.
     */
    private static List<PropertyDescriptor> propertyDescriptors(Class<?> type)
        throws IntrospectionException {
      List<PropertyDescriptor> beanProperties =
          Arrays.asList(Introspector.getBeanInfo(type).getPropertyDescriptors());
      if (!isRecord(type)) {
        return beanProperties;
      }
      Map<String, PropertyDescriptor> properties = new LinkedHashMap<>();
      for (PropertyDescriptor pd : beanProperties) {
        properties.put(pd.getName(), pd);
      }
      Map<String, Method> accessors = new HashMap<>();
      for (Method method : type.getDeclaredMethods()) {
        if (method.isSynthetic()
            || Modifier.isStatic(method.getModifiers())
            || method.getParameterCount() != 0
            || method.getReturnType() == void.class
            || method.getName().equals("toString")
            || method.getName().equals("hashCode")) {
          continue;
        }
        accessors.put(method.getName(), method);
      }
      // the private final fields of a record mirror its components, in order
      for (Field field : type.getDeclaredFields()) {
        if (field.isSynthetic() || Modifier.isStatic(field.getModifiers())) {
          continue;
        }
        Method accessor = accessors.get(field.getName());
        if (accessor != null) {
          properties.put(field.getName(), new PropertyDescriptor(field.getName(), accessor, null));
        }
      }
      return new ArrayList<PropertyDescriptor>(properties.values());
    }

    /** A record class is final and extends {@code java.lang.Record}, unlike any other class. */
    private static boolean isRecord(Class<?> type) {
      Class<?> superclass = type.getSuperclass();
      return superclass != null && "java.lang.Record".equals(superclass.getName());
    }

    private static Param.Expander newExpander(Class<? extends Param.Expander> expanderClass) {
      try {
        return expanderClass.newInstance();
      } catch (InstantiationException | IllegalAccessException e) {
        throw new EncodeException("Failure instantiating " + expanderClass.getName(), e);
      }
    }
  }
}
