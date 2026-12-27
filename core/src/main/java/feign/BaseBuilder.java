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

import static feign.ExceptionPropagationPolicy.NONE;
import static feign.Util.checkNotNull;

import feign.Feign.ResponseMappingDecoder;
import feign.Logger.NoOpLogger;
import feign.Request.Options;
import feign.codec.Codec;
import feign.codec.Decoder;
import feign.codec.DecoderPredicate;
import feign.codec.DefaultDecoder;
import feign.codec.DefaultEncoder;
import feign.codec.DefaultErrorDecoder;
import feign.codec.Encoder;
import feign.codec.EncoderPredicate;
import feign.codec.ErrorDecoder;
import feign.codec.MultiDecoder;
import feign.codec.MultiEncoder;
import feign.codec.PredicatedDecoder;
import feign.codec.PredicatedEncoder;
import feign.interceptor.MethodInterceptor;
import feign.interceptor.MethodInterceptors;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.stream.Collectors;

@SuppressWarnings("deprecation")
public abstract class BaseBuilder<B extends BaseBuilder<B, T>, T> implements Cloneable {

  protected List<RequestInterceptor> requestInterceptors = new ArrayList<>();
  protected List<ResponseInterceptor> responseInterceptors = new ArrayList<>();
  protected List<MethodInterceptor> methodInterceptors = new ArrayList<>();
  protected Logger.Level logLevel = Logger.Level.NONE;
  protected Contract contract = new DefaultContract();

  /**
   * @deprecated removed in Feign 14; use {@link #retryPolicy}.
   */
  @Deprecated protected Retryer retryer = new DefaultRetryer();

  protected RetryPolicy retryPolicy;

  protected Logger logger = new NoOpLogger();
  protected Encoder encoder = new DefaultEncoder();
  protected Decoder decoder = new DefaultDecoder();
  protected boolean closeAfterDecode = true;
  protected boolean decodeVoid = false;
  protected QueryMapEncoder queryMapEncoder = QueryMap.MapEncoder.FIELD.instance();
  protected ErrorDecoder errorDecoder = new DefaultErrorDecoder();
  protected Options options = new Options();
  protected InvocationHandlerFactory invocationHandlerFactory =
      new DefaultInvocationHandlerFactory();
  protected boolean dismiss404;
  protected EmptyQueryValueStrategy emptyQueryValueStrategy = StandardEmptyQueryValueStrategy.BARE;
  protected boolean literalQueriesAfterResolve;
  protected boolean decodeSlashInHeadersAndBody = true;
  protected boolean decodeBracesInJsonBody = true;
  protected boolean decodeErrorResponses;

  /**
   * @deprecated removed in Feign 14; unwrap exceptions in a {@link MethodInterceptor}.
   */
  @Deprecated protected ExceptionPropagationPolicy propagationPolicy = NONE;

  protected List<Capability> capabilities = new ArrayList<>();

  public BaseBuilder() {
    super();
  }

  @SuppressWarnings("unchecked")
  private B thisB() {
    return (B) this;
  }

  public B logLevel(Logger.Level logLevel) {
    this.logLevel = logLevel;
    return thisB();
  }

  public B contract(Contract contract) {
    this.contract = contract;
    return thisB();
  }

  /**
   * Configures a {@link MultiContract}, so one interface can mix the annotations of several
   * declarative contracts.
   *
   * <p>Each annotation is handled by the first contract, in the order given, that understands it.
   *
   * <pre>
   * Feign.builder()
   *     .contracts(new DefaultContract(), new SpringContract())
   * </pre>
   *
   * @param contracts the contracts to combine, highest precedence first
   */
  @Experimental
  public B contracts(DeclarativeContract... contracts) {
    return contract(MultiContract.of(contracts));
  }

  /**
   * @deprecated removed in Feign 14; use {@link #retryPolicy(RetryPolicy)}.
   */
  @Deprecated
  public B retryer(Retryer retryer) {
    this.retryer = retryer;
    return thisB();
  }

