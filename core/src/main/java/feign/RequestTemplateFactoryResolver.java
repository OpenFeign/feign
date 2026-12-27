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
package feign;

import static feign.Util.checkArgument;
import static feign.Util.checkNotNull;

import feign.codec.EncodeException;
import feign.codec.Encoder;
import feign.template.UriUtils;
import java.lang.reflect.Array;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

final class RequestTemplateFactoryResolver {
  private final Encoder encoder;
  private final QueryMapEncoder queryMapEncoder;
  private final EmptyQueryValueStrategy emptyQueryValueStrategy;
  private final boolean literalQueriesAfterResolve;
  private final boolean decodeSlashInHeadersAndBody;
  private final boolean decodeBracesInJsonBody;

  RequestTemplateFactoryResolver(Encoder encoder, QueryMapEncoder queryMapEncoder) {
    this(encoder, queryMapEncoder, StandardEmptyQueryValueStrategy.BARE);
  }

  RequestTemplateFactoryResolver(
      Encoder encoder,
      QueryMapEncoder queryMapEncoder,
      EmptyQueryValueStrategy emptyQueryValueStrategy) {
    this(encoder, queryMapEncoder, emptyQueryValueStrategy, false);
  }

  RequestTemplateFactoryResolver(
      Encoder encoder,
      QueryMapEncoder queryMapEncoder,
      EmptyQueryValueStrategy emptyQueryValueStrategy,
      boolean literalQueriesAfterResolve) {
    this(encoder, queryMapEncoder, emptyQueryValueStrategy, literalQueriesAfterResolve, true);
  }

  RequestTemplateFactoryResolver(
      Encoder encoder,
      QueryMapEncoder queryMapEncoder,
      EmptyQueryValueStrategy emptyQueryValueStrategy,
      boolean literalQueriesAfterResolve,
      boolean decodeSlashInHeadersAndBody) {
    this(
        encoder,
        queryMapEncoder,
        emptyQueryValueStrategy,
        literalQueriesAfterResolve,
        decodeSlashInHeadersAndBody,
        true);
  }

  RequestTemplateFactoryResolver(
      Encoder encoder,
      QueryMapEncoder queryMapEncoder,
      EmptyQueryValueStrategy emptyQueryValueStrategy,
      boolean literalQueriesAfterResolve,
      boolean decodeSlashInHeadersAndBody,
      boolean decodeBracesInJsonBody) {
    this.encoder = checkNotNull(encoder, "encoder");
    this.queryMapEncoder = checkNotNull(queryMapEncoder, "queryMapEncoder");
    this.emptyQueryValueStrategy = emptyQueryValueStrategy;
    this.literalQueriesAfterResolve = literalQueriesAfterResolve;
    this.decodeSlashInHeadersAndBody = decodeSlashInHeadersAndBody;
    this.decodeBracesInJsonBody = decodeBracesInJsonBody;
  }

  public RequestTemplate.Factory resolve(Target<?> target, MethodMetadata md) {
    BuildTemplateByResolvingArgs factory = factoryFor(target, md);
    factory.decodeSlashInHeadersAndBody = decodeSlashInHeadersAndBody;
    factory.decodeBracesInJsonBody = decodeBracesInJsonBody;
    if (!literalQueriesAfterResolve) {
      return factory;
    }
    return argv -> factory.create(argv).literalQueriesAfterResolve(true);
  }

  private BuildTemplateByResolvingArgs factoryFor(Target<?> target, MethodMetadata md) {
    if (!md.formParams().isEmpty() && md.template().bodyTemplate() == null) {
      return new BuildFormEncodedTemplateFromArgs(
          md, encoder, queryMapEncoder, target, emptyQueryValueStrategy);
    } else if (md.bodyIndex() != null || md.alwaysEncodeBody()) {
      return new BuildEncodedTemplateFromArgs(
          md, encoder, queryMapEncoder, target, emptyQueryValueStrategy);
    } else {
      return new BuildTemplateByResolvingArgs(md, queryMapEncoder, target, emptyQueryValueStrategy);
    }
  }

  static class BuildTemplateByResolvingArgs implements RequestTemplate.Factory {

    private final QueryMapEncoder queryMapEncoder;

    protected final MethodMetadata metadata;
    protected final Target<?> target;
    private final RequestTemplate template;
    private boolean decodeSlashInHeadersAndBody = true;
    private boolean decodeBracesInJsonBody = true;
    private final Map<Integer, Param.Expander> indexToExpander =
        new LinkedHashMap<Integer, Param.Expander>();

    BuildTemplateByResolvingArgs(
        MethodMetadata metadata, QueryMapEncoder queryMapEncoder, Target target) {
      this(metadata, queryMapEncoder, target, StandardEmptyQueryValueStrategy.BARE);
    }

