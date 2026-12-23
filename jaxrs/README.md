# Feign JAXRS
This module overrides annotation processing to instead use standard ones supplied by the JAX-RS specification.  This is currently targeted at the 1.1 spec.

## Limitations
While it may appear possible to reuse the same interface across client and server, bear in mind that JAX-RS resource
 annotations were not designed to be processed by clients.  Moreover, JAX-RS 2.0 has a different package hierarchy for
client invocation.  Finally, JAX-RS is a large spec and attempts to implement it completely would be a project larger
than feign itself.  In other words, this implementation is *best efforts* and concedes far from 100% compatibility with
server interface behavior.

## Server-side scanning
Feign client interfaces carry the same `javax.ws.rs` annotations that JAX-RS servers look for. A server-side scanner, such
as Apache CXF with `cxf.jaxrs.component-scan=true`, can register a Feign client bean as a server resource and expose
it as an inbound endpoint that forwards calls to the target service. Disable component scanning or restrict it with
`cxf.jaxrs.component-scan-packages` / `cxf.jaxrs.classes-scan-packages`, and keep Feign client interfaces out of the
packages your server scans.

## Currently Supported Annotation Processing
Feign only supports processing java interfaces (not abstract or concrete classes).

Here are a list of behaviors currently supported.
### Type Annotations
#### `@Path`
Appends the value to `Target.url()`.  Can have tokens corresponding to `@PathParam` annotations.
### Method Annotations
#### `@HttpMethod` meta-annotation (present on `@GET`, `@POST`, etc.)
Sets the request method.
#### `@Path`
Appends the value to `Target.url()`.  Can have tokens corresponding to `@PathParam` annotations.
#### `@Produces`
Adds all values into the `Accept` header.

For example, `@Produces({"application/xml", "application/json"})` allows the server to return XML
even when the client uses a JSON-only decoder. If every endpoint on this client supports JSON,
use a request interceptor to replace the generated `Accept` values. Calling `header` alone appends
a value and leaves XML as an option.

```java
Api api = Feign.builder()
    .contract(new JAXRSContract())
    .decoder(new JacksonDecoder())
    .requestInterceptor(template -> {
      template.removeHeader("Accept");
      template.header("Accept", "application/json");
    })
    .target(Api.class, url);
```

#### `@Consumes`
Adds the first value as the `Content-Type` header.
### Parameter Annotations
#### `@PathParam`
Links the value of the corresponding parameter to a template variable declared in the path.
#### `@QueryParam`
Links the value of the corresponding parameter to a query parameter.  When invoked, null will skip the query param.
#### `@HeaderParam`
Links the value of the corresponding parameter to a header.
#### `@FormParam`
Links the value of the corresponding parameter to a key passed to `Encoder.Text<Map<String, Object>>.encode()`.