  /**
   * Sets the {@link RetryPolicy}, which decides which failed attempts are tried again. Once you set
   * it, Feign ignores the {@link #retryer(Retryer) retryer} and the {@link
   * #exceptionPropagationPolicy(ExceptionPropagationPolicy) exception propagation policy}. To stop
   * all retries, use {@link RetryPolicy#never()}.
   *
   * @since 13.20
   */
  public B retryPolicy(RetryPolicy retryPolicy) {
    this.retryPolicy = checkNotNull(retryPolicy, "retryPolicy");
    return thisB();
  }

  public B logger(Logger logger) {
    this.logger = logger;
    return thisB();
  }

  public B encoder(Encoder encoder) {
    this.encoder = encoder;
    return thisB();
  }

  /**
   * Configures a {@link MultiEncoder} built from encoders that declare their own applicability.
   *
   * <p>Encoders are consulted in the order given, and the first one that accepts the request
   * encodes it. There is no implicit fallback: pair an encoder with {@link EncoderPredicate#any()}
   * and list it last to act as a default, otherwise a request nothing accepts fails with an {@link
   * feign.codec.EncodeException}.
   *
   * <pre>
   * Feign.builder()
   *     .encoders(
   *         new JacksonEncoder(),
   *         new JAXBEncoder(),
   *         PredicatedEncoder.of(EncoderPredicate.any(), new DefaultEncoder()))
   * </pre>
   *
   * <p>To pair a predicate with an encoder that does not implement {@link PredicatedEncoder}, use
   * {@link PredicatedEncoder#of(EncoderPredicate, Encoder)} as above, or {@link
   * MultiEncoder#builder()} for the same thing spelled out.
   *
   * @param encoders the predicated encoders, consulted in the order given
   */
  @Experimental
  public B encoders(PredicatedEncoder... encoders) {
    MultiEncoder.Builder builder = MultiEncoder.builder();
    for (PredicatedEncoder encoder : encoders) {
      builder.add(encoder);
    }
    return encoder(builder.build());
  }

  public B decoder(Decoder decoder) {
    this.decoder = decoder;
    return thisB();
  }

  /**
   * Configures a {@link MultiDecoder} built from decoders that declare their own applicability.
   *
   * <p>Decoders are consulted in the order given, and the first one that accepts the response
   * decodes it. There is no implicit fallback: pair a decoder with {@link DecoderPredicate#any()}
   * and list it last to act as a default, otherwise a response nothing accepts fails with a {@link
   * feign.codec.DecodeException}.
   *
   * <pre>
   * Feign.builder()
   *     .decoders(
   *         new JacksonDecoder(),
   *         new JAXBDecoder(),
   *         PredicatedDecoder.of(DecoderPredicate.any(), new DefaultDecoder()))
   * </pre>
   *
   * <p>To pair a predicate with a decoder that does not implement {@link PredicatedDecoder}, use
   * {@link PredicatedDecoder#of(DecoderPredicate, Decoder)} as above, or {@link
   * MultiDecoder#builder()} for the same thing spelled out.
   *
   * @param decoders the predicated decoders, consulted in the order given
   */
  @Experimental
  public B decoders(PredicatedDecoder... decoders) {
    MultiDecoder.Builder builder = MultiDecoder.builder();
    for (PredicatedDecoder decoder : decoders) {
      builder.add(decoder);
    }
    return decoder(builder.build());
  }

  public B codec(Codec codec) {
    this.encoder = codec.encoder();
    this.decoder = codec.decoder();
    return thisB();
  }

  /**
   * This flag indicates that the response should not be automatically closed upon completion of
   * decoding the message. This should be set if you plan on processing the response into a
   * lazy-evaluated construct, such as a {@link java.util.Iterator}. Feign standard decoders do not
   * have built in support for this flag. If you are using this flag, you MUST also use a custom
   * Decoder, and be sure to close all resources appropriately somewhere in the Decoder (you can use
   * {@link Util#ensureClosed} for convenience).
   *
   * @since 9.6
   */
  public B doNotCloseAfterDecode() {
    this.closeAfterDecode = false;
    return thisB();
  }

  public B decodeVoid() {
    this.decodeVoid = true;
    return thisB();
  }

  public B queryMapEncoder(QueryMapEncoder queryMapEncoder) {
    this.queryMapEncoder = queryMapEncoder;
    return thisB();
  }

  /** Allows to map the response before passing it to the decoder. */
  public B mapAndDecode(ResponseMapper mapper, Decoder decoder) {
    this.decoder = new ResponseMappingDecoder(mapper, decoder);
    return thisB();
  }