    BuildTemplateByResolvingArgs(
        MethodMetadata metadata,
        QueryMapEncoder queryMapEncoder,
        Target target,
        EmptyQueryValueStrategy emptyQueryValueStrategy) {
      this.metadata = metadata;
      this.template =
          emptyQueryValueStrategy == metadata.template().emptyQueryValueStrategy()
              ? metadata.template()
              : RequestTemplate.from(metadata.template())
                  .emptyQueryValueStrategy(emptyQueryValueStrategy);
      this.target = target;
      this.queryMapEncoder = queryMapEncoder;
      if (metadata.indexToExpander() != null) {
        indexToExpander.putAll(metadata.indexToExpander());
        return;
      }
      if (metadata.indexToExpanderClass().isEmpty()) {
        return;
      }
      for (Map.Entry<Integer, Class<? extends Param.Expander>> indexToExpanderClass :
          metadata.indexToExpanderClass().entrySet()) {
        try {
          indexToExpander.put(
              indexToExpanderClass.getKey(), indexToExpanderClass.getValue().newInstance());
        } catch (InstantiationException e) {
          throw new IllegalStateException(e);
        } catch (IllegalAccessException e) {
          throw new IllegalStateException(e);
        }
      }
    }

    @Override
    public RequestTemplate create(Object[] argv) {
      RequestTemplate mutable = RequestTemplate.from(template);
      if (!decodeSlashInHeadersAndBody) {
        mutable.decodeSlashInHeadersAndBody(false);
      }
      if (!decodeBracesInJsonBody) {
        mutable.decodeBracesInJsonBody(false);
      }
      mutable.feignTarget(target);
      if (metadata.urlIndex() != null) {
        int urlIndex = metadata.urlIndex();
        checkArgument(argv[urlIndex] != null, "URI parameter %s was null", urlIndex);
        mutable.target(String.valueOf(argv[urlIndex]));
      }
      Map<String, Object> varBuilder = new LinkedHashMap<String, Object>();
      for (Map.Entry<Integer, Collection<String>> entry : metadata.indexToName().entrySet()) {
        int i = entry.getKey();
        Object value = argv[entry.getKey()];
        if (value != null) { // Null values are skipped.
          if (indexToExpander.containsKey(i)) {
            value = expandElements(indexToExpander.get(i), value);
          }
          for (String name : entry.getValue()) {
            varBuilder.put(name, value);
          }
        }
      }

      RequestTemplate template = resolve(argv, mutable, varBuilder);
      if (metadata.queryMapIndex() != null) {
        // add query map parameters after initial resolve so that they take
        // precedence over any predefined values
        Object value = argv[metadata.queryMapIndex()];
        Map<String, Object> queryMap = toQueryMap(value, metadata.queryMapEncoder());
        template = addQueryMapQueryParameters(queryMap, template);
      }

      if (metadata.headerMapIndex() != null) {
        // add header map parameters for a resolution of the user pojo object
        Object value = argv[metadata.headerMapIndex()];
        Map<String, Object> headerMap = toQueryMap(value, metadata.queryMapEncoder());
        template = addHeaderMapHeaders(headerMap, template);
      }

      return template;
    }

    private Map<String, Object> toQueryMap(Object value, QueryMapEncoder queryMapEncoder) {
      if (value instanceof Map) {
        return (Map<String, Object>) value;
      }
      try {
        // encode with @QueryMap annotation if exists otherwise with the one from this resolver
        return queryMapEncoder != null
            ? queryMapEncoder.encode(value)
            : this.queryMapEncoder.encode(value);
      } catch (EncodeException e) {
        throw new IllegalStateException(e);
      }
    }

    private Object expandElements(Param.Expander expander, Object value) {
      if (value instanceof Iterable) {
        return expandIterable(expander, (Iterable) value);
      }
      return expander.expand(value);
    }

    private List<String> expandIterable(Param.Expander expander, Iterable value) {
      List<String> values = new ArrayList<String>();
      for (Object element : value) {
        if (element != null) {
          values.add(expander.expand(element));
        }
      }
      return values;
    }

    @SuppressWarnings("unchecked")
    private RequestTemplate addHeaderMapHeaders(
        Map<String, Object> headerMap, RequestTemplate mutable) {
      for (Map.Entry<String, Object> currEntry : headerMap.entrySet()) {
        Collection<String> values = new ArrayList<String>();

        Object currValue = currEntry.getValue();
        if (currValue instanceof Iterable<?>) {
          Iterator<?> iter = ((Iterable<?>) currValue).iterator();
          while (iter.hasNext()) {
            Object nextObject = iter.next();
            values.add(nextObject == null ? null : nextObject.toString());
          }
        } else if (currValue != null && currValue.getClass().isArray()) {
          /* arrays of primitives are not Object[], read them reflectively */
          int length = Array.getLength(currValue);
          for (int i = 0; i < length; i++) {
            Object value = Array.get(currValue, i);
            values.add(value == null ? null : value.toString());
          }
        } else {
          values.add(currValue == null ? null : currValue.toString());
        }

        /* runtime @HeaderMap values are literals, not URI template expressions */
        mutable.headerLiteral(currEntry.getKey(), values);
      }
      return mutable;
    }