  /**
   * This flag indicates that the {@link #decoder(Decoder) decoder} should process responses with
   * 404 status, specifically returning null or empty instead of throwing {@link FeignException}.
   *
   * <p>All first-party (ex gson) decoders return well-known empty values defined by {@link
   * Util#emptyValueOf}. To customize further, wrap an existing {@link #decoder(Decoder) decoder} or
   * make your own.
   *
   * <p>This flag only works with 404, as opposed to all or arbitrary status codes. This was an
   * explicit decision: 404 -> empty is safe, common and doesn't complicate redirection, retry or
   * fallback policy. If your server returns a different status for not-found, correct via a custom
   * {@link #client(Client) client}.
   *
   * @since 11.9
   */
  public B dismiss404() {
    this.dismiss404 = true;
    return thisB();
  }

  /**
   * Sets how empty query values are rendered, {@link StandardEmptyQueryValueStrategy#BARE} by
   * default. {@link StandardEmptyQueryValueStrategy#KEEP} renders {@code ?name=} as described by <a
   * href="https://datatracker.ietf.org/doc/html/rfc6570#section-3.2.8">RFC 6570</a> and {@link
   * StandardEmptyQueryValueStrategy#DROP} removes the parameter. This applies to {@code @Param}
   * expressions, request line literals such as {@code ?name=}, query maps and queries added by
   * interceptors. {@code null} values always remove the parameter.
   *
   * @since 13.19
   */
  public B emptyQueryValueStrategy(EmptyQueryValueStrategy emptyQueryValueStrategy) {
    this.emptyQueryValueStrategy = checkNotNull(emptyQueryValueStrategy, "emptyQueryValueStrategy");
    return thisB();
  }

  /**
   * Sends query values that a {@link RequestInterceptor} adds as literals, the same way header
   * values already are: <code>template.query("fwd", "{name}")</code> goes out as {@code
   * fwd=%7Bname%7D} instead of being parsed as an expression, and <code>{}</code> no longer fails.
   * Off by default, so those values stay templates.
   *
   * @since 13.20
   */
  public B literalQueriesAfterResolve(boolean literalQueriesAfterResolve) {
    this.literalQueriesAfterResolve = literalQueriesAfterResolve;
    return thisB();
  }

  /**
   * Whether a <code>%2F</code> in a {@link Param} value used in a {@link Headers} or {@link Body}
   * template is decoded to a slash. On by default, so {@code a%2Fb} goes out as {@code a/b}; set it
   * to {@code false} to send such values as written.
   *
   * @since 13.20
   */
  public B decodeSlashInHeadersAndBody(boolean decodeSlashInHeadersAndBody) {
    this.decodeSlashInHeadersAndBody = decodeSlashInHeadersAndBody;
    return thisB();
  }

  /**
   * Whether a <code>%7B</code> or <code>%7D</code> in a {@link Param} value used in a JSON {@link
   * Body} template is decoded to a brace. On by default, so {@code %7Bid%7D} goes out as <code>{id}
   * </code>; set it to {@code false} to send such values as written. The template's own <code>%7B
   * </code> and <code>%7D</code> and the members of a collection value are decoded either way.
   *
   * @since 13.21
   */
  public B decodeBracesInJsonBody(boolean decodeBracesInJsonBody) {
    this.decodeBracesInJsonBody = decodeBracesInJsonBody;
    return thisB();
  }

  /**
   * This flag indicates that the {@link #decoder(Decoder) decoder} should process responses with
   * 404 status, specifically returning null or empty instead of throwing {@link FeignException}.
   *
   * <p>All first-party (ex gson) decoders return well-known empty values defined by {@link
   * Util#emptyValueOf}. To customize further, wrap an existing {@link #decoder(Decoder) decoder} or
   * make your own.
   *
   * <p>This flag only works with 404, as opposed to all or arbitrary status codes. This was an
   * explicit decision: 404 -> empty is safe, common and doesn't complicate redirection, retry or
   * fallback policy. If your server returns a different status for not-found, correct via a custom
   * {@link #client(Client) client}.
   *
   * @since 8.12
   * @deprecated use {@link #dismiss404()} instead.
   */
  @Deprecated
  public B decode404() {
    this.dismiss404 = true;
    return thisB();
  }