    @SuppressWarnings("unchecked")
    private RequestTemplate addQueryMapQueryParameters(
        Map<String, Object> queryMap, RequestTemplate mutable) {
      for (Map.Entry<String, Object> currEntry : queryMap.entrySet()) {
        Collection<String> values = new ArrayList<String>();

        Object currValue = currEntry.getValue();
        if (currValue instanceof Iterable<?>) {
          Iterator<?> iter = ((Iterable<?>) currValue).iterator();
          while (iter.hasNext()) {
            Object nextObject = iter.next();
            values.add(nextObject == null ? null : UriUtils.encode(nextObject.toString()));
          }
        } else if (currValue != null && currValue.getClass().isArray()) {
          /* arrays of primitives are not Object[], read them reflectively */
          int length = Array.getLength(currValue);
          for (int i = 0; i < length; i++) {
            Object value = Array.get(currValue, i);
            values.add(value == null ? null : UriUtils.encode(value.toString()));
          }
        } else {
          if (currValue != null) {
            values.add(UriUtils.encode(currValue.toString()));
          }
        }

        if (values.size() > 0) {
          mutable.query(UriUtils.encode(currEntry.getKey()), values);
        }
      }
      return mutable;
    }

    protected RequestTemplate resolve(
        Object[] argv, RequestTemplate mutable, Map<String, Object> variables) {
      return mutable.resolve(variables);
    }
  }

  static class BuildFormEncodedTemplateFromArgs extends BuildTemplateByResolvingArgs {

    private final Encoder encoder;

    BuildFormEncodedTemplateFromArgs(
        MethodMetadata metadata, Encoder encoder, QueryMapEncoder queryMapEncoder, Target target) {
      this(metadata, encoder, queryMapEncoder, target, StandardEmptyQueryValueStrategy.BARE);
    }

    BuildFormEncodedTemplateFromArgs(
        MethodMetadata metadata,
        Encoder encoder,
        QueryMapEncoder queryMapEncoder,
        Target target,
        EmptyQueryValueStrategy emptyQueryValueStrategy) {
      super(metadata, queryMapEncoder, target, emptyQueryValueStrategy);
      this.encoder = encoder;
    }

    @Override
    protected RequestTemplate resolve(
        Object[] argv, RequestTemplate mutable, Map<String, Object> variables) {
      Map<String, Object> formVariables = new LinkedHashMap<String, Object>();
      for (Map.Entry<String, Object> entry : variables.entrySet()) {
        if (metadata.formParams().contains(entry.getKey())) {
          formVariables.put(entry.getKey(), entry.getValue());
        }
      }
      try {
        encoder.encode(formVariables, Encoder.MAP_STRING_WILDCARD, mutable);
      } catch (EncodeException e) {
        throw e;
      } catch (RuntimeException e) {
        throw new EncodeException(e.getMessage(), e);
      }
      return super.resolve(argv, mutable, variables);
    }
  }

  static class BuildEncodedTemplateFromArgs extends BuildTemplateByResolvingArgs {

    private final Encoder encoder;

    BuildEncodedTemplateFromArgs(
        MethodMetadata metadata, Encoder encoder, QueryMapEncoder queryMapEncoder, Target target) {
      this(metadata, encoder, queryMapEncoder, target, StandardEmptyQueryValueStrategy.BARE);
    }

    BuildEncodedTemplateFromArgs(
        MethodMetadata metadata,
        Encoder encoder,
        QueryMapEncoder queryMapEncoder,
        Target target,
        EmptyQueryValueStrategy emptyQueryValueStrategy) {
      super(metadata, queryMapEncoder, target, emptyQueryValueStrategy);
      this.encoder = encoder;
    }

    @Override
    protected RequestTemplate resolve(
        Object[] argv, RequestTemplate mutable, Map<String, Object> variables) {

      boolean alwaysEncodeBody = mutable.methodMetadata().alwaysEncodeBody();

      Object body = null;
      if (!alwaysEncodeBody) {
        body = argv[metadata.bodyIndex()];
        if (mutable.methodMetadata().isBodyRequired()) {
          checkArgument(body != null, "Body parameter %s was null", metadata.bodyIndex());
        }
      }

      try {
        if (alwaysEncodeBody) {
          body = argv == null ? new Object[0] : argv;
          encoder.encode(body, Object[].class, mutable);
        } else {
          encoder.encode(body, metadata.bodyType(), mutable);
        }
      } catch (EncodeException e) {
        throw e;
      } catch (RuntimeException e) {
        throw new EncodeException(e.getMessage(), e);
      }
      return super.resolve(argv, mutable, variables);
    }
  }
}