  /**
   * Returns an error response as a value instead of throwing, when the upstream describes the
   * failure in the response body rather than by status alone.
   *
   * <pre>
   * interface MyApi {
   *   &#064;RequestLine("POST /users")
   *   BaseResponse createUser(NewUser user);
   * }
   *
   * Feign.builder()
   *      .decoder(new JacksonDecoder())
   *      .decodeErrorResponses()
   *      .target(MyApi.class, "https://api.example.com");
   * </pre>
   *
   * <p>The flag engages only when <em>every</em> one of the following holds; in any other case the
   * response is thrown exactly as it is today:
   *
   * <ul>
   *   <li>the response status is 400 or above, other than 404. 3xx is left to {@link
   *       RedirectionInterceptor}; 404 keeps its own switch, {@link #dismiss404()};
   *   <li>the method returns a value. {@code void} methods always throw;
   *   <li>the response has a body of 1 to 8192 bytes. A missing, empty or larger body is thrown, so
   *       a bodiless {@code 401} still fails as {@link FeignException.Unauthorized};
   *   <li>the {@link #decoder(Decoder) decoder} accepts the response, checked via {@link
   *       feign.codec.PredicatedDecoder#canDecode}, so a decoder that declares itself as JSON will
   *       not be handed an HTML error page from a proxy. A decoder that is not a {@code
   *       PredicatedDecoder} declares nothing, so this check cannot be made and is skipped;
   *   <li>the {@link #errorDecoder(ErrorDecoder) error decoder} did not classify the response as
   *       {@link RetryableException retryable}. Retryable failures are thrown as before, so the
   *       {@link Retryer} or {@link RetryPolicy} keeps working;
   *   <li>the body actually decodes. If it does not, the error decoder's exception is thrown, with
   *       the decode failure attached as {@linkplain Throwable#addSuppressed suppressed}.
   * </ul>
   *
   * <p>The response reaches the decoder untouched, so the status it sees is the one the server
   * sent. With the default decoder and a {@code String} return type, the error body is returned as
   * the string.
   */
  @Experimental
  public B decodeErrorResponses() {
    this.decodeErrorResponses = true;
    return thisB();
  }

  public B errorDecoder(ErrorDecoder errorDecoder) {
    this.errorDecoder = errorDecoder;
    return thisB();
  }

  /**
   * Configures the default {@link Options} (connect timeout, read timeout, and redirect policy)
   * applied to every request unless overridden by a per-call {@link Options} argument.
   *
   * <p>If this method is not called, Feign uses {@link Options#Options()} defaults (10 seconds
   * connect timeout, 60 seconds read timeout, and {@code followRedirects = true}). Built-in {@link
   * Client} implementations apply these values on every request, overriding matching timeout and
   * redirect settings configured on an underlying HTTP client.
   */
  public B options(Options options) {
    this.options = options;
    return thisB();
  }

  /** Adds a single request interceptor to the builder. */
  public B requestInterceptor(RequestInterceptor requestInterceptor) {
    this.requestInterceptors.add(requestInterceptor);
    return thisB();
  }

  /**
   * Sets the full set of request interceptors for the builder, overwriting any previous
   * interceptors.
   */
  public B requestInterceptors(Iterable<RequestInterceptor> requestInterceptors) {
    this.requestInterceptors.clear();
    for (RequestInterceptor requestInterceptor : requestInterceptors) {
      this.requestInterceptors.add(requestInterceptor);
    }
    return thisB();
  }

  /**
   * Sets the full set of request interceptors for the builder, overwriting any previous
   * interceptors.
   */
  public B responseInterceptors(Iterable<ResponseInterceptor> responseInterceptors) {
    this.responseInterceptors.clear();
    for (ResponseInterceptor responseInterceptor : responseInterceptors) {
      this.responseInterceptors.add(responseInterceptor);
    }
    return thisB();
  }

  /** Adds a single response interceptor to the builder. */
  public B responseInterceptor(ResponseInterceptor responseInterceptor) {
    this.responseInterceptors.add(responseInterceptor);
    return thisB();
  }

  /**
   * Adds a single {@link MethodInterceptor} to the builder. Method interceptors run after contract
   * resolution and wrap the entire HTTP exchange (request interceptors, HTTP execution, response
   * interceptors, decoding). They have access to raw method arguments via {@link Invocation}.
   */
  @Experimental
  public B methodInterceptor(MethodInterceptor methodInterceptor) {
    this.methodInterceptors.add(methodInterceptor);
    return thisB();
  }

  /** Sets the full set of method interceptors, overwriting any previously configured. */
  @Experimental
  public B methodInterceptors(Iterable<MethodInterceptor> methodInterceptors) {
    this.methodInterceptors.clear();
    for (MethodInterceptor methodInterceptor : methodInterceptors) {
      this.methodInterceptors.add(methodInterceptor);
    }
    return thisB();
  }

  /** Allows you to override how reflective dispatch works inside of Feign. */
  public B invocationHandlerFactory(InvocationHandlerFactory invocationHandlerFactory) {
    this.invocationHandlerFactory = invocationHandlerFactory;
    return thisB();
  }

  /**
   * @deprecated removed in Feign 14; unwrap exceptions in a {@link MethodInterceptor}. Ignored once
   *     a {@link #retryPolicy(RetryPolicy) retry policy} is set.
   */
  @Deprecated
  public B exceptionPropagationPolicy(ExceptionPropagationPolicy propagationPolicy) {
    this.propagationPolicy = propagationPolicy;
    return thisB();
  }

  public B addCapability(Capability capability) {
    this.capabilities.add(capability);
    return thisB();
  }

  @SuppressWarnings("unchecked")
  B enrich() {
    if (capabilities.isEmpty()) {
      return thisB();
    }

    try {
      B clone = (B) thisB().clone();

      getFieldsToEnrich()
          .forEach(field -> {
            field.setAccessible(true);
            try {
              final Object originalValue = field.get(clone);
              if (originalValue == null) {
                return;
              }
              final Object enriched;
              if (originalValue instanceof List) {
                Type ownerType =
                    ((ParameterizedType) field.getGenericType()).getActualTypeArguments()[0];
                enriched =
                    ((List) originalValue)
                        .stream()
                            .map(value ->
                                Capability.enrich(value, (Class<?>) ownerType, capabilities))
                            .collect(Collectors.toList());
              } else {
                enriched = Capability.enrich(originalValue, field.getType(), capabilities);
              }
              field.set(clone, enriched);
            } catch (IllegalArgumentException | IllegalAccessException e) {
              throw new RuntimeException("Unable to enrich field " + field, e);
            } finally {
              field.setAccessible(false);
            }
          });

      // enrich each request interceptor, then enrich the list as a whole
      RequestInterceptor[] requestArray =
          clone.requestInterceptors.toArray(new RequestInterceptor[0]);
      for (int i = 0; i < requestArray.length; i++) {
        requestArray[i] =
            (RequestInterceptor)
                Capability.enrich(requestArray[i], RequestInterceptor.class, capabilities);
      }
      RequestInterceptors requestInterceptors =
          (RequestInterceptors)
              Capability.enrich(
                  new RequestInterceptors(Arrays.asList(requestArray)),
                  RequestInterceptors.class,
                  capabilities);
      clone.requestInterceptors = new ArrayList<>(requestInterceptors.interceptors());

      // enrich each response interceptor, then enrich the list as a whole
      ResponseInterceptor[] responseArray =
          clone.responseInterceptors.toArray(new ResponseInterceptor[0]);
      if (responseArray.length == 0) {
        ResponseInterceptor defaultResponseInterceptor = (context, chain) -> chain.next(context);
        ResponseInterceptor enrichedResponseInterceptor =
            (ResponseInterceptor)
                Capability.enrich(
                    defaultResponseInterceptor, ResponseInterceptor.class, capabilities);
        if (enrichedResponseInterceptor != defaultResponseInterceptor) {
          responseArray = new ResponseInterceptor[] {enrichedResponseInterceptor};
        }
      } else {
        for (int i = 0; i < responseArray.length; i++) {
          responseArray[i] =
              (ResponseInterceptor)
                  Capability.enrich(responseArray[i], ResponseInterceptor.class, capabilities);
        }
      }
      ResponseInterceptors responseInterceptors =
          (ResponseInterceptors)
              Capability.enrich(
                  new ResponseInterceptors(Arrays.asList(responseArray)),
                  ResponseInterceptors.class,
                  capabilities);
      clone.responseInterceptors = new ArrayList<>(responseInterceptors.interceptors());

      // enrich each method interceptor, then enrich the list as a whole
      MethodInterceptor[] methodArray = clone.methodInterceptors.toArray(new MethodInterceptor[0]);
      for (int i = 0; i < methodArray.length; i++) {
        methodArray[i] =
            (MethodInterceptor)
                Capability.enrich(methodArray[i], MethodInterceptor.class, capabilities);
      }
      MethodInterceptors methodInterceptors =
          (MethodInterceptors)
              Capability.enrich(
                  new MethodInterceptors(Arrays.asList(methodArray)),
                  MethodInterceptors.class,
                  capabilities);
      clone.methodInterceptors = new ArrayList<>(methodInterceptors.interceptors());

      return clone;
    } catch (CloneNotSupportedException e) {
      throw new AssertionError(e);
    }
  }

  /**
   * Returns the fields that {@link #enrich()} may capability-enrich. Final and static fields are
   * excluded, whether declared on the builder type itself or inherited from a super type: final
   * fields cannot be reassigned reflectively, and static fields are shared across builder instances
   * rather than part of a clone.
   */
  List<Field> getFieldsToEnrich() {
    return Util.allFields(getClass()).stream()
        // exclude anything generated by compiler
        .filter(field -> !field.isSynthetic())
        // and capabilities itself
        .filter(field -> !Objects.equals(field.getName(), "capabilities"))
        // interceptor lists are enriched per-element then as a whole via custom types
        .filter(field -> !Objects.equals(field.getName(), "requestInterceptors"))
        .filter(field -> !Objects.equals(field.getName(), "responseInterceptors"))
        .filter(field -> !Objects.equals(field.getName(), "methodInterceptors"))
        // caller-owned lifecycle resources are not capability-enriched
        .filter(field -> !Objects.equals(field.getName(), "executorService"))
        .filter(field -> !Objects.equals(field.getName(), "emptyQueryValueStrategy"))
        // skip primitive types
        .filter(field -> !field.getType().isPrimitive())
        // skip enumerations
        .filter(field -> !field.getType().isEnum())
        // skip static fields
        .filter(field -> (field.getModifiers() & Modifier.STATIC) == 0)
        // skip final fields
        .filter(field -> (field.getModifiers() & Modifier.FINAL) == 0)
        .collect(Collectors.toList());
  }

  public final T build() {
    return enrich().internalBuild();
  }

  protected abstract T internalBuild();

  @SuppressWarnings("deprecation")
  <C> AsynchronousMethodHandler.Factory<C> asynchronousMethodHandlerFactory(
      AsyncClient<C> client,
      MethodInfoResolver methodInfoResolver,
      ResponseInterceptor.Chain responseInterceptorChain,
      RequestTemplateFactoryResolver requestTemplateFactoryResolver) {
    final AsyncResponseHandler responseHandler =
        (AsyncResponseHandler)
            Capability.enrich(
                new AsyncResponseHandler(
                    logLevel,
                    logger,
                    decoder,
                    errorDecoder,
                    dismiss404,
                    closeAfterDecode,
                    decodeVoid,
                    decodeErrorResponses,
                    responseInterceptorChain),
                AsyncResponseHandler.class,
                capabilities);
    return new AsynchronousMethodHandler.Factory<>(
        client,
        retryer,
        retryPolicy,
        requestInterceptors,
        methodInterceptors,
        responseHandler,
        logger,
        logLevel,
        propagationPolicy,
        methodInfoResolver,
        requestTemplateFactoryResolver,
        options);
  }

  protected ResponseInterceptor.Chain responseInterceptorChain() {
    ResponseInterceptor.Chain endOfChain = ResponseInterceptor.Chain.DEFAULT;
    ResponseInterceptor.Chain executionChain =
        this.responseInterceptors.stream()
            .reduce(ResponseInterceptor::andThen)
            .map(interceptor -> interceptor.apply(endOfChain))
            .orElse(endOfChain);

    return (ResponseInterceptor.Chain)
        Capability.enrich(executionChain, ResponseInterceptor.Chain.class, capabilities);
  }
}
